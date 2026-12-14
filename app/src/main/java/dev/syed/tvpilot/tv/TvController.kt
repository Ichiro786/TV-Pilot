package dev.syed.tvpilot.tv

import android.content.Context
import android.graphics.BitmapFactory
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine
import dadb.AdbKeyPair
import dadb.Dadb
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.CancellationException
import org.json.JSONObject
import java.io.File
import java.net.URLEncoder

/** Remote keys the app (and the model) may press. Values are Android keycodes. */
enum class TvKey(val code: Int, val label: String) {
    PLAY_PAUSE(85, "Play / pause"),
    BACK(4, "Back"),
    HOME(3, "Home"),
    UP(19, "Up"),
    DOWN(20, "Down"),
    LEFT(21, "Left"),
    RIGHT(22, "Right"),
    OK(23, "OK"),
    NEXT(87, "Next"),
    PREVIOUS(88, "Previous"),
    FAST_FORWARD(90, "Fast forward"),
    REWIND(89, "Rewind"),
    VOLUME_UP(24, "Volume up"),
    VOLUME_DOWN(25, "Volume down"),
    MUTE(164, "Mute"),
    SLEEP(223, "Turn off"),
    WAKE(224, "Turn on"),
}

/** A TV app the phone knows how to talk about. */
data class TvApp(
    val packageName: String,
    val label: String,
    val aliases: List<String>,
    /** Search deep link with %s for the URL-encoded query, or null to use Google TV search. */
    val searchUrl: String? = null,
    /** Explicit activity for apps whose manifest doesn't claim the links (TizenTube Cobalt). */
    val component: String? = null,
)

object AppCatalog {
    val known = listOf(
        // TizenTube Cobalt: ad-free YouTube. Cobalt only loads real https pages, sent straight to its activity.
        TvApp("io.gh.reisxd.tizentube.cobalt", "TizenTube", listOf("tizentube", "tizen tube", "youtube", "yt"),
            "https://www.youtube.com/results?search_query=%s", component = "io.gh.reisxd.tizentube.cobalt/dev.cobalt.app.MainActivity"),
        TvApp("com.google.android.youtube.tv", "YouTube", listOf("youtube", "yt"), "https://www.youtube.com/results?search_query=%s"),
        TvApp("com.google.android.youtube.tvmusic", "YouTube Music", listOf("youtube music", "yt music")),
        TvApp("com.netflix.ninja", "Netflix", listOf("netflix"), "https://www.netflix.com/search?q=%s"),
        TvApp("com.amazon.amazonvideo.livingroom", "Prime Video", listOf("prime video", "prime", "amazon")),
        TvApp("in.startv.hotstar", "JioHotstar", listOf("jiohotstar", "jio hotstar", "hotstar")),
        TvApp("in.startv.hotstartv", "JioHotstar", listOf("jiohotstar", "jio hotstar", "hotstar")),
        TvApp("com.spotify.tv.android", "Spotify", listOf("spotify"), "spotify:search:%s"),
        TvApp("com.crunchyroll.crunchyroid", "Crunchyroll", listOf("crunchyroll", "crunchy"), "https://www.crunchyroll.com/search?q=%s"),
        TvApp("com.sonyliv", "SonyLIV", listOf("sonyliv", "sony liv")),
        TvApp("com.graymatrix.did", "ZEE5", listOf("zee5", "zee 5")),
        TvApp("com.plexapp.android", "Plex", listOf("plex")),
        TvApp("org.videolan.vlc", "VLC", listOf("vlc")),
        TvApp("org.xbmc.kodi", "Kodi", listOf("kodi")),
        TvApp("com.stremio.one", "Stremio", listOf("stremio")),
        TvApp("com.google.android.apps.tv.launcherx", "Google TV home", listOf("google tv", "home screen")),
    )

    fun forPackages(installed: Set<String>): List<TvApp> {
        var knownHere = known.filter { it.packageName in installed }.distinctBy { it.label }
        // With TizenTube installed, "YouTube" means TizenTube; the official app answers only to "official YouTube".
        if ("io.gh.reisxd.tizentube.cobalt" in installed) knownHere = knownHere.map {
            if (it.packageName == "com.google.android.youtube.tv") it.copy(label = "YouTube (official)", aliases = listOf("official youtube", "youtube official", "google youtube")) else it
        }
        val others = installed
            .filter { pkg -> known.none { it.packageName == pkg } }
            .filterNot { it.startsWith("com.android.") || it.startsWith("android") || it.contains(".overlay") }
            .map { pkg ->
                // com.nuvio.tv -> "Nuvio": skip generic last parts like tv, app, android.
                val parts = pkg.split('.')
                val generic = setOf("tv", "app", "android", "androidtv", "atv", "leanback", "mobile", "client", "player", "one", "ninja")
                val raw = parts.lastOrNull { it.lowercase() !in generic && it !in setOf("com", "org", "net", "in", "io", "dev") } ?: parts.last()
                val name = raw.replaceFirstChar { it.uppercase() }
                TvApp(pkg, name, listOf(name.lowercase()))
            }
        return knownHere + others.sortedBy { it.label }
    }
}

sealed interface Connection {
    data object Disconnected : Connection
    data object Connecting : Connection
    data class Connected(val host: String) : Connection
    data class Failed(val reason: String) : Connection
}

/**
 * Talks to the TV over network ADB, straight from the phone.
 * The first connect makes the TV show "Allow USB debugging?" for this phone's key. Tick "Always allow".
 */
class TvController(private val context: Context) {
    private val mutex = Mutex()
    private var dadb: Dadb? = null
    private var host = ""
    private var port = 5555

    private val keyPair: AdbKeyPair by lazy {
        val priv = File(context.filesDir, "adbkey")
        val pub = File(context.filesDir, "adbkey.pub")
        if (!priv.exists()) AdbKeyPair.generate(priv, pub)
        AdbKeyPair.read(priv, pub)
    }

    suspend fun connect(host: String, port: Int): Result<Unit> = withContext(Dispatchers.IO) {
        mutex.withLock {
            runCatching {
                runCatching { dadb?.close() }
                dadb = null
                val d = Dadb.create(host, port, keyPair, connectTimeout = 6000, socketTimeout = SOCKET_TIMEOUT_MS)
                d.shell("echo ok") // waits here until you allow the phone on the TV
                dadb = d
                this@TvController.host = host
                this@TvController.port = port
            }
        }
    }

    fun disconnect() {
        runCatching { dadb?.close() }
        dadb = null
    }

    /**
     * Unblocks whatever ADB call is running (a hung screencap, a slow dump) by closing the socket under it.
     * The next command reconnects on its own. Used by Stop.
     */
    fun abort() {
        if (host.isEmpty()) return
        runCatching { dadb?.close() }
    }

    /** Runs a shell command on the TV, reconnecting once if the link dropped. */
    suspend fun shell(cmd: String): String = withContext(Dispatchers.IO) {
        mutex.withLock {
            val first = runCatching { requireNotNull(dadb) { "Not connected to the TV" }.shell(cmd) }
            val res = first.getOrElse {
                if (host.isEmpty()) throw it
                if (it is CancellationException) throw it
                coroutineContext.ensureActive() // Stop pressed: don't reconnect and run it again
                runCatching { dadb?.close() }
                dadb = Dadb.create(host, port, keyPair, connectTimeout = 6000, socketTimeout = SOCKET_TIMEOUT_MS)
                dadb!!.shell(cmd)
            }
            res.allOutput.trim()
        }
    }

    /** Only apps with a TV launcher icon, so TCL's dozens of system packages never reach the model. */
    suspend fun installedPackages(): Set<String> {
        val out = shell("cmd package query-activities --brief -a android.intent.action.MAIN -c android.intent.category.LEANBACK_LAUNCHER")
        val pkgs = out.lines().map { it.trim() }.filter { it.contains('/') }.map { it.substringBefore('/') }.toSet()
        if (pkgs.isNotEmpty()) return pkgs
        return shell("pm list packages -3").lines().map { it.removePrefix("package:").trim() }.filter { it.isNotEmpty() }.toSet()
    }

    /** Waits until [pkg] is in front, then a moment more for its first screen to draw. */
    suspend fun waitForApp(pkg: String, timeoutMs: Long = 8000) {
        val start = System.currentTimeMillis()
        while (System.currentTimeMillis() - start < timeoutMs) {
            if (foregroundPackage() == pkg) break
            delay(350)
        }
        delay(1500)
    }

    suspend fun foregroundPackage(): String? {
        val out = shell("dumpsys window | grep -E 'mCurrentFocus|mFocusedApp' | head -n 2")
        return Regex("""([a-zA-Z0-9_]+(\.[a-zA-Z0-9_]+)+)/""").find(out)?.groupValues?.get(1)
    }

    suspend fun launch(pkg: String): String {
        AppCatalog.known.firstOrNull { it.packageName == pkg }?.component?.let { return shell("am start -n ${q(it)}") }
        return shell("monkey -p ${q(pkg)} -c android.intent.category.LEANBACK_LAUNCHER 1")
    }

    /** Deep-link search for apps that support one. Never uses Google's global search (it pops up the Assistant). */
    suspend fun deepSearch(app: TvApp, query: String, autoPlayFirst: Boolean) {
        val tpl = requireNotNull(app.searchUrl)
        val enc = URLEncoder.encode(query, "UTF-8") // spaces become +
        val url = tpl.replace("%s", if (tpl.startsWith("spotify:")) enc.replace("+", "%20") else enc)
        val wasOpen = foregroundPackage() == app.packageName
        val target = app.component?.let { "-n ${q(it)}" } ?: q(app.packageName)
        shell("am start -a android.intent.action.VIEW -d ${q(url)} $target")
        if (autoPlayFirst && app.label.let { it == "YouTube" || it == "TizenTube" || it.startsWith("YouTube") }) {
            delay(if (wasOpen) 3500 else 6500) // Cobalt takes a while on a cold start
            key(TvKey.OK)
        }
    }

    /** Faster path for remote keys (Bluetooth). Returns true when it handled the press. */
    @Volatile var fastKeys: (suspend (TvKey, Int) -> Boolean)? = null

    /**
     * Presses a remote button. [viaBluetooth] is only for the user's own taps (remote sheet, widget):
     * the agent and voice commands always go over ADB so the two never fight over the TV.
     */
    suspend fun key(k: TvKey, times: Int = 1, viaBluetooth: Boolean = false) {
        if (viaBluetooth && runCatching { fastKeys?.invoke(k, times) }.getOrNull() == true) return
        repeat(times.coerceIn(1, 25)) { shell("input keyevent ${k.code}") }
    }

    /** Result of looking at the screen: what was tapped, plus the words we could read (for error messages). */
    data class Pick(val tapped: String?, val seen: List<String>, val how: String)

    /** uiautomator dump; returns "" when the screen never went idle (animated backdrops do that). */
    /** The TV's own Bluetooth address, for pairing the phone as a remote. */
    suspend fun bluetoothAddress(): String? {
        val mac = Regex("([0-9A-Fa-f]{2}:){5}[0-9A-Fa-f]{2}")
        mac.find(shell("settings get secure bluetooth_address"))?.value?.let { if (it != "00:00:00:00:00:00" && it != "02:00:00:00:00:00") return it.uppercase() }
        val dump = shell("dumpsys bluetooth_manager | grep -m3 -iE '^ *(address|mAddress|Address):'")
        return mac.find(dump)?.value?.uppercase()?.takeIf { it != "00:00:00:00:00:00" && it != "02:00:00:00:00:00" }
    }

    private suspend fun dumpUi(): String {
        val xml = shell("uiautomator dump --compressed /sdcard/tvpilot.xml >/dev/null 2>&1 && cat /sdcard/tvpilot.xml; rm -f /sdcard/tvpilot.xml")
        return if (xml.contains("<hierarchy")) xml else ""
    }

    /** Screenshot read with on-device text recognition, for apps whose tiles uiautomator can't see. */
    private suspend fun ocrScreen(): List<ScreenReader.Item> = withContext(Dispatchers.IO) {
        val local = File(context.cacheDir, "tv.png")
        local.delete()
        // rm first: if screencap fails (protected app) we must not read an old frame.
        val ok = shell("rm -f /sdcard/tvpilot.png; screencap -p /sdcard/tvpilot.png >/dev/null 2>&1; [ -s /sdcard/tvpilot.png ] && echo OK")
        if (!ok.contains("OK")) return@withContext emptyList()
        mutex.withLock { requireNotNull(dadb) { "Not connected to the TV" }.pull(local, "/sdcard/tvpilot.png") }
        shell("rm -f /sdcard/tvpilot.png")
        val bmp = BitmapFactory.decodeFile(local.path) ?: return@withContext emptyList()
        // input tap uses the logical display size, which can differ from the framebuffer on 4K sets.
        val size = Regex("""(\d+)x(\d+)""").findAll(shell("wm size")).lastOrNull()?.groupValues
        val sx = (size?.get(1)?.toDouble() ?: bmp.width.toDouble()) / bmp.width
        val sy = (size?.get(2)?.toDouble() ?: bmp.height.toDouble()) / bmp.height
        val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        try {
            val text = suspendCancellableCoroutine { cont ->
                recognizer.process(InputImage.fromBitmap(bmp, 0))
                    .addOnSuccessListener { cont.resume(it) }
                    .addOnFailureListener { cont.resumeWithException(it) }
            }
            text.textBlocks.flatMap { b -> b.lines.map { it } + listOf(b) }.mapNotNull { el ->
                val r = (el as? com.google.mlkit.vision.text.Text.Line)?.boundingBox
                    ?: (el as? com.google.mlkit.vision.text.Text.TextBlock)?.boundingBox ?: return@mapNotNull null
                val t = (el as? com.google.mlkit.vision.text.Text.Line)?.text ?: (el as com.google.mlkit.vision.text.Text.TextBlock).text.replace('\n', ' ')
                ScreenReader.Item(t, (r.centerX() * sx).toInt(), (r.centerY() * sy).toInt())
            }
        } finally {
            recognizer.close()
            bmp.recycle()
        }
    }

    /** What's readable on screen right now: accessibility tree first, screenshot text as a fallback. */
    suspend fun readScreen(): Pair<List<ScreenReader.Item>, String> {
        // With the companion running, never start uiautomator: it can suspend accessibility services.
        if (companionReady) focusState(tree = true, useCompanion = true)?.takeIf { it.fromCompanion }?.let { st ->
            val items = st.nodes.filter { it.text.isNotBlank() && !it.editable }.map { ScreenReader.Item(it.text, it.cx, it.cy) }
            if (items.size >= 3) return items to "TV companion"
        }
        val ui = ScreenReader.items(dumpUi())
        if (ui.size >= 3) return ui to "screen tree"
        val ocr = runCatching { ocrScreen() }.getOrDefault(emptyList())
        return (if (ocr.isNotEmpty()) ocr else ui) to "screenshot"
    }

    /**
     * Finds the tile whose title best matches and selects it. TV apps are built for the D-pad,
     * so after the tap we also press OK, which opens it if the tap only moved focus.
     */
    suspend fun pickOnScreen(title: String, attempts: Int = 3, pressOk: Boolean = true, avoidY: Int? = null): Pick {
        var seen = emptyList<String>()
        var how = ""
        repeat(attempts) { attempt ->
            val (items, source) = readScreen()
            how = source
            seen = items.map { it.text }
            val best = ScreenReader.bestMatch(items.filter { avoidY == null || kotlin.math.abs(it.y - avoidY) > 70 }, title)
            if (best != null) {
                shell("input tap ${best.x} ${best.y}")
                if (pressOk) { delay(700); key(TvKey.OK) }
                return Pick(best.text, seen, source)
            }
            if (attempt < attempts - 1) delay(1200) // rows may still be loading
        }
        return Pick(null, seen, how)
    }

    /** Taps a button by its label (Search, Resume, Play...). Returns true when one was found. */
    suspend fun tapLabel(vararg labels: String): Int? {
        val (items, _) = readScreen()
        val hit = labels.firstNotNullOfOrNull { l -> items.firstOrNull { ScreenReader.norm(it.text) == l } }
            ?: labels.firstNotNullOfOrNull { l -> items.firstOrNull { ScreenReader.norm(it.text).startsWith(l) && it.text.length < 24 } }
            ?: return null
        shell("input tap ${hit.x} ${hit.y}")
        return hit.y
    }

    /** Opens the app's own search box, types the title and submits. Returns the box's height on screen, or null. */
    suspend fun searchInsideApp(query: String): Int? {
        val y = tapLabel("search", "search movies", "search movies and shows", "find") ?: return null
        delay(1200)
        typeText(query)
        delay(300)
        shell("input keyevent 66") // Enter
        delay(2500)
        return y
    }

    /**
     * A downscaled JPEG of the TV screen plus the size `input tap` expects, for the vision model.
     * [jpeg] is null when the app on screen blocks screenshots (Netflix, Prime, JioHotstar playback):
     * that is a normal state, not an error.
     */
    class Shot(val jpeg: ByteArray?, val width: Int, val height: Int) {
        val isProtected get() = jpeg == null
    }

    private var cachedSize: Pair<Int, Int>? = null

    /** The logical size `input tap` and the companion's bounds use. */
    suspend fun displaySize(): Pair<Int, Int> = cachedSize ?: run {
        val m = Regex("""(\d+)x(\d+)""").findAll(shell("wm size")).lastOrNull()?.groupValues
        val w = m?.get(1)?.toIntOrNull() ?: 1920
        val h = m?.get(2)?.toIntOrNull() ?: 1080
        (w to h).also { cachedSize = it }
    }

    suspend fun screenshot(maxWidth: Int = 1024): Shot = withContext(Dispatchers.IO) {
        val (w, h) = displaySize()
        val local = File(context.cacheDir, "shot.png")
        local.delete()
        // rm first, then only pull a file screencap really wrote. A failed capture used to leave the
        // previous frame behind, so the model planned from an old screen.
        val ok = shell("rm -f /sdcard/tvpilot.png; screencap -p /sdcard/tvpilot.png >/dev/null 2>&1; [ -s /sdcard/tvpilot.png ] && echo OK")
        if (!ok.contains("OK")) return@withContext Shot(null, w, h)
        mutex.withLock { requireNotNull(dadb) { "Not connected to the TV" }.pull(local, "/sdcard/tvpilot.png") }
        val full = BitmapFactory.decodeFile(local.path) ?: return@withContext Shot(null, w, h)
        try {
            // Secure surfaces come back as a black frame on many TVs. Treat that as protected too.
            if (isAllBlack(full)) return@withContext Shot(null, w, h)
            val scale = minOf(1f, maxWidth.toFloat() / full.width)
            val small = if (scale < 1f) android.graphics.Bitmap.createScaledBitmap(full, (full.width * scale).toInt(), (full.height * scale).toInt(), true) else full
            val out = java.io.ByteArrayOutputStream()
            small.compress(android.graphics.Bitmap.CompressFormat.JPEG, 72, out)
            if (small !== full) small.recycle()
            Shot(out.toByteArray(), w, h)
        } finally {
            full.recycle()
        }
    }

    private fun isAllBlack(b: android.graphics.Bitmap): Boolean {
        val stepX = (b.width / 48).coerceAtLeast(1); val stepY = (b.height / 27).coerceAtLeast(1)
        var bright = 0
        var y = 0
        while (y < b.height) {
            var x = 0
            while (x < b.width) {
                val c = b.getPixel(x, y)
                if (((c shr 16 and 255) + (c shr 8 and 255) + (c and 255)) / 3 > 18) bright++
                x += stepX
            }
            y += stepY
        }
        return bright < 4
    }

    /** Packages whose media session is PLAYING right now. Works even when the screen is protected. */
    suspend fun playingPackages(): Set<String> {
        val out = shell("dumpsys media_session | grep -E 'package=|state=PlaybackState'")
        val playing = mutableSetOf<String>()
        var pkg: String? = null
        for (line in out.lines()) {
            Regex("""package=([A-Za-z0-9_.]+)""").find(line)?.let { pkg = it.groupValues[1] }
            if (Regex("""state=PlaybackState \{state=(3|PLAYING)""").containsMatchIn(line)) pkg?.let { playing += it }
        }
        return playing
    }

    // ---------- Companion: the accessibility service on the TV ----------

    /** True once the companion answered a ping on this connection. */
    @Volatile var companionReady = false
        private set

    /** One request/response with the companion over an ADB stream to the TV's loopback port. */
    private suspend fun askCompanion(req: JSONObject): JSONObject? = withContext(Dispatchers.IO) {
        mutex.withLock {
            fun once(d: Dadb): JSONObject? = d.open("tcp:$COMPANION_PORT").use { st ->
                st.sink.writeUtf8(req.toString()).writeUtf8("\n").flush()
                st.source.readUtf8Line()?.let { JSONObject(it) }
            }
            val d = dadb ?: return@withLock null
            try {
                once(d)
            } catch (e: Exception) {
                // Usually the companion just isn't listening. Only when the ADB link itself is dead
                // (closed by Stop, Wi-Fi blip) reconnect once and retry, like shell() does.
                if (host.isEmpty() || runCatching { d.shell("true") }.isSuccess) return@withLock null
                coroutineContext.ensureActive()
                try {
                    runCatching { dadb?.close() }
                    dadb = Dadb.create(host, port, keyPair, connectTimeout = 6000, socketTimeout = SOCKET_TIMEOUT_MS)
                    once(dadb!!)
                } catch (e2: Exception) {
                    null
                }
            }
        }
    }

    private suspend fun pingCompanion(): Boolean =
        (askCompanion(JSONObject().put("cmd", "ping"))?.optBoolean("ok") == true).also { companionReady = it }

    /**
     * Installs (or updates) the companion from the phone app's assets, turns its accessibility service on
     * through secure settings, and waits for it to answer. Returns null on success or a short reason.
     */
    suspend fun ensureCompanion(): String? = withContext(Dispatchers.IO) {
        if (pingCompanion()) return@withContext null
        val installedVersion = Regex("""versionCode=(\d+)""").find(shell("dumpsys package $COMPANION_PKG | grep -m1 versionCode"))
            ?.groupValues?.get(1)?.toIntOrNull()
        val fresh = installedVersion == null || installedVersion < COMPANION_VERSION
        if (fresh) {
            val apk = File(context.cacheDir, "companion.apk")
            context.assets.open("companion.apk").use { input -> apk.outputStream().use { input.copyTo(it) } }
            val res = runCatching { mutex.withLock { requireNotNull(dadb) { "Not connected to the TV" }.install(apk) } }
            apk.delete()
            res.exceptionOrNull()?.let { if (it is CancellationException) throw it; return@withContext "couldn't install the companion (${it.message?.take(60)})" }
        }
        val current = shell("settings get secure enabled_accessibility_services").trim()
        val others = current.split(':').map { it.trim() }.filter { it.isNotEmpty() && it != "null" && it != COMPANION_SERVICE }
        // After a fresh install, take it out and put it back so the system binds the new service.
        if (fresh && current.contains(COMPANION_SERVICE)) {
            if (others.isEmpty()) shell("settings delete secure enabled_accessibility_services")
            else shell("settings put secure enabled_accessibility_services ${q(others.joinToString(":"))}")
            delay(400)
        }
        shell("settings put secure enabled_accessibility_services ${q((others + COMPANION_SERVICE).joinToString(":"))}")
        shell("settings put secure accessibility_enabled 1")
        repeat(12) {
            delay(500)
            if (pingCompanion()) return@withContext null
        }
        "the TV didn't start the companion service"
    }

    /** A focusable thing on screen, from the companion or from uiautomator. Bounds are in display pixels. */
    data class Node(
        val id: Int, val text: String, val cls: String, val rid: String,
        val l: Int, val t: Int, val r: Int, val b: Int,
        val focused: Boolean, val focusable: Boolean, val clickable: Boolean, val selected: Boolean, val editable: Boolean,
    ) {
        val cx get() = (l + r) / 2
        val cy get() = (t + b) / 2
        fun contains(x: Int, y: Int) = x in l..r && y in t..b
        fun sameBox(o: Node) = l == o.l && t == o.t && r == o.r && b == o.b
    }

    /** What the TV says is on screen and which item has focus. [fromCompanion] = live accessibility data. */
    data class FocusState(val pkg: String?, val focused: Node?, val nodes: List<Node>, val fromCompanion: Boolean)

    private fun parseNode(o: JSONObject): Node? {
        val b = o.optJSONArray("b") ?: return null
        if (b.length() < 4) return null
        return Node(
            o.optInt("id", -1), ScreenReader.clean(o.optString("text")), o.optString("cls"), o.optString("rid"),
            b.optInt(0), b.optInt(1), b.optInt(2), b.optInt(3),
            o.optBoolean("f"), o.optBoolean("fa"), o.optBoolean("c"), o.optBoolean("s"), o.optBoolean("e"),
        )
    }

    /**
     * The best focus information available: the companion when it runs (instant, works in protected apps),
     * otherwise a uiautomator dump (slower, and empty on screens that never go idle).
     */
    suspend fun focusState(tree: Boolean = true, useCompanion: Boolean = true): FocusState? {
        if (useCompanion && companionReady) {
            val res = askCompanion(JSONObject().put("cmd", "state").put("tree", tree))
            if (res != null && res.optBoolean("ok")) {
                val nodes = buildList {
                    val arr = res.optJSONArray("nodes")
                    if (arr != null) for (i in 0 until arr.length()) arr.optJSONObject(i)?.let(::parseNode)?.let(::add)
                }
                val focused = res.optJSONObject("focused")?.let(::parseNode)
                return FocusState(res.optString("pkg").takeIf { it.isNotEmpty() && it != "null" }, focused, nodes, true)
            }
            // Answered but couldn't read this screen (busy main thread): skip this read, keep using it.
            // Don't fall back to uiautomator here, it can suspend the companion.
            if (res != null) return null
            companionReady = false // it stopped answering; fall back until the next ensureCompanion()
        }
        if (!tree) return null
        val xml = dumpUi()
        if (xml.isEmpty()) return null
        val nodes = ScreenReader.nodes(xml)
        return FocusState(null, nodes.firstOrNull { it.focused }, nodes, false)
    }

    /** Accessibility click on a node from the newest companion state. */
    suspend fun companionClick(node: Node): Boolean {
        if (!companionReady) return false
        val st = focusState(tree = true) ?: return false
        if (!st.fromCompanion) return false
        val n = Navigator.refind(st.nodes, node) ?: return false
        return askCompanion(JSONObject().put("cmd", "click").put("id", n.id))?.optBoolean("ok") == true
    }

    suspend fun tap(x: Int, y: Int) { shell("input tap $x $y") }

    suspend fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, ms: Int = 350) { shell("input swipe $x1 $y1 $x2 $y2 $ms") }

    /** Opens a link inside a specific app (TizenTube channel or video pages, etc). */
    suspend fun openUrl(app: TvApp, url: String) {
        val target = app.component?.let { "-n ${q(it)}" } ?: q(app.packageName)
        shell("am start -a android.intent.action.VIEW -d ${q(url)} $target")
    }

    /**
     * Puts [text] in the focused text box, REPLACING what's there. `input text` alone appends, so a box
     * that still held an old query ("marvel ant man") turned into "marvel ant manLabrea".
     */
    suspend fun setText(text: String) {
        if (companionReady && askCompanion(JSONObject().put("cmd", "settext").put("text", text.take(100)))?.optBoolean("ok") == true) return
        // No companion: jump to the end and delete everything, then type.
        shell("input keyevent 123; input keyevent " + List(60) { "67" }.joinToString(" "))
        typeText(text)
    }

    suspend fun typeText(text: String) {
        val safe = text.take(100).replace(" ", "%s")
        shell("input text ${q(safe)}")
    }

    companion object {
        /** Bounds every blocking ADB read, so a hung screencap can never freeze the app. */
        const val SOCKET_TIMEOUT_MS = 20_000
        const val COMPANION_PKG = "dev.syed.tvpilot.companion"
        const val COMPANION_SERVICE = "dev.syed.tvpilot.companion/dev.syed.tvpilot.companion.FocusService"
        const val COMPANION_PORT = 7912
        /** Bump with the companion module's versionCode so phones update it on the TV. */
        const val COMPANION_VERSION = 2
    }

    /** Single-quotes a value for the TV's shell. */
    private fun q(s: String) = "'" + s.replace("'", "'\\''") + "'"
}


/** Finds on-screen items by their text. */
object ScreenReader {
    data class Item(val text: String, val x: Int, val y: Int)
    data class Hit(val text: String, val x: Int, val y: Int, val score: Double)

    private val nodeRe = Regex("""<node\b[^>]*>""")
    private fun attr(node: String, name: String) =
        Regex("""\b$name="([^"]*)"""").find(node)?.groupValues?.get(1)?.let(::unescape) ?: ""

    private fun unescape(s: String) = s.replace("&amp;", "&").replace("&quot;", "\"").replace("&#39;", "'")
        .replace("&apos;", "'").replace("&lt;", "<").replace("&gt;", ">").replace("&#10;", " ")

    /** Drops icon-font glyphs (private-use characters) and stray separators that apps put in labels. */
    fun clean(s: String): String = s
        .replace(Regex("[\\uE000-\\uF8FF\\u200B-\\u200F\\uFEFF]"), "")
        .replace('\n', ' ')
        .replace(Regex("\\s+"), " ")
        .trim()
        .trim('·', '•', '|', '-', ' ')

    /** True when a label on screen names [want]: "La Brea" matches "labrea", "La Brea S2 E4", "Continue La Brea". */
    fun names(label: String, want: String): Boolean {
        val a = norm(label); val b = norm(want)
        if (a.isEmpty() || b.isEmpty()) return false
        val ca = a.replace(" ", ""); val cb = b.replace(" ", "")
        if (cb.length >= 3 && ca.contains(cb)) return true
        val words = b.split(' ').filter { it.length > 1 }
        return words.size >= 2 && words.all { w -> a.split(' ').any { it == w } }
    }

    fun norm(s: String) = s.lowercase().replace(Regex("[^a-z0-9 ]"), " ").replace(Regex("\\s+"), " ").trim()

    fun items(xml: String): List<Item> = nodeRe.findAll(xml).mapNotNull { m ->
        val node = m.value
        val label = attr(node, "text").ifBlank { attr(node, "content-desc") }.trim()
        if (label.isEmpty() || attr(node, "class").contains("EditText")) return@mapNotNull null
        val b = Regex("""\[(\d+),(\d+)]\[(\d+),(\d+)]""").find(attr(node, "bounds"))?.groupValues ?: return@mapNotNull null
        val (x1, y1, x2, y2) = b.drop(1).map { it.toInt() }
        if (x2 <= x1 || y2 <= y1) null else Item(label, (x1 + x2) / 2, (y1 + y2) / 2)
    }.toList()

    /** Every visible node with its focus flags, for focus-aware navigation when the companion isn't running. */
    fun nodes(xml: String): List<TvController.Node> {
        val out = mutableListOf<TvController.Node>()
        for (m in nodeRe.findAll(xml)) {
            val node = m.value
            val b = Regex("""\[(-?\d+),(-?\d+)]\[(-?\d+),(-?\d+)]""").find(attr(node, "bounds"))?.groupValues ?: continue
            val (x1, y1, x2, y2) = b.drop(1).map { it.toInt() }
            if (x2 - x1 < 3 || y2 - y1 < 3) continue
            val label = clean(attr(node, "text").ifBlank { attr(node, "content-desc") }).take(80)
            val focused = attr(node, "focused") == "true"
            val focusable = attr(node, "focusable") == "true"
            val clickable = attr(node, "clickable") == "true"
            val selected = attr(node, "selected") == "true"
            if (label.isEmpty() && !focused && !focusable && !clickable && !selected) continue
            out += TvController.Node(
                out.size, label, attr(node, "class").substringAfterLast('.'), attr(node, "resource-id").substringAfter(":id/"),
                x1, y1, x2, y2, focused, focusable, clickable, selected, attr(node, "class").contains("EditText"),
            )
        }
        return out
    }

    fun bestMatch(items: List<Item>, title: String): Hit? {
        val want = norm(title)
        if (want.isEmpty()) return null
        val wantWords = want.split(' ').filter { it.length > 1 }.toSet()
        return items.mapNotNull { item ->
            val have = norm(item.text)
            if (have.isEmpty()) return@mapNotNull null
            val haveWords = have.split(' ').toSet()
            val score = when {
                have == want -> 1.0
                // "Stranger Things S4 E7", "Continue Stranger Things"...
                have.contains(want) -> 0.9 - (have.length - want.length) / 400.0
                want.contains(have) && have.length >= 5 -> 0.7
                else -> wantWords.count { it in haveWords }.toDouble() / wantWords.size.coerceAtLeast(1) * 0.65
            }
            if (score < 0.5) null else Hit(item.text, item.x, item.y, score)
        }.maxByOrNull { it.score }
    }
}
