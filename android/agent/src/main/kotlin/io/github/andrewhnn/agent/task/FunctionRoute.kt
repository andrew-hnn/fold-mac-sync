package io.github.andrewhnn.agent.task

import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDateTime

/**
 * Does a request with another app's function, so without any screen. [FunctionMatch] chooses the function by its score, and [ask]
 * only decides when that isn't sure. [ask] is Gemma on the phone and never Gemini, because what comes back can be a contact, a
 * note or a place. [confirm] shows the user what would run and waits for a yes or no. [trust] is how reliable a function is, and
 * [learn] is told whether it worked.
 */
class FunctionRoute(
    private val functions: Functions,
    private val ask: Ask,
    private val confirm: suspend (Confirmation) -> Boolean,
    private val say: (String) -> Unit,
    private val trust: (Fn) -> Double = { FunctionMatch.trust(it, 0, 0) },
    private val learn: (Fn, worked: Boolean) -> Unit = { _, _ -> },
) {
    /** What to tell the user, or null when the task needs the app's screens. [app] is the package the user named, if any. */
    suspend fun run(goal: String, app: String?, label: (String) -> String): String? {
        val offers = functions.offer().filter { app == null || it.function.app == app }
        val picked = when (val choice = FunctionMatch.choose(goal, offers, app != null, trust)) {
            FunctionMatch.Choice.Screen -> return null
            is FunctionMatch.Choice.Use -> choice.offer.also { say("Function: ${it.function.name}, score %.2f".format(java.util.Locale.ROOT, choice.score)) }
            is FunctionMatch.Choice.Ask -> (choose(goal, choice.offers, label) ?: return null.also { say("Function: none, best score %.2f".format(java.util.Locale.ROOT, choice.best)) })
                .also { say("Function: ${it.function.name}, chosen by Gemma") }
        }
        val function = picked.function
        val arguments = if (picked.parameters.isEmpty()) "{}" else Plan.json(ask("""Fill in the arguments of a function from a request.
- Take each value from the request. A time such as "tomorrow at 7" counts from now.
- ? marks an optional argument: include it when the request gives its value.
Shape: one object with the arguments""",
            "Now: ${LocalDateTime.now().withNano(0)}\nFunction: ${function.name}(${picked.parameters})\nRequest: $goal", Shape.ANY))?.toString() ?: return null
        var result = functions.run(function, arguments)
        if (result is FunctionResult.NeedsConfirm) {
            if (!confirm(result.ask)) return "Done. I didn't run it."
            result = functions.run(function, result.ask.arguments, result.ask)
        }
        val reads = picked.level == Level.READ && !function.name.startsWith("show")
        return when (result) {
            is FunctionResult.Done -> if (!reads) "Done with ${label(function.app)}: ${words(function.name)}.".also { learn(function, true) }
                // Nothing returned can mean that there is nothing, or that the app doesn't tell. The screen shows which.
                else answer(goal, lines(result.output)).also { learn(function, it != null); if (it == null) say("The function gave no answer") }
            is FunctionResult.Failed -> {
                learn(function, false)
                say("The function failed: ${if (result.private) "private" else result.why}")
                // Something that changes a thing may have worked all the same, and must not be done again on the screen.
                if (picked.level == Level.READ) null else "That may not have worked, please check ${label(function.app)}."
            }
            else -> null
        }
    }

    private fun choose(goal: String, offers: List<Offer>, label: (String) -> String): Offer? =
        Plan.json(ask("""Decide how to do a request on a phone.
- A function fits when it does everything that the request asks for.
- The app's screen is for every other request. Its number is 0.
Shape: {"id": <the number of the function that fits, or 0>}""",
            "Functions:\n${offers.mapIndexed { i, o -> "[${i + 1}] ${label(o.function.app)}: ${o.line}" }.joinToString("\n")}\n\nRequest: $goal", Shape.all("id" to Shape.numbers(0..offers.size))))
            ?.optString("id")?.toIntOrNull()?.let { offers.getOrNull(it - 1) }

    /** Null when [data] doesn't have the answer. */
    private fun answer(goal: String, data: String): String? {
        if (data.isBlank()) return null
        val text = Plan.json(ask("""Answer a request from the data of a phone app.
- `answer`: one or two sentences with the values from the data. Empty when the data is about something else.
- Name days and times the way the data does.
Shape: {"answer": <text>}""", "It is now ${Plan.now()}.\nRequest: ${Plan.dated(goal)}\n\nData:\n${data.take(5_000)}", Shape.all("answer" to Shape.TEXT)))?.optString("answer").orEmpty().trim()
        // A date or an amount that the data lacks was made up.
        val known = Regex("\\d{2,}").findAll("$data\n$goal").map { it.value.take(18).toLong() }.toSet()
        val invented = Regex("\\d{2,}").findAll(text).map { it.value.take(18).toLong() }.filter { it !in known && it + 12 !in known }.toList()
        if (invented.isNotEmpty()) return null.also { say("The answer had numbers that the data lacks") }
        return if (text.isEmpty() || text == "null") null else "Done: $text"
    }

    /** "createAlarm" as "create alarm". */
    private fun words(name: String) = name.replace(Regex("(?<=[a-z])[A-Z]")) { " " + it.value.lowercase() }

    companion object {
        /** Some apps return only so many, without saying that there are more. */
        private const val FULL = 30

        /** What a function returned as plain lines, one for each thing in a list, or nothing when it is empty. */
        fun lines(output: String): String {
            val all = runCatching { JSONObject(output) }.getOrNull() ?: return output.trim()
            val value = single(all.opt("androidAppfunctionsReturnValue") ?: all)
            val lines = (if (value is JSONArray) (0 until value.length()).map { value.opt(it) } else listOf(value)).map(::line).filter { it.isNotEmpty() }
            return (lines + listOfNotNull("(there may be more)".takeIf { lines.size >= FULL })).joinToString("\n")
        }

        private fun line(v: Any?): String = when (val it = single(v)) {
            null, JSONObject.NULL -> ""
            is JSONObject -> time(it) ?: it.keys().asSequence().mapNotNull { k -> line(it.opt(k)).takeIf { t -> t.isNotEmpty() }?.let { t -> "$k: $t" } }.joinToString(", ")
            is JSONArray -> (0 until it.length()).map { i -> line(it.opt(i)) }.filter { t -> t.isNotEmpty() }.joinToString(" / ")
            else -> it.toString().trim()
        }

        /** App functions give a time of day as an object with its parts. */
        private fun time(o: JSONObject): String? {
            fun part(name: String) = single(o.opt(name))?.toString()?.toIntOrNull()
            val hours = part("hours") ?: return null
            if (o.keys().asSequence().any { it !in PARTS } || hours !in 0..23) return null
            return "%02d:%02d".format(java.util.Locale.ROOT, hours, part("minutes") ?: 0)
        }
        private val PARTS = setOf("hours", "minutes", "seconds", "nanos")

        /** Many values come wrapped in a list of one. */
        private fun single(v: Any?): Any? = if (v is JSONArray && v.length() == 1) single(v.opt(0)) else v
    }
}
