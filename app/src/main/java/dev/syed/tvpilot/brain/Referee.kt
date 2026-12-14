package dev.syed.tvpilot.brain

import android.util.Base64
import kotlinx.coroutines.CancellationException
import org.json.JSONArray
import org.json.JSONObject

/**
 * A decision model (Liquid d1-ultra over the Liquid API, or the user's own d1 on the VM) that double-checks
 * the vision agent. It never drives; it only answers typed questions with calibrated probabilities:
 *  - which on-screen title the user meant (fixes misheard speech like "la bhriya" -> "La Brea"),
 *  - whether a screen really shows the task finished.
 * Every failure returns null so the agent simply carries on without it.
 */
class Referee(
    private val url: String,
    private val apiKey: String,
    private val model: String?,
    /** The Liquid API reads images; the self-hosted llama-server endpoint gets text only. */
    private val images: Boolean,
) {
    var calls = 0; private set

    data class Match(val title: String, val p: Double)

    /** Which of [titles] the spoken [task] refers to, or null when none fits well enough. */
    suspend fun match(task: String, titles: List<String>, minP: Double = 0.6): Match? {
        val list = titles.map { it.trim() }.filter { it.length in 2..80 }.distinct().take(40)
        if (list.isEmpty()) return null
        val criteria = JSONObject()
        list.forEachIndexed { i, t -> criteria.put("t$i", t) }
        criteria.put("none", "None of these: the title the user wants is not in this list")
        val q = JSONObject().put("type", "choice")
            .put("instructions", "Which on-screen title is the one the user's command asks for? The command came from speech-to-text, so it can be misspelled, split, or Hinglish (e.g. \"la bhriya\" means \"La Brea\"). Pick none if no title is clearly the one meant.")
            .put("criteria", criteria)
        val a = ask("Voice command: \"$task\". Titles visible on the TV screen right now are the options.", q, null) ?: return null
        val pick = a.optString("choice")
        val p = a.optJSONObject("probabilities")?.optDouble(pick) ?: a.optDouble("confidence", 0.0)
        if (pick == "none" || !pick.startsWith("t") || p < minP) return null
        val i = pick.drop(1).toIntOrNull() ?: return null
        return list.getOrNull(i)?.let { Match(it, p) }
    }

    /** Probability (0-1) that the answer to a yes/no [question] is yes, or null when the referee can't tell. */
    suspend fun yes(state: String, question: String, jpeg: ByteArray?): Double? {
        val q = JSONObject().put("type", "noul").put("instructions", question)
        return ask(state, q, jpeg)?.optDouble("noul")?.takeUnless { it.isNaN() }
    }

    private suspend fun ask(state: String, question: JSONObject, jpeg: ByteArray?): JSONObject? = try {
        calls++
        val body = JSONObject().put("state", state).put("questions", JSONObject().put("q", question))
        model?.let { body.put("model", it) }
        if (images && jpeg != null) body.put("images", JSONArray().put("data:image/jpeg;base64," + Base64.encodeToString(jpeg, Base64.NO_WRAP)))
        postJson(url, apiKey, body).optJSONObject("answers")?.optJSONObject("q")
    } catch (e: CancellationException) { throw e } catch (e: Exception) { null }

    companion object {
        const val LIQUID_URL = "https://api.liquid.ai/decisions/v1/systemone"

        /** Builds the referee the user picked in Settings, or null when it's off or has no key/server. */
        fun from(provider: dev.syed.tvpilot.data.RefereeProvider, liquidKey: String, liquidModel: String, selfUrl: String, selfKey: String): Referee? = when (provider) {
            dev.syed.tvpilot.data.RefereeProvider.OFF -> null
            dev.syed.tvpilot.data.RefereeProvider.LIQUID ->
                liquidKey.takeIf { it.isNotBlank() }?.let { Referee(LIQUID_URL, it, liquidModel.ifBlank { "d1-ultra" }, images = true) }
            dev.syed.tvpilot.data.RefereeProvider.SELF ->
                selfUrl.takeIf { it.isNotBlank() }?.let { Referee(it.trimEnd('/').removeSuffix("/v1") + "/v1/systemone", selfKey, null, images = false) }
        }
    }
}
