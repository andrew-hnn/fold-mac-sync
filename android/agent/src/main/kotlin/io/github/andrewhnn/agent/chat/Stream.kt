package io.github.andrewhnn.agent.chat

import org.json.JSONObject

/** Reads what agy writes with `--output-format stream-json`: one event on each line, and the whole answer in the last one. */
class Stream {
    /** The id to go on with. */
    var conversation: String? = null; private set
    /** The answer so far. */
    var text = ""; private set
    /** A tool is running, such as a web search. */
    var looking = false; private set
    var error: String? = null; private set
    private var step = -1

    /** Returns whether something changed that the user sees. */
    fun read(line: String): Boolean {
        val event = runCatching { JSONObject(line) }.getOrNull() ?: return false
        val kind = event.optString("event")
        val about = event.optJSONObject(kind) ?: event
        about.optString("conversation_id").ifEmpty { null }?.let { conversation = it }
        when (kind) {
            "step_update" -> when (about.optString("step_type")) {
                "agent_response" -> {
                    val more = about.optString("text_delta")
                    if (more.isEmpty()) return false
                    // What it wrote before a search is only an announcement.
                    val now = about.optInt("step_index")
                    text = if (now == step) text + more else more
                    step = now
                    looking = false
                }
                "tool" -> { if (looking) return false; looking = true }
                else -> return false
            }
            "result" -> {
                about.optString("response").trim().ifEmpty { null }?.let { text = it }
                error = about.optString("error").ifEmpty { null }
                looking = false
            }
            else -> return false
        }
        return true
    }
}
