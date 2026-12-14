package dev.syed.tvpilot.brain

import android.util.Base64
import dev.syed.tvpilot.tv.TvApp
import dev.syed.tvpilot.tv.TvController
import dev.syed.tvpilot.tv.TvKey
import dev.syed.tvpilot.tv.Navigator
import dev.syed.tvpilot.tv.ScreenReader
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import org.json.JSONArray
import org.json.JSONObject

/** Thrown when the vision API itself can't be used (network, quota, bad key), so d1 can take over. */
class VisionApiException(message: String) : Exception(message)

/**
 * Looks at the TV, decides one step, does it, looks again. Each turn sends only the newest screenshot
 * plus a short text log of earlier steps, so every call stays small and fast.
 */
class VisionAgent(
    private val baseUrl: String,
    private val apiKey: String,
    private val model: String,
    private val tv: TvController,
    private val apps: List<TvApp>,
    private val onStep: (String) -> Unit,
    /** A finished step, in plain words, for the live checklist. */
    private val onDone: (String) -> Unit = {},
    /** The newest screenshot (JPEG) the model looked at; null when the app on screen blocks screenshots. */
    private val onShot: (ByteArray?) -> Unit = {},
    /** The user's own rules from Settings. */
    private val instructions: String = "",
    /** Use the TV companion's live focus data (Settings → Precise navigation). */
    private val precise: Boolean = true,
    /** Decision-model double-checker (Settings → Referee); null = off. */
    private val referee: Referee? = null,
) {
    private val navigator = Navigator(tv)
    data class Result(val say: String, val chips: List<String>, val success: Boolean, val opened: TvApp?)

    private val byPkg = apps.associateBy { it.packageName }

    private val rules = instructions.trim()

    private fun systemPrompt() = (rules.takeIf { it.isNotEmpty() }?.let {
        "THE USER'S OWN RULES. These come first and override everything below whenever they apply:\n$it\n\n"
    }.orEmpty()) + """
        You operate a Google TV for the user, like a person holding the remote and looking at the screen.
        Every turn you get the TASK, a log of what you already did, a fresh SCREENSHOT of the TV and, when available,
        ITEMS: what the TV itself reports is on screen, as  #id "text" @x,y size  (x,y = center on the 0-1000 grid).
        The item marked [FOCUSED] is the one the TV says is selected RIGHT NOW. That is the truth about focus:
        trust it over how the outline looks in the screenshot.
        Reply with ONLY one JSON object, no markdown:
        {"thought":"what you see and why this step, max 25 words","action":{...},"say":"short friendly reply, only with done/fail"}

        Actions (exactly one per turn):
          {"type":"open_app","package":"<package from APPS>"}
          {"type":"search","package":"<package>","query":"words"}   opens the app's own search results directly (only apps marked [search])
          {"type":"select","id":N}                                  BEST WAY to open item #N from ITEMS: moves the TV's real focus there with the D-pad (checked after every press), then presses OK
          {"type":"focus","id":N}                                   move focus to item #N without pressing OK (a text box, a row, a tab)
          {"type":"find","text":"title","direction":"right|left|down|up","open":true}
                                                                    scroll a row/list with the D-pad until "title" appears, then (open=true) select it.
                                                                    First put focus IN that row (focus/select a tile of it). Stops by itself at the row's end.
          {"type":"tap","x":0-1000,"y":0-1000}                     tap a point; x,y are on a 0-1000 grid over the screenshot (0,0 top-left)
          {"type":"key","key":"<KEY>","times":1}                   remote button: ${TvKey.entries.filter { it != TvKey.SLEEP && it != TvKey.WAKE }.joinToString { it.name }}
          {"type":"swipe","direction":"up|down|left|right"}        scroll the content (down = see what's below)
          {"type":"text","text":"words","submit":true}             REPLACES everything in the focused text box with "words"
          {"type":"wait","ms":1500}                                 the screen is loading (up to 6000 ms; repeat if still loading)
          {"type":"done"}                                           the task is finished (video/episode is playing, or the asked state is reached)
          {"type":"fail"}                                           impossible; explain in "say"

        Core loop (a TV is focus-driven, not touch-driven):
        1. READ: find [FOCUSED] in ITEMS and your target. Never guess focus from the screenshot when ITEMS has it.
        2. SHORTCUT CHECK: before going one level deeper (opening a channel, a tab, a details page, a row), check
           whether the CURRENT screen already shows something that satisfies the task. If it does, open it now.
           The shortest correct path always wins; never take a long walkthrough when the answer is on screen.
        3. ACT: one action toward the target (prefer select/focus/find by id over taps and counted key presses).
        4. VERIFY: the next turn's ITEMS/log tell you where focus went. On a miss, change approach, don't repeat.
        - Right after open_app/search the app shows a splash or loading screen: if ITEMS is empty or
          tiny, wait 1500-3000 ms instead of pressing keys.
        - Some apps (Netflix and other canvas-drawn UIs) report few or no ITEMS on screens with visible tiles.
          Then drive with D-pad keys and judge focus from the screenshot's highlight.

        How to work:
        - When ITEMS lists your target, use select/focus with its id instead of tapping or counting D-pad presses.
          The log tells you where focus ended up. Use tap/key only for things ITEMS doesn't list.
        - Rows (Continue Watching, My List, results) scroll SIDEWAYS. Tiles beyond the screen edge are NOT in ITEMS
          or the screenshot. If your title isn't visible, focus a tile in that row and use find with direction "right"
          before giving up on the row or switching to search.
        - On a search screen, open the RESULT tile/poster of your title. The small chips under the search box are
          old/recent searches and suggestions: never select one unless it is exactly what you are searching for.
        - If an action didn't bring you closer, don't do it again. Selecting the same item twice is refused.
        - SCREENSHOT can be missing: Netflix, Prime Video, JioHotstar and other official apps block screenshots,
          mostly during playback. Then work from ITEMS, FOCUSED and MEDIA. Never wait for a screenshot that won't come.
        - MEDIA tells you whether a video is PLAYING. If the app in front is PLAYING and the task wanted something played,
          the task is done.
        - Look carefully before acting. Tap the CENTER of the thing you want (a thumbnail, a button, a tab).
        - TV apps follow a focus highlight (outline, glow or enlarged tile). If a tap did not change the screen,
          switch to the D-pad: move focus with UP/DOWN/LEFT/RIGHT until the right item is highlighted, then OK.
        - FOCUS FIRST: before pressing OK, find the item that has the focus highlight RIGHT NOW and name it in
          "thought" (e.g. "focus is on 'support the project' card"). If it is not your target, move focus with the
          D-pad (or tap the target) and look again. Never press OK on an item just because your target is visible.
        - Links, ads, "support/donate" cards and anything that opens a browser are never what the user wants.
          If an "Open with" chooser, a browser or a web page appears, it was a mistake: press BACK once and
          move focus AWAY from that item before pressing OK again.
        - Each log line ends with what happened after it ("screen did NOT change", "now in app X"). Trust it:
          an action that changed nothing did nothing, so do something different.
        - Never repeat the same failing action more than twice; try another way.
        - Only say "done" when the screen proves it: video playing full-screen, player controls, MEDIA PLAYING in the right app, or the requested screen.
          After opening a video or episode, if a details page shows Play/Resume/Watch, press it first.
        - "Latest"/"newest"/"new" video of a channel or creator (YouTube):
          a) Search the creator's name.
          b) SHORTCUT: YouTube search results often show the channel tile AND its newest uploads right beside or
             below it. If a result is by that creator and its age label is fresh ("minutes/hours ago", "1 day ago",
             or clearly the newest age among that creator's results), select it directly. Done in 2 steps.
          c) Only if no such result is visible: open the CHANNEL, open its "Videos" tab (newest first) and play the
             FIRST tile. Don't scroll the channel home page looking for videos.
          d) Never play a result from a different creator, a Short, or a live stream unless asked.
        - Picking from Continue Watching / My List: find the row on the app's home screen; scroll down or right if needed.
        - YouTube and TizenTube are the same YouTube TV interface. When the user says YouTube, use the app marked as YouTube in APPS.
        - A REFEREE line, when present, comes from a separate decision model that matched the user's words to the
          titles on screen. Speech-to-text often mishears names ("la bhriya" = "La Brea"); when the referee names a
          title, that is the target: select it, or use its exact spelling in find/text.
        - Keep "say" under 15 words and in the user's language. Never invent what you can't see.

        APPS (label = package, [search] = supports the search action):
        ${apps.joinToString("\n        ") { "${it.label} = ${it.packageName}" + if (it.searchUrl != null) " [search]" else "" }}
    """.trimIndent()

    /** runCatching that never swallows Stop. */
    private inline fun <T> soft(block: () -> T): T? = try { block() } catch (e: CancellationException) { throw e } catch (e: Exception) { null }

    suspend fun run(task: String, onScreen: TvApp?, maxSteps: Int = 22): Result {
        val log = mutableListOf<String>()
        val chips = mutableListOf<String>()
        var opened: TvApp? = null
        var lastAction = ""
        var repeats = 0
        val system = systemPrompt()
        var prevSig: IntArray? = null
        var prevFront: String? = null
        var prevFocus: TvController.Node? = null
        var blind = 0
        val selectedCount = mutableMapOf<String, Int>()
        var lastTitles: Set<String> = emptySet()
        var hint: Referee.Match? = null
        var doneChecks = 0

        for (step in 1..maxSteps) {
            onStep(if (step == 1) "Looking at the TV…" else "Reading the screen…")
            val shot = tv.screenshot()
            onShot(shot.jpeg)
            val front = soft { tv.foregroundPackage() }
            // Live focus from the companion when it runs; a uiautomator dump only when there's no picture to go on.
            val fs = when {
                precise && tv.companionReady -> soft { tv.focusState(tree = true, useCompanion = true) }
                shot.isProtected -> soft { tv.focusState(tree = true, useCompanion = false) }
                else -> null
            }
            val playing = soft { tv.playingPackages() } ?: emptySet()
            val (w, h) = shot.width to shot.height
            fun gx(x: Int) = (x.toLong() * 1000 / w.coerceAtLeast(1)).toInt().coerceIn(0, 1000)
            fun gy(y: Int) = (y.toLong() * 1000 / h.coerceAtLeast(1)).toInt().coerceIn(0, 1000)
            val focus = fs?.focused ?: fs?.nodes?.firstOrNull { it.focused }

            // Nothing to see and nothing to read: don't loop forever.
            if (shot.isProtected && fs?.nodes.isNullOrEmpty()) blind++ else blind = 0
            if (blind >= 4) {
                val label = front?.let { byPkg[it]?.label } ?: "This app"
                return Result(
                    if (precise) "$label blocks screenshots and isn't showing me its layout, so I stopped."
                    else "$label blocks screenshots. Turn on Precise navigation in Settings so I can still see what's selected.",
                    chips, false, opened,
                )
            }

            // Tell the model what its last action actually did.
            val sig = shot.jpeg?.let(::signature)
            if (log.isNotEmpty()) {
                val outcome = when {
                    front != null && prevFront != null && front != prevFront ->
                        if (isChooserOrBrowser(front)) "a popup/browser opened ($front), that was WRONG"
                        else "now in ${byPkg[front]?.label ?: front}"
                    focus != null && prevFocus != null && !focus.sameBox(prevFocus) -> "focus moved to \"${Navigator.label(focus)}\""
                    focus != null && prevFocus != null -> "focus did NOT move (still on \"${Navigator.label(focus)}\")"
                    sig != null && prevSig != null && diff(prevSig, sig) < 0.5 -> "screen did NOT change (check where the focus is)"
                    sig == null -> "screen not visible (protected)"
                    else -> "screen changed" + (prevSig?.let { changedRegion(it, sig) }?.let { " mostly around $it" } ?: "")
                }
                log[log.lastIndex] = log.last() + " → " + outcome
            }
            prevSig = sig; prevFront = front; prevFocus = focus

            // A poster tile often has no text of its own, while its title sits beside or under it as a plain label.
            // Give such tiles the nearest label so the model can tell "La Brea" from an unnamed box.
            val named = fs?.let { st ->
                val labels = st.nodes.filter { it.text.isNotBlank() && !it.focusable && !it.clickable }
                st.nodes.map { n ->
                    if (n.text.isNotBlank() || !(n.focusable || n.clickable)) n
                    else labels.filter { l -> Navigator.captions(n, l) || n.contains(l.cx, l.cy) }.minByOrNull { kotlin.math.abs(it.l - n.l) + kotlin.math.abs(it.t - n.b) }
                        ?.let { n.copy(text = it.text) } ?: n
                }
            }
            val byId = named?.associateBy { it.id }.orEmpty()
            // Referee: which visible title did the (possibly misheard) command mean? Only re-asked when the titles change.
            if (referee != null && named != null) {
                val titles = named.filter { (it.focusable || it.clickable) && !it.editable }.map { it.text.trim() }
                    .filter { it.length >= 2 && it.any(Char::isLetter) }.toSet()
                if (titles.isNotEmpty() && titles != lastTitles) {
                    lastTitles = titles
                    onStep("Double-checking the title…")
                    hint = referee.match(task, titles.toList())
                }
            }
            val user = buildString {
                appendLine("TASK: $task")
                appendLine("App in front now: ${front?.let { p -> byPkg[p]?.label?.let { "$it ($p)" } ?: p } ?: onScreen?.label ?: "unknown"}")
                appendLine("Step $step of $maxSteps.")
                if (log.isEmpty()) appendLine("Nothing done yet.") else {
                    appendLine("Done so far:")
                    log.takeLast(12).forEach { appendLine("- $it") }
                }
                val app = front?.let { byPkg[it]?.label }
                if (rules.isNotEmpty()) appendLine("REMEMBER THE USER'S RULES" + (app?.let { " (you're in $it)" } ?: "") + ":\n" + rules)
                if (repeats >= 2) appendLine("WARNING: you repeated the same action and it isn't working. Do something different.")
                appendLine(when {
                    front != null && front in playing -> "MEDIA: ${byPkg[front]?.label ?: front} is PLAYING"
                    playing.isNotEmpty() -> "MEDIA: playing in ${playing.joinToString { byPkg[it]?.label ?: it }}, not the app in front"
                    else -> "MEDIA: nothing playing"
                })
                if (fs != null) {
                    appendLine("FOCUSED: " + (focus?.let { "\"${Navigator.label(it)}\" @${gx(it.cx)},${gy(it.cy)}" } ?: "nothing reported"))
                    val items = (named ?: fs.nodes)
                        .filter { it.focusable || it.clickable || it.editable || it.focused || it.selected || it.text.isNotBlank() }
                        .distinctBy { Triple(it.text, gx(it.cx) / 15, gy(it.cy) / 15) }
                        .sortedWith(compareBy<TvController.Node>({ gy(it.t) / 40 }, { it.l }))
                        .take(60)
                    if (items.isNotEmpty()) {
                        appendLine("ITEMS (${if (fs.fromCompanion) "live from the TV" else "screen tree"}):")
                        items.forEach { n ->
                            val flags = buildList {
                                if (n.focused) add("FOCUSED"); if (n.selected) add("selected"); if (n.editable) add("textbox")
                                if (!n.focusable && !n.clickable) add("label")
                            }
                            appendLine("#${n.id} \"${n.text.ifBlank { n.rid.ifBlank { n.cls } }.take(60)}\" @${gx(n.cx)},${gy(n.cy)} ${gx(n.r) - gx(n.l)}x${gy(n.b) - gy(n.t)}" +
                                if (flags.isEmpty()) "" else " [${flags.joinToString()}]")
                        }
                    }
                }
                hint?.let { m ->
                    val n = named?.firstOrNull { it.text.trim() == m.title }
                    appendLine("REFEREE (decision model, ${(m.p * 100).toInt()}% sure): the user means \"${m.title}\"" +
                        (n?.let { " = #${it.id}" } ?: "") + ". Speech-to-text can mishear titles; trust this match over the spelling in TASK and use this exact title for find/text.")
                }
                append(if (shot.isProtected) "SCREENSHOT: none, this screen blocks screenshots. Decide from ITEMS/FOCUSED/MEDIA. Your JSON:" else "SCREENSHOT attached. Your JSON:")
            }
            val reply = ask(system, user, shot.jpeg)
            val action = reply.optJSONObject("action") ?: JSONObject().put("type", "wait")
            val type = action.optString("type").lowercase()
            val thought = reply.optString("thought").take(160)
            val say = reply.optString("say").ifBlank { null }

            val actSig = action.toString()
            repeats = if (actSig == lastAction) repeats + 1 else 0
            lastAction = actSig

            val nice = thought.substringBefore('.').trim().take(60).replaceFirstChar { it.uppercase() }
            if (nice.isNotBlank() && type !in setOf("done", "fail", "wait", "select", "focus", "find")) onStep(nice)
            fun px(v: Int, size: Int) = (v.coerceIn(0, 1000) / 1000.0 * size).toInt().coerceIn(1, (size - 1).coerceAtLeast(1))

            when (type) {
                "done" -> {
                    // A fake "done" is the worst outcome; let the referee veto it once when it can see the screen.
                    val provenPlaying = front != null && front in playing
                    if (referee != null && !provenPlaying && shot.jpeg != null && doneChecks < 1) {
                        doneChecks++
                        onStep("Checking it's really done…")
                        val p = referee.yes("A Google TV screenshot. The user asked: \"$task\". The agent claims the task is finished.",
                            "Does this screen show the user's request is fully done (e.g. the requested video/episode is playing, or the requested screen is open)?", shot.jpeg)
                        if (p != null && p < 0.25) {
                            log += "done REFUSED by the referee (${(p * 100).toInt()}% that the task is finished): it isn't done yet, keep going"
                            continue
                        }
                    }
                    onDone("Done"); return Result(say ?: "Done", chips, true, opened)
                }
                "fail" -> return Result(say ?: "I couldn't do that on the TV.", chips, false, opened)
                "select", "focus" -> {
                    val id = action.optInt("id", -1)
                    val node = byId[id]
                    val key = node?.let { ScreenReader.norm(Navigator.label(it)) }.orEmpty()
                    if (node == null || fs == null) log += "$type #$id FAILED: no item #$id in ITEMS"
                    else if (type == "select" && key.isNotEmpty() && (selectedCount[key] ?: 0) >= 2)
                        log += "select \"${Navigator.label(node)}\" REFUSED: you already selected it twice and it didn't get you there, so it is NOT your target. Pick something else."
                    else {
                        if (type == "select" && key.isNotEmpty()) selectedCount[key] = (selectedCount[key] ?: 0) + 1
                        val name = Navigator.label(node)
                        onStep("Moving to \"$name\"")
                        val nav = navigator.moveTo(node, useCompanion = fs.fromCompanion)
                        when {
                            nav.ok && type == "select" -> {
                                tv.key(TvKey.OK)
                                log += "selected #$id \"$name\" (${nav.presses} presses, then OK)"
                                chips += "Opened \"$name\""; onDone("Selected \"$name\"")
                                delay(1300)
                            }
                            nav.ok -> { log += "focused #$id \"$name\" (${nav.presses} presses)"; onDone("Focused \"$name\"") }
                            type == "select" && tv.companionClick(node) -> {
                                log += "select #$id \"$name\": D-pad couldn't reach it (${nav.note}), clicked it directly instead"
                                chips += "Opened \"$name\""; onDone("Selected \"$name\"")
                                delay(1300)
                            }
                            else -> log += "$type #$id \"$name\" FAILED: ${nav.note}"
                        }
                    }
                }
                "open_app" -> {
                    val app = byPkg[action.optString("package")]
                        ?: apps.firstOrNull { it.label.equals(action.optString("package"), true) }
                    if (app == null) log += "open_app ${action.optString("package")} FAILED: not an installed package" else {
                        onStep("Opening ${app.label}")
                        tv.launch(app.packageName); tv.waitForApp(app.packageName)
                        opened = app; chips += "Opened ${app.label}"; log += "opened ${app.label}"; onDone("Opened ${app.label}")
                    }
                }
                "search" -> {
                    val app = byPkg[action.optString("package")] ?: opened ?: front?.let { byPkg[it] }
                    val query = action.optString("query").take(120)
                    if (app?.searchUrl == null || query.isBlank()) log += "search FAILED: ${app?.label ?: "that app"} has no direct search; use its search screen instead"
                    else {
                        onStep("Searching ${app.label} for \"$query\"")
                        tv.deepSearch(app, query, autoPlayFirst = false)
                        opened = app; chips += "${app.label} · $query"; log += "searched ${app.label} for \"$query\""; onDone("Searched \"$query\"")
                        delay(if (front == app.packageName) 2500 else 5500) // Cobalt is slow on a cold start
                    }
                }
                "tap" -> {
                    val x = px(action.optInt("x", 500), shot.width); val y = px(action.optInt("y", 500), shot.height)
                    onStep(thought.ifBlank { "Tapping" })
                    tv.tap(x, y); log += "tapped (${action.optInt("x")},${action.optInt("y")}) — $thought"; onDone(nice.ifBlank { "Tapped" })
                    delay(1300)
                }
                "key" -> {
                    val key = TvKey.entries.firstOrNull { it.name == action.optString("key").uppercase() }
                    if (key == null || key == TvKey.SLEEP) log += "key ${action.optString("key")} FAILED: unknown key" else {
                        val n = action.optInt("times", 1).coerceIn(1, 10)
                        onStep("${key.label}${if (n > 1) " ×$n" else ""}")
                        tv.key(key, n); log += "pressed ${key.name} x$n — $thought"; onDone("Pressed ${key.label}${if (n > 1) " ×$n" else ""}")
                        delay(if (key == TvKey.OK) 1300 else 600)
                    }
                }
                "swipe" -> {
                    val w = shot.width; val h = shot.height
                    when (action.optString("direction").lowercase()) {
                        "up" -> tv.swipe(w / 2, h * 3 / 10, w / 2, h * 7 / 10)
                        "left" -> tv.swipe(w * 3 / 10, h / 2, w * 7 / 10, h / 2)
                        "right" -> tv.swipe(w * 7 / 10, h / 2, w * 3 / 10, h / 2)
                        else -> tv.swipe(w / 2, h * 7 / 10, w / 2, h * 3 / 10)
                    }
                    onStep("Scrolling ${action.optString("direction")}")
                    log += "swiped ${action.optString("direction")}"; onDone("Scrolled ${action.optString("direction")}")
                    delay(900)
                }
                "find" -> {
                    val want = action.optString("text").trim().take(80)
                    val key = when (action.optString("direction").lowercase()) {
                        "left" -> TvKey.LEFT; "down" -> TvKey.DOWN; "up" -> TvKey.UP; else -> TvKey.RIGHT
                    }
                    val useComp = precise && tv.companionReady
                    if (want.isEmpty()) log += "find FAILED: no text given"
                    else {
                        onStep("Looking for \"$want\" in the row")
                        val seen = mutableSetOf<String>()
                        val res = navigator.seek(want, key, useCompanion = useComp, fuzzy = referee?.let { r ->
                            { labels: List<String> ->
                                val fresh = labels.filter { it.length >= 2 && seen.add(it) }
                                if (fresh.isEmpty()) null else r.match("$task (looking for \"$want\")", fresh, minP = 0.7)?.title
                            }
                        })
                        val hit = res.found
                        when {
                            hit == null -> log += "find \"$want\" ${key.name}: ${res.note}"
                            !action.optBoolean("open", true) || hit.cls == "ocr" -> {
                                if (hit.cls != "ocr") navigator.moveTo(hit, useCompanion = useComp)
                                log += "find \"$want\": ${res.note}, it's on screen now"; onDone("Found \"$want\"")
                            }
                            else -> {
                                val nav = navigator.moveTo(hit, useCompanion = useComp)
                                if (nav.ok) {
                                    tv.key(TvKey.OK)
                                    log += "find \"$want\": ${res.note}, then selected it"
                                    chips += "Opened \"$want\""; onDone("Opened \"$want\"")
                                    delay(1300)
                                } else log += "find \"$want\": ${res.note}, but couldn't move focus onto it (${nav.note})"
                            }
                        }
                    }
                }
                "text" -> {
                    val t = action.optString("text").take(100)
                    tv.setText(t)
                    if (action.optBoolean("submit", true)) { delay(250); tv.shell("input keyevent 66") }
                    chips += "Typed \"$t\""; log += "box now says \"$t\"" + if (action.optBoolean("submit", true)) " and submitted" else ""; onDone("Typed \"$t\"")
                    delay(2000)
                }
                else -> { // wait
                    log += "waited"
                    delay(action.optLong("ms", 1500).coerceIn(300, 6000))
                }
            }
        }
        return Result("I ran out of steps. Here's where I got to.", chips, false, opened)
    }

    private fun isChooserOrBrowser(pkg: String) = pkg == "android" || listOf("intentresolver", "resolver", "browser", "chrome", "tvbro", "browsehere", "downloader")
        .any { pkg.contains(it, ignoreCase = true) }

    /** A tiny 64x36 grayscale fingerprint of the screen, to tell whether an action changed anything. */
    private fun signature(jpeg: ByteArray): IntArray? = runCatching {
        val o = android.graphics.BitmapFactory.Options().apply { inSampleSize = 8 }
        val b = android.graphics.BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, o) ?: return null
        val s = android.graphics.Bitmap.createScaledBitmap(b, 64, 36, true)
        IntArray(64 * 36) { i -> val c = s.getPixel(i % 64, i / 64); ((c shr 16 and 255) + (c shr 8 and 255) + (c and 255)) / 3 }
    }.getOrNull()

    private fun diff(a: IntArray, b: IntArray): Double =
        if (a.size != b.size) 99.0 else a.indices.sumOf { kotlin.math.abs(a[it] - b[it]) }.toDouble() / a.size

    /** Which part of the screen changed most between two fingerprints, as a 0-1000 box, or null. */
    private fun changedRegion(a: IntArray, b: IntArray): String? {
        if (a.size != b.size || a.size != 64 * 36) return null
        var x1 = 64; var y1 = 36; var x2 = -1; var y2 = -1
        for (i in a.indices) if (kotlin.math.abs(a[i] - b[i]) > 40) {
            val x = i % 64; val y = i / 64
            if (x < x1) x1 = x; if (y < y1) y1 = y; if (x > x2) x2 = x; if (y > y2) y2 = y
        }
        if (x2 < 0) return null
        // A change over most of the screen is a page change, not a moved highlight.
        if ((x2 - x1 + 1) * (y2 - y1 + 1) > 64 * 36 / 2) return null
        return "x ${x1 * 1000 / 64}-${(x2 + 1) * 1000 / 64}, y ${y1 * 1000 / 36}-${(y2 + 1) * 1000 / 36}"
    }

    private suspend fun ask(system: String, user: String, jpeg: ByteArray?): JSONObject {
        val img = jpeg?.let { "data:image/jpeg;base64," + Base64.encodeToString(it, Base64.NO_WRAP) }
        fun body(effort: String?) = JSONObject()
            .put("model", model)
            .put("temperature", 0)
            .put("max_tokens", 400)
            .apply { if (effort != null) put("reasoning_effort", effort) }
            .put("messages", JSONArray()
                .put(JSONObject().put("role", "system").put("content", system))
                .put(JSONObject().put("role", "user").put("content", JSONArray()
                    .put(JSONObject().put("type", "text").put("text", user))
                    .apply { if (img != null) put(JSONObject().put("type", "image_url").put("image_url", JSONObject().put("url", img))) })))

        val url = baseUrl.trimEnd('/') + "/chat/completions"
        var res: JSONObject? = null
        var lastErr: Exception? = null
        // Thinking slows every step down a lot; use the lowest level the model accepts.
        for (effort in listOf<String?>(workingEffort ?: "minimal", "low", null).distinct()) {
            try {
                res = postJson(url, apiKey, body(effort)); workingEffort = effort; break
            } catch (e: Exception) {
                lastErr = e
                if (!(e.message ?: "").contains("400")) break // only a bad-parameter error is worth retrying
            }
        }
        res ?: throw VisionApiException(lastErr?.message ?: "Vision model unreachable")
        val text = res.optJSONArray("choices")?.optJSONObject(0)?.optJSONObject("message")?.optString("content").orEmpty()
        val start = text.indexOf('{'); val end = text.lastIndexOf('}')
        if (start < 0 || end <= start) return JSONObject().put("action", JSONObject().put("type", "wait"))
        return runCatching { JSONObject(text.substring(start, end + 1)) }
            .getOrElse { JSONObject().put("action", JSONObject().put("type", "wait")) }
    }

    companion object {
        @Volatile private var workingEffort: String? = null
    }
}
