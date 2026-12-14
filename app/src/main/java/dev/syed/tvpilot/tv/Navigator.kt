package dev.syed.tvpilot.tv

import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlin.coroutines.coroutineContext
import kotlin.math.abs
import kotlin.math.hypot

/**
 * Closed-loop D-pad: reads where focus is, presses one key toward the target, reads again.
 * Never presses blind, so a list that scrolls or a row that wraps can't send it off course.
 */
class Navigator(private val tv: TvController) {
    data class Outcome(val ok: Boolean, val presses: Int, val note: String)

    suspend fun moveTo(target: TvController.Node, useCompanion: Boolean, maxPresses: Int = 20): Outcome {
        var tgt = target
        val stuck = mutableSetOf<TvKey>()
        var presses = 0
        var lastDist = Double.MAX_VALUE
        var worse = 0
        while (true) {
            coroutineContext.ensureActive()
            val st = tv.focusState(tree = true, useCompanion = useCompanion)
                ?: return Outcome(false, presses, "can't read the screen layout")
            tgt = refind(st.nodes, tgt) ?: return Outcome(false, presses, "the target left the screen")
            val f = st.focused ?: return Outcome(false, presses, "nothing on screen has focus")
            if (onTarget(f, tgt)) return Outcome(true, presses, "focus is on \"${label(tgt)}\"")
            if (presses >= maxPresses) return Outcome(false, presses, "gave up after $presses presses")

            // Moving away several times in a row means the layout doesn't work the way the geometry says.
            val dist = hypot((tgt.cx - f.cx).toDouble(), (tgt.cy - f.cy).toDouble())
            if (dist > lastDist + 2) worse++ else worse = 0
            if (worse >= 3) return Outcome(false, presses, "focus keeps moving away from the target")
            lastDist = dist

            val key = chooseKey(f, tgt, stuck) ?: return Outcome(false, presses, "no direction moves focus closer")
            tv.key(key)
            presses++
            delay(if (st.fromCompanion) 260 else 120)
            // Did focus move at all?
            val after = tv.focusState(tree = !st.fromCompanion, useCompanion = useCompanion)?.focused
            if (after == null || after.sameBox(f)) {
                stuck += key
                delay(200) // slow apps animate the move; give it a moment before deciding
            } else {
                stuck.clear()
            }
        }
    }

    data class Seek(val found: TvController.Node?, val presses: Int, val note: String)

    /**
     * Scrolls a row (or list) one D-pad press at a time until an item named [text] shows up.
     * TV rows only keep the tiles near the screen in their layout, so a title further along
     * Continue Watching isn't in ITEMS until focus walks the row toward it.
     */
    suspend fun seek(
        text: String, key: TvKey, useCompanion: Boolean, maxPresses: Int = 30,
        /** Optional second opinion for misheard titles: given the visible labels, returns the one meant, or null. */
        fuzzy: (suspend (List<String>) -> String?)? = null,
    ): Seek {
        var presses = 0
        var still = 0
        while (true) {
            coroutineContext.ensureActive()
            val st = tv.focusState(tree = true, useCompanion = useCompanion)
            if (st != null) {
                val hit = st.nodes
                    .filter { !it.editable && ScreenReader.names(it.text, text) }
                    // Prefer the card/tile (biggest box) over a small caption inside it.
                    .maxByOrNull { (it.r - it.l).toLong() * (it.b - it.t) }
                if (hit != null) return Seek(hit, presses, "found \"${label(hit)}\" after $presses presses")
                if (fuzzy != null) {
                    val tiles = st.nodes.filter { !it.editable && it.text.isNotBlank() }
                    fuzzy(tiles.map { it.text.trim() }.distinct())?.let { t ->
                        tiles.filter { it.text.trim() == t }.maxByOrNull { (it.r - it.l).toLong() * (it.b - it.t) }
                            ?.let { return Seek(it, presses, "found \"${label(it)}\" (closest match to \"$text\") after $presses presses") }
                    }
                }
            } else {
                // No layout data: read the words off the screen instead.
                val (items, _) = tv.readScreen()
                items.firstOrNull { ScreenReader.names(it.text, text) }?.let {
                    val n = TvController.Node(-1, it.text, "ocr", "", it.x - 40, it.y - 20, it.x + 40, it.y + 20,
                        focused = false, focusable = false, clickable = false, selected = false, editable = false)
                    return Seek(n, presses, "found \"${it.text}\" on screen after $presses presses")
                }
            }
            if (presses >= maxPresses) return Seek(null, presses, "\"$text\" didn't show up in $presses presses")
            val before = st?.focused
            tv.key(key)
            presses++
            delay(if (st?.fromCompanion == true) 350 else 500)
            if (st != null && before != null) {
                // End of the row = focus didn't move AND nothing on screen changed (a row can slide
                // under a focus box that stays put, so the focus box alone isn't enough).
                val after = tv.focusState(tree = true, useCompanion = useCompanion)
                val f = after?.focused
                val same = after != null && f != null && f.sameBox(before) && f.text == before.text &&
                    after.nodes.map { it.text } == st.nodes.map { it.text }
                if (same) {
                    if (++still >= 2) return Seek(null, presses, "reached the end of the row, \"$text\" isn't in it")
                } else still = 0
            }
        }
    }

    companion object {
        fun label(n: TvController.Node) = n.text.ifBlank { n.rid.ifBlank { n.cls } }.take(40)

        /** True when focus sits on the target, on its card, or inside it. */
        fun onTarget(f: TvController.Node, t: TvController.Node): Boolean {
            if (f.sameBox(t) || t.contains(f.cx, f.cy)) return true
            // Target is a plain title label: focus on the poster right beside or above it counts.
            if (!t.focusable && !t.clickable && captions(f, t)) return true
            // Focus on the card around the target counts, but not a whole row or page that happens to contain it.
            val fa = (f.r - f.l).toLong() * (f.b - f.t)
            val ta = ((t.r - t.l).toLong() * (t.b - t.t)).coerceAtLeast(1)
            return f.contains(t.cx, t.cy) && fa <= ta * 25
        }

        /** Picks the D-pad key that brings focus closer, skipping keys that just did nothing. */
        fun chooseKey(f: TvController.Node, t: TvController.Node, stuck: Set<TvKey>): TvKey? {
            val dx = t.cx - f.cx
            val dy = t.cy - f.cy
            val sameRow = f.t < t.b && t.t < f.b
            val sameCol = f.l < t.r && t.l < f.r
            val h = if (dx > 0) TvKey.RIGHT else TvKey.LEFT
            val v = if (dy > 0) TvKey.DOWN else TvKey.UP
            val order = when {
                sameRow && dx != 0 -> listOf(h, v)
                sameCol && dy != 0 -> listOf(v, h)
                abs(dy) > 8 -> listOf(v, h) // TV layouts are rows: change row first, then slide along it
                else -> listOf(h, v)
            }
            return order.filter { (it == h && dx != 0) || (it == v && dy != 0) }.firstOrNull { it !in stuck }
        }

        /** True when [label] sits right beside or right under [tile], the way TV apps caption posters. */
        fun captions(tile: TvController.Node, label: TvController.Node): Boolean {
            val beside = label.l >= tile.r - 10 && label.l - tile.r < 120 && label.t < tile.b && tile.t < label.b
            val under = label.t >= tile.b - 10 && label.t - tile.b < 90 && label.l < tile.r && tile.l < label.r
            return beside || under
        }

        /** Finds the same item in a fresh layout (it may have scrolled): same text first, nearest one wins. */
        fun refind(nodes: List<TvController.Node>, old: TvController.Node): TvController.Node? {
            fun d(n: TvController.Node) = hypot((n.cx - old.cx).toDouble(), (n.cy - old.cy).toDouble())
            val pressable = old.focusable || old.clickable
            fun kind(n: TvController.Node) = !pressable || n.focusable || n.clickable
            nodes.firstOrNull { it.sameBox(old) && it.text == old.text }?.let { return it }
            nodes.firstOrNull { it.sameBox(old) && it.cls == old.cls && kind(it) }?.let { return it }
            if (old.text.isNotBlank()) nodes.filter { it.text == old.text && kind(it) }.minByOrNull(::d)?.let { return it }
            // A tile whose name was borrowed from its caption: find the caption again, then the tile it captions.
            if (old.text.isNotBlank() && pressable) nodes.filter { it.text == old.text }.minByOrNull(::d)?.let { cap ->
                nodes.filter { (it.focusable || it.clickable) && captions(it, cap) }.minByOrNull(::d)?.let { return it }
            }
            if (old.rid.isNotBlank()) nodes.filter { it.rid == old.rid && it.cls == old.cls }.minByOrNull(::d)?.takeIf { d(it) < 400 }?.let { return it }
            return nodes.filter { it.cls == old.cls }.minByOrNull(::d)?.takeIf { d(it) < 60 }
        }
    }
}
