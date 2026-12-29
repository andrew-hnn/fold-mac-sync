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
    /** Gemini was told to search the web, because the user wanted that or the question needs it. */
    val web: Boolean = false,
    /** Gemini did search it, also when it chose to by itself. */
    val searched: Boolean = false,
    /** Gemma is finding out what a follow-up means. Nobody else has it yet. */
    val reading: Boolean = false,
    /** Why there is no answer, or only a part of one. */
    val trouble: String? = null,
    val done: Boolean = false,
    val work: Work? = null,
) {
    /** Something came of it. One that was stopped or failed before that tells nobody anything, and Gemini may never have seen it. */
    val answered get() = done && (work != null || text.isNotEmpty())

    fun json(): JSONObject = JSONObject().put("id", id).put("asked", asked).put("text", text).put("trouble", trouble).put("done", done)
        .put("web", web).put("searched", searched).put("work", work?.let { Entry(id, it).json() })

    companion object {
        /** What was still going on when Agent was closed has ended. */
        fun of(o: JSONObject): Turn {
            val done = o.getBoolean("done")
            val work = o.optJSONObject("work")?.let { Entry.of(it).work }
            return Turn(
                o.getLong("id"), o.getString("asked"), o.getString("text"), web = o.optBoolean("web"), searched = o.optBoolean("searched"), done = true,
                trouble = if (done) o.optString("trouble").ifEmpty { null } else if (work == null) CLOSED else null,
                // A finished task whose app still waited for the user has its answer already.
                work = if (done || !work?.outcome?.text.isNullOrEmpty()) work else work?.copy(outcome = Outcome.Failed(CLOSED)),
            )
        }

        private const val CLOSED = "Agent was closed before this was done."
    }
}

/**
 * One chat: everything from when the user called Agent up until they closed it, by voice or typed. [conversation] is agy's id for the part that
 * Gemini knows: only its own turns, never those done on the phone. [touched] is when the user last asked something in it.
 */
data class Talk(val id: Long, val turns: List<Turn> = emptyList(), val conversation: String? = null, val touched: Long = 0) {
    /** Gemini takes one question at a time. */
    val waiting get() = turns.any { !it.done && it.work == null }

    fun json(): JSONObject = JSONObject().put("id", id).put("conversation", conversation).put("touched", touched).put("turns", JSONArray(turns.map { it.json() }))

    companion object {
        fun of(o: JSONObject): Talk {
            val turns = o.getJSONArray("turns").let { all -> List(all.length()) { Turn.of(all.getJSONObject(it)) } }
            val first = turns.firstOrNull()?.id ?: 0
            // Files from before chats had an id lack it, and the oldest ones the time too.
            return Talk(o.optLong("id", first), turns, o.optString("conversation").ifEmpty { null }, o.optLong("touched", turns.lastOrNull()?.id ?: 0))
        }
    }
}

/** Every chat, the one used last first. None is empty: a chat begins with its first turn. */
data class Talks(val all: List<Talk> = emptyList(), val clean: Set<String> = emptySet(), val before: Set<String>? = null) {
    fun get(id: Long) = all.firstOrNull { it.id == id }
    /** The chat with the turn [turn]. */
    fun with(turn: Long) = all.firstOrNull { t -> t.turns.any { it.id == turn } }

    /** The old conversation already has the page. Leaving it out needs a fresh one. */
    fun resume(talk: Long, attached: Boolean) = get(talk)?.conversation?.takeUnless { !attached && it in clean }
    fun forget(ids: Set<String>) = each { if (it.conversation in ids) it.copy(conversation = null) else it }

    /**
     * Notes that a page is about to go to agy, which holds the conversations [there]. It says the id of a new one only later, so until then [before] tells which it can't be.
     * An older note that still waits stays, because its conversation can come late.
     */
    fun noted(there: Set<String>, conversation: String?) = copy(before = before ?: there, clean = clean + setOfNotNull(conversation))
    /** The page never went out, so its conversation is as good as in [old], from before the note. */
    fun unsent(old: Talks, conversation: String?) = copy(before = old.before, clean = if (conversation == null || conversation in old.clean) clean else clean - conversation)
    /** agy has said that the page is in the conversation [id]. With [late] the note belongs to another page, whose copy has not turned up, so it stays. */
    fun known(id: String, late: Boolean) = copy(before = if (late) before?.plus(id) else null, clean = clean + id)
    /** After a page went out and agy never said where to: every conversation of those [there] that has begun since and that no chat uses has to go. The note stays, because it can't tell whether the right one is among them. */
    fun swept(there: Set<String>): Talks {
        val lost = there - (before ?: return this) - clean - all.mapNotNull { it.conversation }.toSet()
        return copy(before = before + lost, clean = clean + lost)
    }

    /** Changes the turn [id], in whichever chat it is. */
    fun change(id: Long, how: (Turn) -> Turn) = each { t -> if (t.turns.none { it.id == id }) t else t.copy(turns = t.turns.map { if (it.id == id) how(it) else it }) }
    /** Says so where Agent's watching for one of the [goals] ended with Agent itself. Only the newest turn for a goal can be the one that still watched. */
    fun unwatched(goals: Collection<String>): Talks = goals.fold(this) { talks, goal ->
        val turn = talks.all.flatMap { it.turns }.filter { it.work?.goal == goal }.maxByOrNull { it.id }
        if (turn?.work?.outcome !is Outcome.Answer) talks else talks.change(turn.id) { it.copy(work = it.work?.copy(outcome = Outcome.Failed("Agent was closed, so it stopped watching. Ask again to go on."))) }
    }
    fun each(how: (Talk) -> Talk) = copy(all = all.map(how))

    /** Adds [turn] to the chat [talk], which begins with it when it is new, or puts it in the place of the one with its id. */
    fun add(turn: Turn, talk: Long, time: Long): Talks {
        if (with(turn.id) != null) return change(turn.id) { turn }
        val before = get(talk) ?: Talk(talk)
        return copy(all = listOf(before.copy(turns = (before.turns + turn).takeLast(MOST), touched = time)) + all.filter { it.id != talk }).trimmed()
    }

    /** Removes one turn, and its chat when nothing else is in it. */
    fun remove(turn: Long) = each { t -> t.copy(turns = t.turns.filter { it.id != turn }) }.trimmed()
    /** Removes a whole chat. */
    fun drop(talk: Long) = copy(all = all.filter { it.id != talk })

    /** The chat that [work] belongs to, which can have moved on a little since. */
    fun where(work: Work) = all.firstOrNull { t -> t.turns.any { it.work == work } } ?: all.firstOrNull { t -> t.turns.any { it.work?.goal == work.goal } }

    /** Takes in what was done before there were chats, each as one of its own. An entry was made when its request had ended, so its turn is older. */
    fun join(entries: List<Entry>): Talks {
        // Each turn stands for one entry, which was made when it ended.
        val turns = all.flatMap { it.turns }.toMutableList()
        val alone = entries.sortedBy { it.time }.filter { e ->
            val turn = turns.filter { it.id <= e.time && e.time - it.id <= LONGEST_MS && (it.work?.goal ?: it.asked) == e.work.goal }.maxByOrNull { it.id }
            turn == null || !turns.remove(turn)
        }.map { e ->
            // Only Gemini's answers in the chat were kept with their Markdown and without an app.
            val gemini = e.work.run { markdown && app.isEmpty() && steps.isEmpty() }
            Talk(e.time, listOf(Turn(e.time, e.work.goal, if (gemini) e.work.outcome?.text.orEmpty() else "", done = true, work = e.work.takeUnless { gemini })), touched = e.time)
        }
        return copy(all = (all + alone).sortedByDescending { it.touched }).trimmed()
    }

    /** The oldest go when there are too many. */
    private fun trimmed(): Talks {
        var room = ALL
        return copy(all = all.filter { it.turns.isNotEmpty() }.takeWhile { room -= it.turns.size; room >= 0 })
    }

    fun json(): JSONObject = JSONObject().put("clean", JSONArray(clean.toList())).put("before", before?.let { JSONArray(it.toList()) }).put("talks", JSONArray(all.map { it.json() }))

    companion object {
        /** A finished task waits for the user for up to 2 hours. */
        private const val LONGEST_MS = 3 * 60 * 60_000L
        private const val MOST = 200
        private const val ALL = 400

        /** Also reads the files from before: the one with a session in use and earlier ones, and the one with a single chat. */
        fun of(o: JSONObject): Talks {
            fun list(name: String) = o.optJSONArray(name)?.let { a -> List(a.length()) { runCatching { Talk.of(a.getJSONObject(it)) }.getOrNull() }.filterNotNull() }.orEmpty()
            val all = if (o.has("turns")) listOf(Talk.of(o)) else listOfNotNull(o.optJSONObject("now")?.let(Talk::of)) + list("earlier") + list("talks")
            fun ids(name: String) = o.optJSONArray(name)?.let { a -> List(a.length()) { a.getString(it) }.toSet() }
            return Talks(all.filter { it.turns.isNotEmpty() }, ids("clean").orEmpty(), ids("before"))
        }
    }
}
