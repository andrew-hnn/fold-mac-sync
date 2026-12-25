package io.github.andrewhnn.agent.task

import org.json.JSONObject
import java.text.Normalizer

/**
 * What has to be true at the end of a task. The list has the same lines for every request, so no kind of task needs one of its own: the
 * right [thing] by its name, [wanted] for it, every one of [details], and the last tap left to the user. What the user didn't mention
 * stays as the app has it. The model takes the words out of the request, and code checks them against it.
 */
class Wish(val thing: String, val wanted: String, val details: List<String>, private val looks: Boolean, /** For a request to switch something: whether it should be on. */ val on: Boolean? = null) {
    /** What is looked for, for a question. */
    val what = if (wanted.isEmpty()) thing else if (looks) "$wanted of $thing" else "$thing, $wanted"

    /** The list in short, for the notification. */
    val steps = listOf("Find ${short(thing)}") + (if (looks || wanted.isEmpty()) emptyList() else listOf(short(wanted).replaceFirstChar(Char::uppercase))) +
        details.map(::short) + if (looks) "Read the answer" else "Leave the last tap to you"

    /**
     * The details that [s] doesn't show as they were asked for. One line has to have all the words, and a choice has to be the selected
     * one. A limit or a "not" can't be seen in one line, so those are always for the user to check.
     */
    fun missing(s: Screen) = details.filter { d -> LIMIT.containsMatchIn(d) || NOT.containsMatchIn(d) || s.items.none { (!it.target || it.on || it.field) && has(it.text, d.replace(AT, "")) } }

    /** The switch of [thing] on [s], by exactly its name. */
    fun switch(s: Screen) = s.items.filter { it.switch && same(name(it), thing) }.singleOrNull()

    /** A line of [s] that shows [thing] as [wanted], or null. A button that would do it shows nothing yet. */
    fun shown(s: Screen): Screen.Item? {
        if (wanted.isEmpty() || on != null || missing(s).isNotEmpty()) return null
        val there = s.items.any { has(it.text, thing) }
        return s.items.firstOrNull { !it.field && has(it.text, wanted) && (has(it.text, thing) && !same(it.text, wanted) || there && it.on) && Guard.taps(it, s, Plan.Kind.LOOKUP) }
    }

    /** Whether [line] is the very choice that was asked for: tapping it makes it so at once. */
    fun chooses(line: Screen.Item, s: Screen) = wanted.isNotEmpty() && !line.field && !same(name(line), thing) &&
        (same(name(line), wanted) || has(wanted, name(line)) && s.items.any { it.on && it.tappable && it != line && kotlin.math.abs(it.x - line.x) < s.width / 10 })

    companion object {
        const val FORM = """- thing (text): the person, place, setting or other thing that the request is about.
- wanted (text): what the user wants to know about it, or what it should become.
- day (text): the day and the time that the request names.
- details (list of texts): every other limit, number and choice that the request names, one in each entry.
Each text is a few words copied from the request. A field that the request says nothing about is empty."""
        val SHAPE = Shape.needs(listOf("thing"), "thing" to Shape.TEXT, "wanted" to Shape.TEXT, "day" to Shape.TEXT, "details" to Shape.TEXTS)

        /** The list from the filled in [form]. Words that aren't in the [goal] are the model's own and don't count. Days and numbers that it left out do. */
        fun of(form: JSONObject, goal: String, looks: Boolean): Wish {
            fun said(name: String) = form.optString(name).trim().takeIf { it != "null" && has(goal, it) }.orEmpty()
            val thing = said("thing")
            val wanted = said("wanted")
            val details = (listOf(said("day")) + form.optJSONArray("details")?.let { a -> List(a.length()) { a.optString(it).trim() } }.orEmpty().filter { has(goal, it) })
                .filter { it.isNotEmpty() && it != thing && it != wanted }.toMutableList()
            fun add(part: String) { details.removeAll { has(part, it) }; details += part }
            fun covered(part: String) = (details + thing + wanted).any { has(it, part) }
            // What the words around a number say belongs to it: "under 50k", "4 pm", "Landmark 81".
            for (n in NUMBERS.findAll(goal)) {
                val (limit, before, number, after) = n.destructured
                val ways = if (limit.isNotEmpty()) listOf(limit + number + after) else listOf(number + after, before.replace(AT, "") + number).filter { it != number }.ifEmpty { listOf(number) }
                if (ways.none(::covered)) add(ways[0])
            }
            for (part in (NOT.findAll(goal) + Plan.days(goal)).map { it.value.trim() }) if (!covered(part)) add(part)
            val switch = goal.replace(NOT, " ").let { g -> listOf(ON, OFF).map { it.containsMatchIn(g) } }
            return Wish(thing.ifEmpty { goal.trim() }, wanted, details.distinct().take(MOST), looks, if (looks || switch[0] == switch[1]) null else switch[0])
        }

        /** The words of [s] without accents, in small letters. */
        fun words(s: String) = WORDS.findAll(Normalizer.normalize(s.lowercase(), Normalizer.Form.NFD).replace(MARKS, "").replace('đ', 'd')).map { it.value }.toList()
        /** Whether [text] has every word of [part]. */
        fun has(text: String, part: String) = words(part).let { p -> p.isNotEmpty() && words(text).containsAll(p) }
        /** The same name, however it is written: "Wi-Fi" is "wifi". */
        fun same(a: String, b: String) = words(a).joinToString("").let { it.isNotEmpty() && it == words(b).joinToString("") }
        /** The name in a row, without its state and what stands under it. */
        fun name(line: Screen.Item) = line.label.substringBefore(", ").removeSuffix(" (on)").removeSuffix(" (off)")

        private fun short(s: String) = s.take(60)
        private const val MOST = 8
        private val WORDS = Regex("[\\p{L}\\p{N}]+(?:[.,:]\\d+)*")
        private val MARKS = Regex("\\p{Mn}+")
        private const val LIMITS = "(?:không quá|không dưới|ít nhất|nhiều nhất|tối đa|tối thiểu|dưới|trên|hơn|no more than|no less than|at most|at least|less than|more than|up to|under|below|above|over|before|after|within|trước|sau)"
        private val LIMIT = Regex("(?<![\\p{L}])$LIMITS(?![\\p{L}])", RegexOption.IGNORE_CASE)
        private val NUMBERS = Regex("(?:((?<![\\p{L}])$LIMITS )|(\\p{L}+ ))?((?<![\\p{L}\\p{N}])\\d+(?:[.,:]\\d+)*)((?: ?(?!(?:at|in|on|for|to|of|and|from|with|trên|ở|tại|cho|từ|lúc|đến|tới|và|dưới|ngày (?:mai|kia)|hôm|mai|today|tonight|tomorrow|next|this)(?![\\p{L}]))\\p{L}+(?: (?:sáng|trưa|chiều|tối|đêm)(?![\\p{L}]))?)?)", RegexOption.IGNORE_CASE)
        /** Says when, and a page shows the time without it. */
        private val AT = Regex("^(?:at|on|by|lúc|vào) ", RegexOption.IGNORE_CASE)
        /** What the user doesn't want, up to the end of that part. "Không quá" is a limit. */
        private val NOT = Regex("(?<![\\p{L}])(?:đừng|không(?! quá| dưới)|chưa|don['’]?t|do not|never|not|without|except|trừ)(?![\\p{L}])[^,.;]*", RegexOption.IGNORE_CASE)
        private val ON = Regex("(?<![\\p{L}])(?:(?:turn|switch) (?:[\\p{L}\\p{N}-]+ ){0,4}on|enable|bật)(?![\\p{L}])", RegexOption.IGNORE_CASE)
        private val OFF = Regex("(?<![\\p{L}])(?:(?:turn|switch) (?:[\\p{L}\\p{N}-]+ ){0,4}off|disable|tắt)(?![\\p{L}])", RegexOption.IGNORE_CASE)
    }
}
