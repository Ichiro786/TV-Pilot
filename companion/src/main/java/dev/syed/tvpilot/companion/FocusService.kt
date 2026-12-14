package dev.syed.tvpilot.companion

import android.accessibilityservice.AccessibilityService
import android.graphics.Rect
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import org.json.JSONArray
import org.json.JSONObject
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * Answers the phone over a socket bound to the TV's loopback only. The phone reaches it through its
 * existing ADB link (an adb "tcp:7912" stream), so nothing is exposed on the network.
 * Protocol: one JSON request per line, one JSON reply per line.
 */
class FocusService : AccessibilityService() {
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var server: ServerSocket? = null
    @Volatile private var lastFocusAt = 0L
    @Volatile private var lastWindowAt = 0L

    override fun onServiceConnected() {
        thread(name = "tvp-companion", isDaemon = true) {
            runCatching {
                val s = ServerSocket(PORT, 4, InetAddress.getByName("127.0.0.1")).also { server = it }
                while (!s.isClosed) {
                    val c = s.accept()
                    thread(isDaemon = true) { serve(c) }
                }
            }
        }
    }

    override fun onAccessibilityEvent(e: AccessibilityEvent?) {
        when (e?.eventType) {
            AccessibilityEvent.TYPE_VIEW_FOCUSED, AccessibilityEvent.TYPE_VIEW_SELECTED,
            AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED -> lastFocusAt = System.currentTimeMillis()
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> lastWindowAt = System.currentTimeMillis()
        }
    }

    override fun onInterrupt() {}

    override fun onDestroy() {
        runCatching { server?.close() }
        super.onDestroy()
    }

    private fun serve(c: Socket) = c.use {
        c.soTimeout = 0
        val r = c.getInputStream().bufferedReader()
        val w = c.getOutputStream().bufferedWriter()
        while (true) {
            val line = r.readLine() ?: break
            val reply = runCatching { handle(JSONObject(line)) }
                .getOrElse { JSONObject().put("ok", false).put("error", it.message ?: "error") }
            w.write(reply.toString()); w.write("\n"); w.flush()
        }
    }

    /** Accessibility calls are safest on the main thread. */
    private fun <T> onMain(block: () -> T): T {
        var out: Result<T>? = null
        val latch = CountDownLatch(1)
        main.post { out = runCatching(block); latch.countDown() }
        latch.await(3, TimeUnit.SECONDS)
        return (out ?: Result.failure<T>(IllegalStateException("timeout"))).getOrThrow()
    }

    private fun handle(req: JSONObject): JSONObject = when (req.optString("cmd")) {
        "ping" -> JSONObject().put("ok", true).put("version", 2)
        "state" -> onMain { state(req.optBoolean("tree", true)) }
        "click" -> onMain { act(req.optInt("id"), AccessibilityNodeInfo.ACTION_CLICK) }
        "focus" -> onMain { act(req.optInt("id"), AccessibilityNodeInfo.ACTION_FOCUS) }
        "settext" -> onMain { setText(req.optString("text")) }
        else -> JSONObject().put("ok", false).put("error", "unknown cmd")
    }

    // Node ids are positions in the last walk; valid until the next "state".
    private var lastNodes: List<AccessibilityNodeInfo> = emptyList()

    private fun state(withTree: Boolean): JSONObject {
        val root = rootInActiveWindow
        val out = JSONObject().put("ok", true)
            .put("pkg", root?.packageName?.toString() ?: JSONObject.NULL)
            .put("focusAgeMs", if (lastFocusAt == 0L) -1 else System.currentTimeMillis() - lastFocusAt)
        val focused = findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            ?: findFocus(AccessibilityNodeInfo.FOCUS_ACCESSIBILITY)
        out.put("focused", focused?.let { describe(it, -1) } ?: JSONObject.NULL)
        if (!withTree || root == null) return out
        val nodes = mutableListOf<AccessibilityNodeInfo>()
        val arr = JSONArray()
        val screen = Rect()
        root.getBoundsInScreen(screen)
        fun walk(n: AccessibilityNodeInfo, depth: Int) {
            if (depth > 40 || nodes.size > 400) return
            if (!n.isVisibleToUser) return
            val label = label(n)
            val interesting = n.isFocusable || n.isClickable || n.isSelected || n.isFocused || label.isNotEmpty()
            if (interesting) {
                val b = Rect(); n.getBoundsInScreen(b)
                if (b.width() > 2 && b.height() > 2 && Rect.intersects(b, screen)) {
                    nodes += n
                    arr.put(describe(n, nodes.lastIndex))
                }
            }
            for (i in 0 until n.childCount) n.getChild(i)?.let { walk(it, depth + 1) }
        }
        walk(root, 0)
        lastNodes = nodes
        out.put("nodes", arr)
        // Mark which listed node is the focused one.
        if (focused != null) {
            val fb = Rect(); focused.getBoundsInScreen(fb)
            val idx = nodes.indexOfFirst { val b = Rect(); it.getBoundsInScreen(b); b == fb && it.isFocused }
            out.put("focusedId", idx)
        }
        return out
    }

    private fun label(n: AccessibilityNodeInfo): String {
        val t = n.text?.toString()?.trim().orEmpty()
        val d = n.contentDescription?.toString()?.trim().orEmpty()
        val h = if (android.os.Build.VERSION.SDK_INT >= 26) n.hintText?.toString()?.trim().orEmpty() else ""
        return clean(listOf(t, d, h).firstOrNull { clean(it).isNotEmpty() }.orEmpty()).take(80)
    }

    /** A focused container often has no text itself; borrow its children's. */
    private fun deepLabel(n: AccessibilityNodeInfo, depth: Int = 0): String {
        label(n).takeIf { it.isNotEmpty() }?.let { return it }
        if (depth > 4) return ""
        val parts = mutableListOf<String>()
        for (i in 0 until n.childCount) {
            val l = n.getChild(i)?.let { deepLabel(it, depth + 1) }.orEmpty()
            if (l.isNotEmpty()) parts += l
            if (parts.joinToString(" ").length > 80) break
        }
        return parts.joinToString(" · ").take(100)
    }

    private fun describe(n: AccessibilityNodeInfo, id: Int): JSONObject {
        val b = Rect(); n.getBoundsInScreen(b)
        return JSONObject()
            .put("id", id)
            .put("text", deepLabel(n))
            .put("cls", n.className?.toString()?.substringAfterLast('.') ?: "")
            .put("rid", n.viewIdResourceName?.substringAfter(":id/") ?: "")
            .put("b", JSONArray().put(b.left).put(b.top).put(b.right).put(b.bottom))
            .put("f", n.isFocused).put("fa", n.isFocusable).put("c", n.isClickable).put("s", n.isSelected)
            .put("e", n.isEditable)
    }

    private fun act(id: Int, action: Int): JSONObject {
        val n = lastNodes.getOrNull(id) ?: return JSONObject().put("ok", false).put("error", "stale id")
        var cur: AccessibilityNodeInfo? = n
        // Clicks often belong to a parent card rather than the text node.
        repeat(4) {
            val c = cur ?: return@repeat
            if (c.performAction(action)) return JSONObject().put("ok", true)
            cur = c.parent
        }
        return JSONObject().put("ok", false).put("error", "action refused")
    }

    /**
     * Replaces the whole text of the focused text box. Typing with `input text` appends to whatever is
     * already there, which turned "La Brea" into "marvel ant manLabrea".
     */
    private fun setText(text: String): JSONObject {
        val f = findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        val box = when {
            f == null -> null
            f.isEditable -> f
            else -> findEditable(f)
        } ?: findEditable(rootInActiveWindow ?: return JSONObject().put("ok", false).put("error", "no window"))
            ?: return JSONObject().put("ok", false).put("error", "no text box")
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        val ok = box.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        return JSONObject().put("ok", ok)
    }

    private fun findEditable(n: AccessibilityNodeInfo, depth: Int = 0): AccessibilityNodeInfo? {
        if (n.isEditable && n.isVisibleToUser) return n
        if (depth > 30) return null
        for (i in 0 until n.childCount) n.getChild(i)?.let { c -> findEditable(c, depth + 1)?.let { return it } }
        return null
    }

    companion object {
        const val PORT = 7912

        /** Drops icon-font glyphs (private-use characters) and stray separators that apps put in labels. */
        fun clean(s: String): String = s
            .replace(Regex("[\\uE000-\\uF8FF\\u200B-\\u200F\\uFEFF]"), "")
            .replace('\n', ' ')
            .replace(Regex("\\s+"), " ")
            .trim()
            .trim('·', '•', '|', '-', ' ')
    }
}
