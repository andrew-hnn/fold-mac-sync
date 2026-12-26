package io.github.andrewhnn.agent.chat

import io.github.andrewhnn.agent.Entry
import io.github.andrewhnn.agent.task.Outcome
import io.github.andrewhnn.agent.task.Work
import org.json.JSONArray
import org.json.JSONObject

/**
 * One message of the user and what came of it. Either Gemini answers it, and then [text] grows while it writes, or Agent does it on the
 * phone, and then [work] says how that stands.
 */
data class Turn(
    /** When it was asked, and also its id. */
    val id: Long,
    val asked: String,
    val text: String = "",
    /** Gemini is looking something up. */
    val looking: Boolean = false,
    /** Why there is no answer, or only a part of one. */
    val trouble: String? = null,
    val done: Boolean = false,
    val work: Work? = null,
) {
    /** It was answered from the user's calendar, so "and on Friday?" is about the calendar too. */
    val calendar get() = work != null && work.app.isEmpty() && Follow.calendar(work.goal)

    fun json(): JSONObject = JSONObject().put("id", id).put("asked", asked).put("text", text).put("trouble", trouble).put("done", done)
        .put("work", work?.let { Entry(id, it).json() })

    companion object {
        /** What was still going on when Agent was closed has ended. */
        fun of(o: JSONObject): Turn {
            val done = o.getBoolean("done")
            val work = o.optJSONObject("work")?.let { Entry.of(it).work }
            return Turn(
                o.getLong("id"), o.getString("asked"), o.getString("text"), done = true,
                trouble = if (done) o.optString("trouble").ifEmpty { null } else if (work == null) CLOSED else null,
                work = if (done) work else work?.copy(outcome = Outcome.Failed(CLOSED)),
            )
        }

        private const val CLOSED = "Agent was closed before this was done."
    }
}

/** The whole chat. [conversation] is agy's id for the part that Gemini knows: only its own turns, never those done on the phone. */
data class Talk(val turns: List<Turn> = emptyList(), val conversation: String? = null) {
    /** Gemini takes one question at a time. */
    val waiting get() = turns.any { !it.done && it.work == null }

    fun json(): JSONObject = JSONObject().put("conversation", conversation).put("turns", JSONArray(turns.map { it.json() }))

    companion object {
        fun of(o: JSONObject): Talk {
            val turns = o.getJSONArray("turns")
            return Talk(List(turns.length()) { Turn.of(turns.getJSONObject(it)) }, o.optString("conversation").ifEmpty { null })
        }
    }
}
