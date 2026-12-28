package io.github.andrewhnn.agent.task

import org.json.JSONArray
import org.json.JSONObject

/**
 * One line that was opened on the way to a goal. It is known by marks of its words, not by the words, because a line can name people:
 * [name] is the mark of what it is called, [line] that of the whole line, without numbers. [role] says which step of a ride or an order it
 * was, and [downs] how far down the page it stood. For a search field, [query] is which of the searches found something, or -1.
 */
data class Step(val name: String, val line: String, val role: String = "", val downs: Int = 0, val query: Int = -1) {
    fun json(): JSONObject = JSONObject().put("name", name).put("line", line).put("role", role).put("downs", downs).put("query", query)

    companion object {
        fun of(o: JSONObject) = Step(o.getString("name"), o.getString("line"), o.optString("role"), o.optInt("downs"), o.optInt("query", -1))
        fun all(json: String): List<Step> = runCatching { JSONArray(json).let { a -> List(a.length()) { of(a.getJSONObject(it)) } } }.getOrDefault(emptyList())
    }
}

/**
 * The way through an app: what [Walk] opens now, and the steps that worked [before]. A line that worked before is taken without asking the
 * model, as long as there is exactly one like it. Where the app has changed, the model is asked again, and the way goes on from there.
 * It only proposes a line, so [Guard] and every other check apply to it as to any other. [mark] turns words into something nobody can read.
 */
class Trail(private val before: List<Step> = emptyList(), private val mark: (String) -> String = { it }) {
    /** What was opened in this task. Null is a line that can't be kept, and then nothing after it is of use either. */
    private var taken = listOf<Step?>()
    private var at = 0
    /** The next step wasn't there, so the app can have dropped it. Then the one after it counts too. */
    private var missed = false
    /** Waited once for the next step already. */
    private var waited = false
    /** At least one step was taken from [before]. */
    var used = false
        private set

    val known get() = before.isNotEmpty()

    /** The line of [lines] that comes next, with its role, or null when there is none or more than one. */
    fun next(lines: List<Screen.Item>): Pair<Screen.Item, String>? = (at..(if (missed) at + 1 else at)).firstNotNullOfOrNull { n ->
        before.getOrNull(n)?.let { step -> lines.filter { same(it.label, step) }.let { all -> all.filter { it.target }.ifEmpty { all } }.singleOrNull()?.let { it to step.role } }
    }

    /** What to do while the next step can still turn up: a page fills in bit by bit, and the line stood further down. Null once the model has to look. */
    fun ahead(scrolled: Int, atEnd: Boolean): Walk.Move? {
        val step = before.getOrNull(at)?.takeIf { !missed } ?: return null
        if (scrolled < step.downs && !atEnd) return Walk.Move.Scroll
        if (!waited) { waited = true; return Walk.Move.Wait }
        missed = true
        return null
    }

    private fun place(label: String) = (at..(if (missed) at + 1 else at)).firstOrNull { n -> before.getOrNull(n)?.let { same(label, it) } == true }

    /** Which search worked before in the field [label], from 0. */
    fun query(label: String) = place(label)?.let { before[it].query }?.coerceAtLeast(0) ?: 0

    fun took(label: String, role: String = "", downs: Int = 0, query: Int = -1) {
        val n = place(label)
        if (n != null) { at = n + 1; used = true; missed = false } else missed = true
        waited = false
        // A second search in the same field means that the first one found nothing. The field now has that search as its words, so the old marks stay.
        val last = taken.lastOrNull()
        taken = if (query >= 0 && last != null && last.query >= 0) taken.dropLast(1) + last.copy(query = query) else taken + step(label, role, downs, mark)?.copy(query = query)
    }

    /** The last line led nowhere. From here on the old way is no help. */
    fun back() { taken = taken.dropLast(1); at = before.size }

    /** A tap on [label] did nothing. */
    fun dead(label: String) { if (taken.lastOrNull()?.let { same(label, it) } == true) { taken = taken.dropLast(1); missed = true } }

    /** Puts back what is remembered now, for when a tap didn't happen. */
    fun memory(): () -> Unit {
        val (steps, n) = taken to at
        val flags = listOf(missed, waited, used)
        return { taken = steps; at = n; missed = flags[0]; waited = flags[1]; used = flags[2] }
    }

    /** What to remember after a task that ended with [text]: the way it went, nothing (empty) when the old way is wrong, or null to leave things as they are. */
    fun after(text: String, lost: Boolean): List<Step>? = when {
        right(text) -> kept(taken)
        lost && used -> emptyList()
        else -> null
    }

    private fun same(label: String, step: Step) = mark(name(label)) == step.name && mark(shape(label)) == step.line

    companion object {
        private const val MOST = 8

        fun right(text: String) = Outcome.of(text).let { it is Outcome.Answer || it is Outcome.HandOff }

        private fun kept(steps: List<Step?>) = steps.takeWhile { it != null }.filterNotNull().take(MOST)

        private fun step(label: String, role: String, downs: Int, mark: (String) -> String) =
            if (DATED.containsMatchIn(label) || Plan.days(label).any()) null else Step(mark(name(label)), mark(shape(label)), role, downs)

        /** The way that Gemini went, without what it left again. */
        fun of(acts: List<Act>, mark: (String) -> String): List<Step> {
            val way = mutableListOf<Step?>()
            var downs = 0
            for ((i, act) in acts.withIndex()) when (act) {
                Act.Down -> downs++
                Act.Up -> downs = maxOf(0, downs - 1)
                Act.Back -> { way.removeLastOrNull(); downs = 0 }
                is Act.Tap, is Act.Type -> {
                    val label = if (act is Act.Tap) act.label else (act as Act.Type).field
                    // A tap into the field that is typed into next is no step of its own.
                    if (!Guard.closes(label) && !(act is Act.Tap && (acts.getOrNull(i + 1) as? Act.Type)?.field == label)) { way += step(label, "", downs, mark); downs = 0 }
                }
            }
            return kept(way)
        }

        /**
         * What a way is remembered under. The way into a ride or an order is the same whatever is ordered. Any other goal goes by its words,
         * without the day, because "my schedule on Friday" is where "my schedule tomorrow" is.
         */
        fun key(kind: Plan.Kind, goal: String, app: String, label: String, vehicle: String = ""): String {
            if (kind == Plan.Kind.RIDE) return "$app ride ${if ("car" in vehicle) "car" else "bike"}"
            if (kind == Plan.Kind.ORDER) return "$app order"
            val said = Plan.days(goal).map { it.value }.toList().sortedByDescending { it.length }.fold(goal) { g, day ->
                g.replace(Regex("(?:(?<![\\p{L}])(?:on|for|vào|cho) )?${Regex.escape(day)}", RegexOption.IGNORE_CASE), " ")
            }.replace(Regex("\\s+"), " ").trim()
            // Both models can call the same goal a look-up or something else, so it goes by the words alone.
            val form = Wish.read(said, label, true) ?: Wish.read(said, label, false)
            val words = Wish.words(form?.let { "${it.optString("thing")} ${it.optString("wanted")}" } ?: said)
            return "$app goal ${words.joinToString(" ")}"
        }

        /** What the row is called. A price or a rank can stand before that, and "76%" beside it changes by itself. */
        private fun name(label: String) = label.split(", ").let { parts -> parts.firstOrNull { p -> p.any(Char::isLetter) } ?: parts.first() }.replace(CHANGES, "#").lowercase().trim()
        /** The whole line without its numbers. */
        private fun shape(label: String) = label.replace(NUMBER, "#").lowercase().trim()

        private val NUMBER = Regex("\\d+(?:[.,:]\\d+)*")
        private val CHANGES = Regex("\\d+(?:[.,]\\d+)*(?= ?(?:[₫đk%]|vnd|[kmgt]b|min(?:ute)?s?|phút|k?m)(?![\\p{L}]))", RegexOption.IGNORE_CASE)
        /** A line about one day or time is another one next week. */
        private val DATED = Regex("(?<![\\p{L}\\p{N}])(?:(?:mon|tue|wed|thu|fri|sat|sun|jan|feb|mar|apr|jun|jul|aug|sep|oct|nov|dec)(?![\\p{L}])|(?:january|february|march|april|june|july|august|september|october|november|december)(?![\\p{L}])" +
            "|(?:thứ|tháng|ngày) \\d|t[2-7](?![\\p{L}\\p{N}])|cn(?![\\p{L}\\p{N}])|\\d{1,2}[/:]\\d{1,2}|\\d{1,2} ?(?:am|pm)(?![\\p{L}]))", RegexOption.IGNORE_CASE)
    }
}

/**
 * How a request was understood, so that the same words needn't be read by the model again. It holds no words, only where in the request
 * each value of the form stands, and it only counts for exactly that request.
 */
object Reading {
    /** Null when a value can't be found in [goal] as it is, for example because it comes from "About you". */
    fun of(plan: Plan, goal: String): JSONObject? {
        if (plan.kind != Plan.Kind.LOOKUP && plan.kind != Plan.Kind.OTHER) return null
        fun spot(value: String): JSONArray? = goal.indexOf(value, ignoreCase = true).takeIf { it >= 0 }?.let { JSONArray().put(it).put(it + value.length) }
        val form = JSONObject()
        for (name in plan.filled.keys()) {
            val value = plan.filled.opt(name)
            if (value is JSONArray) {
                val spots = JSONArray()
                for (i in 0 until value.length()) value.optString(i).trim().takeIf { Wish.has(goal, it) }?.let { spots.put(spot(it) ?: return null) }
                form.put(name, JSONObject().put("all", spots))
            } else if (value is String) {
                // What isn't in the request doesn't count in a [Wish] either.
                value.trim().takeIf { it != "null" && Wish.has(goal, it) }?.let { form.put(name, spot(it) ?: return null) }
            } else return null
        }
        return JSONObject().put("kind", plan.kind.name).put("form", form)
    }

    /** The plan for [goal] from what [of] kept, or null. */
    fun plan(goal: String, saved: JSONObject): Plan? = runCatching {
        fun words(a: JSONArray) = goal.substring(a.getInt(0), a.getInt(1))
        val form = saved.getJSONObject("form")
        Plan(Plan.Kind.valueOf(saved.getString("kind")), goal).also { plan ->
            for (name in form.keys()) plan.filled.put(name, form.optJSONArray(name)?.let(::words) ?: form.getJSONObject(name).getJSONArray("all").let { all -> JSONArray(List(all.length()) { words(all.getJSONArray(it)) }) })
        }
    }.getOrNull()
}
