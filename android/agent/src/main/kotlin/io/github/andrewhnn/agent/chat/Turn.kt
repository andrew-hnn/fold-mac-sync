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
    /** Gemma is finding out what a follow-up means. Nobody else has it yet. */
    val reading: Boolean = false,
    /** Why there is no answer, or only a part of one. */
    val trouble: String? = null,
    val done: Boolean = false,
    val work: Work? = null,
) {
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

/**
 * One session: everything that the user asked in one go, on any of Agent's pages, on the assistant's card or in the chat. [conversation] is agy's id for the
 * part that Gemini knows: only its own turns, never those done on the phone. [touched] is when it was last used.
 */
data class Talk(val turns: List<Turn> = emptyList(), val conversation: String? = null, val touched: Long = 0) {
    /** Gemini takes one question at a time. */
    val waiting get() = turns.any { !it.done && it.work == null }

    fun json(): JSONObject = JSONObject().put("conversation", conversation).put("touched", touched).put("turns", JSONArray(turns.map { it.json() }))

    companion object {
        fun of(o: JSONObject): Talk {
            val turns = o.getJSONArray("turns")
            return Talk(List(turns.length()) { Turn.of(turns.getJSONObject(it)) }, o.optString("conversation").ifEmpty { null }, o.optLong("touched"))
        }
    }
}

/** The session in use, and the [earlier] ones, newest first. */
data class Talks(val now: Talk = Talk(), val earlier: List<Talk> = emptyList()) {
    private val all get() = listOf(now) + earlier

    /** Begins an empty session. */
    fun fresh() = if (now.turns.isEmpty()) copy(now = Talk()) else Talks(Talk(), all)

    /** Begins a new session when the last request is too long ago to refer to. One with something still going on stays. */
    fun rested(time: Long) = if (now.turns.all { it.done } && time - now.touched > PAUSE_MS) fresh() else this

    /** Changes the turn [id], in whichever session it is. */
    fun change(id: Long, how: (Turn) -> Turn) = each { t -> if (t.turns.none { it.id == id }) t else t.copy(turns = t.turns.map { if (it.id == id) how(it) else it }) }
    fun each(how: (Talk) -> Talk) = Talks(how(now), earlier.map(how))
    fun with(id: Long) = all.firstOrNull { t -> t.turns.any { it.id == id } }

    /** Adds [turn] to the session in use, or puts it in the place of the one with its id. */
    fun add(turn: Turn, time: Long): Talks {
        if (with(turn.id) != null) return change(turn.id) { turn }
        return copy(now = now.copy(turns = (now.turns + turn).takeLast(MOST), touched = time)).trimmed()
    }

    fun remove(id: Long) = each { t -> t.copy(turns = t.turns.filter { it.id != id }) }.trimmed()

    /** Goes back to the session with the turn [id]. */
    fun open(id: Long, time: Long): Talks {
        val found = with(id) ?: return this
        return Talks(found.copy(touched = time), all.filter { it !== found && it.turns.isNotEmpty() })
    }

    /** The turn that [entry] of the history came from. An entry is made when its request has ended, so the turn is older. */
    fun turn(entry: Entry): Turn? = all.flatMap { it.turns }.filter { it.id <= entry.time && (it.work?.goal ?: it.asked) == entry.work.goal }.maxByOrNull { it.id }

    /** The oldest go when there are too many. */
    private fun trimmed(): Talks {
        var room = ALL - now.turns.size
        return copy(earlier = earlier.filter { it.turns.isNotEmpty() }.takeWhile { room -= it.turns.size; room >= 0 })
    }

    fun json(): JSONObject = JSONObject().put("now", now.json()).put("earlier", JSONArray(earlier.map { it.json() }))

    companion object {
        /** After this long a request begins a new session, unless the user writes in the chat of the old one. */
        const val PAUSE_MS = 30 * 60_000L
        private const val MOST = 200
        private const val ALL = 400

        /** Also reads the file from before there were sessions, which holds a single one. */
        fun of(o: JSONObject): Talks {
            if (o.has("turns")) return Talks(Talk.of(o).let { it.copy(touched = it.turns.lastOrNull()?.id ?: 0) })
            val earlier = o.getJSONArray("earlier")
            return Talks(Talk.of(o.getJSONObject("now")), List(earlier.length()) { Talk.of(earlier.getJSONObject(it)) })
        }
    }
}
