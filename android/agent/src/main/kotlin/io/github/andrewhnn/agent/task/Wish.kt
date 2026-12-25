package io.github.andrewhnn.agent.task

import org.json.JSONObject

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

    /** The details that [s] doesn't show. All of a detail's numbers have to be there, or half of its words when it has none. */
    fun missing(s: Screen) = details.filter { d ->
        val numbers = DIGITS.findAll(d).map { it.value }.toList()
        val shown = s.items.map { it.text }
        if (numbers.isEmpty()) shown.none { Walk.named(it, d) } else numbers.any { n -> shown.none { n in DIGITS.findAll(it).map { m -> m.value } } }
    }

    companion object {
        const val FORM = """- thing (text): the person, place, setting or other thing that the request is about.
- wanted (text): what the user wants to know about it, or what it should become.
- day (text): the day and the time that the request names.
- details (list of texts): every other limit, number and choice that the request names, one in each entry.
Each text is a few words of the request. A field that the request says nothing about is empty."""
        val SHAPE = Shape.needs(listOf("thing"), "thing" to Shape.TEXT, "wanted" to Shape.TEXT, "day" to Shape.TEXT, "details" to Shape.TEXTS)

        /** The list from the filled in [form]. Words that aren't in the [goal] are the model's own and don't count, and a number that it left out does. */
        fun of(form: JSONObject, goal: String, looks: Boolean): Wish {
            fun said(name: String) = form.optString(name).trim().takeIf { it != "null" && Walk.named(goal, it) }.orEmpty()
            val thing = said("thing").ifEmpty { goal.trim() }
            val wanted = said("wanted")
            val details = (listOf(said("day")) + (form.optJSONArray("details")?.let { a -> List(a.length()) { a.optString(it).trim() } }.orEmpty().filter { Walk.named(goal, it) }))
                .filter { it.isNotEmpty() && it != thing && it != wanted }.distinct().toMutableList()
            val kept = DIGITS.findAll((details + thing + wanted).joinToString(" ")).map { it.value }.toList()
            // The word before a number says what it is: "under 50k".
            WITH_NUMBER.findAll(goal).filter { m -> DIGITS.findAll(m.value).any { it.value !in kept } }.forEach { details += it.value.trim() }
            return Wish(thing, wanted, details.take(MOST), looks, if (looks) null else if (OFF.containsMatchIn(goal)) false else if (ON.containsMatchIn(goal)) true else null)
        }

        private fun short(s: String) = s.take(60)
        private const val MOST = 6
        private val DIGITS = Regex("\\d+")
        private val WITH_NUMBER = Regex("(?:\\p{L}+ )?\\d+(?:[.,:]\\d+)*(?: ?\\p{L}+)?")
        private val ON = Regex("(?<![\\p{L}])(?:(?:turn|switch) (?:\\p{L}+ ){0,4}on|enable|bật)(?![\\p{L}])", RegexOption.IGNORE_CASE)
        private val OFF = Regex("(?<![\\p{L}])(?:(?:turn|switch) (?:\\p{L}+ ){0,4}off|disable|tắt)(?![\\p{L}])", RegexOption.IGNORE_CASE)
    }
}
