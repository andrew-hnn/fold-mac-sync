package io.github.andrewhnn.agent.task

import org.json.JSONArray
import org.json.JSONObject
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

/** What Agent knows about each function from running it on this phone. */
interface Learned {
    /** How reliable [function] is, from 0 to 1. */
    fun trust(function: Fn): Double = FunctionMatch.trust(0, 0)
    fun ran(function: Fn, worked: Boolean) {}
    /** The argument that [function] turned out to need, or empty. */
    fun needs(function: Fn): String = ""
    fun needs(function: Fn, argument: String) {}
}

/**
 * Does a request with another app's function, so without any screen. [FunctionMatch] chooses the function by its score, and [ask]
 * only decides when that isn't sure. [ask] is Gemma on the phone and never Gemini, because what comes back can be a contact, a
 * note or a place. [confirm] shows the user what would run and waits for a yes or no. A look-up that brings nothing is followed by
 * the next function that fits.
 */
class FunctionRoute(
    private val functions: Functions,
    private val ask: Ask,
    private val confirm: suspend (Confirmation) -> Boolean,
    private val say: (String) -> Unit,
    private val learned: Learned = object : Learned {},
) {
    /** What to tell the user, or null when the task needs the app's screens. [app] is the package the user named, if any. */
    suspend fun run(goal: String, app: String?, label: (String) -> String): String? {
        var left = offers(functions, app, learned)
        repeat(TRIES) {
            val picked = when (val choice = FunctionMatch.choose(goal, left, app != null, learned::trust)) {
                FunctionMatch.Choice.Screen -> return null
                is FunctionMatch.Choice.Use -> choice.offer.also { say("Function: ${it.function.name}, score %.2f".format(Locale.ROOT, choice.score)) }
                is FunctionMatch.Choice.Ask -> (choose(goal, choice.offers, label) ?: return null.also { say("Function: none, best score %.2f".format(Locale.ROOT, choice.best)) })
                    .also { say("Function: ${it.function.name}, chosen by Gemma") }
            }
            perform(goal, picked, label)?.let { return it }
            // Something that was only looked up can be looked up in another way, but never by changing something.
            if (picked.level != Level.READ) return null
            left = left.filter { it.level == Level.READ && it.function != picked.function }
        }
        return null
    }

    /** Runs [picked] and tells what came of it. Null when that was nothing. */
    private suspend fun perform(goal: String, picked: Offer, label: (String) -> String): String? {
        val function = picked.function
        val takes = picked.parameters.ifEmpty { learned.needs(function) }
        val arguments = if (takes.isEmpty()) "{}" else fill(goal, function, takes) ?: return null
        var result = functions.run(function, arguments)
        val reads = picked.level == Level.READ
        // Nothing ran, and the error can say what is missing. Only for reading: anything else may have happened all the same.
        if (reads && result is FunctionResult.Failed && MISUSED in result.why) {
            val missing = MISSING.find(result.why)?.groupValues?.get(1).orEmpty()
            say("The function needs ${missing.ifEmpty { "other arguments" }}")
            if (missing.isNotEmpty()) learned.needs(function, missing)
            if (ID.containsMatchIn(missing)) return null
            val again = fill(goal, function, takes.ifEmpty { missing }, result.why.take(200)) ?: return null
            if (again != arguments) result = functions.run(function, again)
            // Wrong arguments say nothing against the function.
            if (result is FunctionResult.Failed && MISUSED in result.why) return null
        }
        if (result is FunctionResult.NeedsConfirm) {
            if (!confirm(result.ask)) return "Done. I didn't run it."
            result = functions.run(function, result.ask.arguments, result.ask)
        }
        return when (result) {
            is FunctionResult.Done -> if (!reads || function.name.startsWith("show")) "Done with ${label(function.app)}: ${words(function.name)}.".also { learned.ran(function, true) }
                // The app was asked for its list and has none.
                else if (function.name.startsWith("find") && empty(result.output)) "Done: ${label(function.app)} has no ${words(function.name).removePrefix("find ")} for that.".also { learned.ran(function, true) }
                else answer(goal, lines(result.output)).also { learned.ran(function, it != null); if (it == null) say("The function gave no answer") }
            is FunctionResult.Failed -> {
                learned.ran(function, false)
                say("The function failed: ${if (result.private) "private" else result.why}")
                // Something that changes a thing may have worked all the same, and must not be done again on the screen.
                if (reads) null else "That may not have worked, please check ${label(function.app)}."
            }
            else -> null
        }
    }

    /** The arguments for [function] as JSON. [error] is what came back from the last try. */
    private fun fill(goal: String, function: Fn, takes: String, error: String = ""): String? = Plan.json(ask("""Fill in the arguments of a function from a request.
- Take each value from the request. A time such as "tomorrow at 7" counts from now.
- ? marks an optional argument: include it when the request gives its value.
Shape: one object with the arguments""",
        "Now: ${LocalDateTime.now().withNano(0)}\nFunction: ${function.name}($takes)" + (if (error.isEmpty()) "" else "\nThe last try gave this error: $error") + "\nRequest: $goal", Shape.ANY))?.toString()

    private fun choose(goal: String, offers: List<Offer>, label: (String) -> String): Offer? =
        Plan.json(ask("""Decide how to do a request on a phone. Each function has its app, its name and the arguments that it takes. Some have a description by the app in quotes.
- A function fits when it does everything that the request asks for, and the request gives the arguments that it takes.
- The app's screen is for every other request. Its number is 0.
Shape: {"id": <the number of the function that fits, or 0>}""",
            "Functions:\n${offers.mapIndexed { i, o -> "[${i + 1}] ${label(o.function.app)}: ${o.line}" + if (o.about.isEmpty()) "" else " \"${o.about.replace('"', '\'')}\"" }.joinToString("\n")}\n\nRequest: $goal", Shape.all("id" to Shape.numbers(0..offers.size))))
            ?.optString("id")?.let { NUMBER.find(it)?.value?.toIntOrNull() }?.let { offers.getOrNull(it - 1) }

    /** Null when [data] doesn't have the answer. */
    private fun answer(goal: String, data: String): String? {
        var room = 5_000
        val lines = data.lines().filter { it.isNotBlank() }.takeWhile { room -= it.length + 6; room > 0 }
        if (lines.isEmpty()) return null
        val reply = Plan.json(ask("""Answer a request from the data of a phone app. Each line starts with its number, such as L3.
- `ids`: the numbers of the lines that the answer comes from. Empty when the data is about something else.
- Entries can have a status. What comes next is among those that are on or scheduled. One that is off, dismissed or cancelled only counts when the request asks for such entries.
- `answer`: one or two sentences with the values from those lines. Name days and times the way the data does.
Shape: {"ids": [<numbers>], "answer": <text>}""", "It is now ${Plan.now()}.\nRequest: ${Plan.dated(goal)}\n\nData:\n${lines.mapIndexed { i, l -> "L${i + 1}: $l" }.joinToString("\n")}",
            Shape.needs(listOf("ids"), "ids" to Shape.list(lines.indices.map { it + 1 }), "answer" to Shape.TEXT))) ?: return null
        val proof = NUMBER.findAll(reply.optString("ids")).mapNotNull { it.value.toIntOrNull()?.let { n -> lines.getOrNull(n - 1) } }.distinct().toList()
        if (proof.isEmpty()) return null
        val text = reply.optString("answer").trim()
        // A date or an amount that these lines lack was made up, or belongs to another line. Then the data speaks for itself.
        val known = numbers(proof.joinToString("\n") + "\n$goal").toSet()
        val invented = numbers(text).any { it !in known && !(it < 12 && it + 12 in known) }
        if (invented) say("The answer had numbers that its lines lack")
        return "Done: " + if (invented || text.isEmpty() || text == "null") proof.joinToString("\n").take(600) else text
    }
    private fun numbers(text: String) = Regex("\\d{2,}").findAll(text).map { it.value.take(18).toLong() }

    /** "createAlarm" as "create alarm". */
    private fun words(name: String) = name.replace(Regex("(?<=[a-z])[A-Z]")) { " " + it.value.lowercase() }

    companion object {
        /** Functions for one request, before the screen has to do. */
        private const val TRIES = 3
        /** Some apps return only so many, without saying that there are more. */
        private const val FULL = 30
        /** Android's number for arguments that a function doesn't take. */
        private const val MISUSED = "code 1001"
        private val NUMBER = Regex("\\d+")
        private val MISSING = Regex("\\[([A-Za-z][A-Za-z0-9]{0,39})]")
        /** A request names things by what they are, never by the number that an app gave them. */
        private val ID = Regex("(?:^i|I)ds?$")

        /** What can be tried for a request: all but the functions that are known to need an id. */
        fun offers(functions: Functions, app: String?, learned: Learned) =
            functions.offer().filter { (app == null || it.function.app == app) && !ID.containsMatchIn(learned.needs(it.function)) }

        /** What a function returned as plain lines, one for each thing in a list, or nothing when it is empty. */
        fun lines(output: String, now: LocalDateTime = LocalDateTime.now()): String {
            val all = runCatching { JSONObject(output) }.getOrNull() ?: return output.trim()
            val value = single(all.opt("androidAppfunctionsReturnValue") ?: all)
            val lines = (if (value is JSONArray) (0 until value.length()).map { value.opt(it) } else listOf(value)).map { line(it, now) }.filter { it.isNotEmpty() }
            return (lines + listOfNotNull("(there may be more)".takeIf { lines.size >= FULL })).joinToString("\n")
        }

        /** A list was returned, and nothing is in it. */
        fun empty(output: String) = runCatching { JSONObject(output) }.getOrNull()?.optJSONArray("androidAppfunctionsReturnValue")?.length() == 0

        private fun line(v: Any?, now: LocalDateTime, key: String = ""): String = when (val it = single(v)) {
            null, JSONObject.NULL -> ""
            is JSONObject -> time(it) ?: (if (key.isEmpty()) null else only(it))?.let { v -> line(v, now, key) } ?: it.keys().asSequence().mapNotNull { k -> line(it.opt(k), now, k).takeIf { t -> t.isNotEmpty() }?.let { t -> "${k.removeSuffix("Millis").removeSuffix("Epoch")}: $t" } }.joinToString(", ")
            is JSONArray -> (0 until it.length()).map { i -> line(it.opt(i), now, key) }.filter { t -> t.isNotEmpty() }.joinToString(" / ")
            is Number -> if (key.endsWith("Millis")) millis(it.toLong(), key) else it.toString()
            else -> it.toString().trim().let { t -> repeats(t, now) ?: days(t, now) }
        }

        /** The value of an object with nothing else in it. Its name says no more than the name of the object. */
        private fun only(o: JSONObject): Any? = o.keys().asSequence().toList().singleOrNull()?.let(o::opt)?.takeIf { it is String || it is JSONObject }

        /** The calendar standard's rule for something that repeats, such as "RRULE:FREQ=WEEKLY;BYDAY=MO,TU", in words and with the next day. */
        private fun repeats(text: String, now: LocalDateTime): String? {
            if (!text.startsWith("RRULE:")) return null
            val parts = text.removePrefix("RRULE:").split(';').associate { it.substringBefore('=') to it.substringAfter('=') }
            val every = parts["INTERVAL"]?.toIntOrNull()?.takeIf { it > 1 }?.let { "every $it " }
            val on = DayOfWeek.entries.filter { it.name.take(2) in parts["BYDAY"].orEmpty().split(',') }
            if (on.isEmpty() || parts["FREQ"] != "WEEKLY") return when (parts["FREQ"]) { "DAILY" -> every?.plus("days") ?: "every day"; "WEEKLY" -> every?.plus("weeks") ?: "every week"; "MONTHLY" -> every?.plus("months") ?: "every month"; "YEARLY" -> every?.plus("years") ?: "every year"; else -> return null }
            fun name(d: DayOfWeek) = d.name.lowercase().replaceFirstChar(Char::uppercase)
            val today = now.toLocalDate()
            val next = (1L..7L).map(today::plusDays).first { it.dayOfWeek in on }.format(DateTimeFormatter.ofPattern("EEEE d MMMM", Locale.ENGLISH))
            return (if (on.size == 7) "every day" else "every " + on.joinToString(", ", transform = ::name)) + every?.let { ", " + it + "weeks" }.orEmpty() + if (today.dayOfWeek in on) " (today, and then $next)" else " (next $next)"
        }

        /** Names in Android say what a number of milliseconds is: a moment since 1970, or how long something takes. */
        private fun millis(n: Long, key: String): String {
            if (key.contains("epoch", ignoreCase = true)) return if (n <= 0) "" else LocalDateTime.ofInstant(Instant.ofEpochMilli(n), ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("EEEE d MMMM yyyy, HH:mm", Locale.ENGLISH))
            val s = n / 1_000
            return listOf(s / 3_600 to "h", s / 60 % 60 to "min", s % 60 to "s").filter { it.first > 0 }.joinToString(" ") { "${it.first} ${it.second}" }.ifEmpty { "0 s" }
        }

        /** The weekday behind a date, and the next date behind a weekday, because a small model can't work them out. */
        private fun days(text: String, now: LocalDateTime): String {
            val date = DateTimeFormatter.ofPattern("d MMMM", Locale.ENGLISH)
            val today = now.toLocalDate()
            return text.replace(DATE) { m -> runCatching { LocalDate.parse(m.value) }.getOrNull()?.let { "${m.value} (${it.format(DateTimeFormatter.ofPattern("EEEE", Locale.ENGLISH))})" } ?: m.value }
                .replace(WEEKDAY) { m ->
                    val next = (0L..6L).map(today::plusDays).first { it.dayOfWeek == DayOfWeek.valueOf(m.value.uppercase()) }
                    "${m.value} (" + (if (next == today) "today, and " + next.plus(1, ChronoUnit.WEEKS).format(date) else next.format(date)) + ")"
                }
        }
        private val DATE = Regex("(?<!\\d)\\d{4}-\\d{2}-\\d{2}(?!\\d)")
        private val WEEKDAY = Regex("(?<![\\p{L}(])(?:${DayOfWeek.entries.joinToString("|")})(?![\\p{L}])", RegexOption.IGNORE_CASE)

        /** App functions give a time of day as an object with its parts. */
        private fun time(o: JSONObject): String? {
            fun part(name: String) = single(o.opt(name))?.toString()?.toIntOrNull()
            val hours = part("hours") ?: return null
            if (o.keys().asSequence().any { it !in PARTS } || hours !in 0..23) return null
            return "%02d:%02d".format(Locale.ROOT, hours, part("minutes") ?: 0)
        }
        private val PARTS = setOf("hours", "minutes", "seconds", "nanos")

        /** Many values come wrapped in a list of one. */
        private fun single(v: Any?): Any? = if (v is JSONArray && v.length() == 1) single(v.opt(0)) else v
    }
}
