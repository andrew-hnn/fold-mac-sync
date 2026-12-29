package io.github.andrewhnn.agent.suggest

import io.github.andrewhnn.agent.task.Agenda
import io.github.andrewhnn.agent.task.Event
import java.text.Normalizer
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime

/**
 * What a selected text is good for besides a question: an appointment or a way to go. Code finds both on the phone, and only when
 * they are plain to see, because a missing button is better than a wrong date.
 */
object Picks {
    /** The one appointment in [text], or null when it names no day and time that are still to come. */
    fun event(text: String, now: LocalDateTime): Event? {
        val said = Normalizer.normalize(text, Normalizer.Form.NFC)
        val low = said.lowercase()
        if (DOUBT.any { it.containsMatchIn(low) }) return null
        val dates = dates(low, now.toLocalDate())
        val time = time(low)
        val day = when {
            dates == null -> return null
            dates.size > 1 -> return null
            dates.size == 1 -> dates.first()
            time == null -> return null
            // "At 19:30" alone is the next time that it is so late.
            else -> now.toLocalDate().let { if (it.atTime(time) > now) it else it.plusDays(1) }
        }
        if (day < now.toLocalDate()) return null
        val title = said.lineSequence().map { it.trim() }.first { it.isNotEmpty() }.let { if (it.length <= 60) it else it.take(60).substringBeforeLast(' ') + "…" }
        val start = day.atTime(time ?: LocalTime.MIDNIGHT)
        return Event(title, start, if (time == null) start.plusDays(1) else start.plusHours(1), time == null, place(said).orEmpty())
    }

    /** The days that [low] names. Null when one of them can't be told. */
    private fun dates(low: String, today: LocalDate): Set<LocalDate>? {
        val written = DATES.flatMap { (words, read) -> words.findAll(low).map { m -> read(m.groupValues.drop(1)) } }
        if (written.isEmpty() && UNREAD.containsMatchIn(low)) return null
        if (written.isNotEmpty()) return written.map { (d, m, y) -> day(d, m, y, today) ?: return null }.toSet()
        val days = Agenda.days(low, today)
        return when {
            !days.named -> emptySet()
            days.first == days.last -> setOf(days.first)
            // "Next week" is no day.
            else -> null
        }
    }

    private fun day(d: Int, m: Int, y: Int?, today: LocalDate): LocalDate? = runCatching {
        if (y != null) LocalDate.of(if (y < 100) 2000 + y else y, m, d)
        // In December, "5 January" is the next one.
        else LocalDate.of(today.year, m, d).let { if (it < today.minusMonths(6)) it.plusYears(1) else it }
    }.getOrNull()

    /** The first time of day, which is when it begins. */
    private fun time(low: String): LocalTime? = TIMES.flatMap { (words, half) -> words.findAll(low).map { it to half } }.minByOrNull { it.first.range.first }?.let { (m, half) ->
        val (h, min, part) = m.groupValues.drop(1)
        var hour = h.toInt()
        val late = part.trim().let { it.startsWith("p") || it in LATE }
        val early = part.trim().startsWith("a")
        if (late && hour < 12 || part.trim() == "trưa" && hour in 1..4) hour += 12
        if (early && hour == 12) hour = 0
        runCatching { LocalTime.of(hour, if (min == "rưỡi") 30 else min.toIntOrNull() ?: half) }.getOrNull()
    }

    /** The street address in [text], or null. */
    fun place(text: String): String? = Normalizer.normalize(text, Normalizer.Form.NFC).lineSequence().firstNotNullOfOrNull { line ->
        ADDRESS.findAll(line).map { it.value.trim().trimEnd('.', ',') }.firstOrNull { a -> (',' in a || STREET.containsMatchIn(a)) && !MONTHLY.containsMatchIn(a) }
    }

    /** [all] with [text] in the place of [was]. Null when [was] isn't in it, or more than once. */
    fun swap(all: String, was: String, text: String): String? {
        val at = all.indexOf(was)
        return if (was.isBlank() || at < 0 || all.indexOf(was, at + 1) >= 0) null else all.replaceRange(at, at + was.length, inside(all.take(at), was, text, all.drop(at + was.length)))
    }

    /** [text] without the capital and the full stop of a sentence of its own, where it stands in the middle of one between [before] and [after]. */
    private fun inside(before: String, was: String, text: String, after: String): String {
        fun first(s: String) = s.trimStart().takeWhile { it.isLetter() }
        val runsOn = before.trimEnd(' ').lastOrNull().let { it != null && it !in ".!?…:\n" }
        val goesOn = after.trimStart(' ').firstOrNull().let { it != null && it != '\n' }
        val at = text.indexOfFirst { !it.isWhitespace() }
        // Any other first word can be a name.
        val small = if (runsOn && at >= 0 && first(was) != first(text) && first(was) == first(text).lowercase()) text.replaceRange(at, at + 1, text[at].lowercase()) else text
        val end = small.trimEnd()
        return if (goesOn && end.endsWith('.') && !end.endsWith("..") && !was.trimEnd().endsWith('.')) end.dropLast(1) + small.drop(end.length) else small
    }

    /**
     * Whether a field of a web page surely holds plain text. An editor, as in web mail, can look the same but keep bold words and links, which
     * would be lost. [type] is Android's `inputType`: Chrome gives one only to an input. [role] and [display] are Chrome's own words: a text
     * area lies in the line unless its page says otherwise, an editor doesn't.
     */
    fun plainField(type: Int, role: String, display: String) = type != 0 || role == "textField" && display == "inline-block"

    /** [text] with the spaces and line breaks around it that [was] had, so that it doesn't grow together with its neighbours. */
    fun edged(was: String, text: String) = was.takeWhile { it.isWhitespace() } + text.trim() + was.takeLastWhile { it.isWhitespace() }

    /** Whether an app may have written [text] in its own way, such as a phone number with spaces. */
    fun alike(a: String, b: String) = a == b || letters(a).let { it.isNotEmpty() && it == letters(b) }
    private fun letters(s: String) = Normalizer.normalize(s, Normalizer.Form.NFC).filter { it.isLetterOrDigit() }

    /** The request that takes the user to [place], in words that Agent takes for a ride. */
    fun ride(place: String) = "Book a ride to $place"

    private const val MONTH = "jan(?:uary)?|feb(?:ruary)?|mar(?:ch)?|apr(?:il)?|may|june?|july?|aug(?:ust)?|sept?(?:ember)?|oct(?:ober)?|nov(?:ember)?|dec(?:ember)?"
    private val MONTHS = listOf("jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec")
    private fun month(name: String) = MONTHS.indexOfFirst { name.startsWith(it) } + 1
    private fun words(any: String) = Regex("(?<![\\p{L}\\p{N}/.,-])(?:$any)(?![\\p{L}\\p{N}/-])")
    /** Day, month, year. */
    private val DATES = listOf<Pair<Regex, (List<String>) -> Triple<Int, Int, Int?>>>(
        words("(20\\d\\d)-(\\d{1,2})-(\\d{1,2})") to { g -> Triple(g[2].toInt(), g[1].toInt(), g[0].toInt()) },
        // The day comes first, as everywhere in Agent.
        words("(\\d{1,2})[/.-](\\d{1,2})[/.-](20\\d\\d|\\d\\d)") to { g -> Triple(g[0].toInt(), g[1].toInt(), g[2].toInt()) },
        words("(\\d{1,2})/(\\d{1,2})") to { g -> Triple(g[0].toInt(), g[1].toInt(), null) },
        words("(\\d{1,2}) tháng (\\d{1,2})(?:(?:,? năm |/)(20\\d\\d))?") to { g -> Triple(g[0].toInt(), g[1].toInt(), g[2].toIntOrNull()) },
        words("(\\d{1,2})(?:st|nd|rd|th)? (?:of )?($MONTH)\\.?(?:,? (20\\d\\d))?") to { g -> Triple(g[0].toInt(), month(g[1]), g[2].toIntOrNull()) },
        words("($MONTH)\\.? (\\d{1,2})(?:st|nd|rd|th)?(?![:h])(?:,? (20\\d\\d))?") to { g -> Triple(g[1].toInt(), month(g[0]), g[2].toIntOrNull()) },
    )
    /** A month next to a number that [DATES] couldn't read. */
    private val UNREAD = Regex("\\d(?:st|nd|rd|th)? ?(?:of )?(?:$MONTH)(?!\\p{L})|(?<!\\p{L})(?:$MONTH)\\.? \\d|\\d tháng \\d")
    /** Several days, a time that gets its half of the day from a later one, midnight, which belongs to two days, and other places' time. */
    private val DOUBT = listOf(
        Regex("\\d(?:st|nd|rd|th)? ?[-–] ?\\d{1,2}(?:st|nd|rd|th)? (?:of )?(?:$MONTH|tháng)(?!\\p{L})"),
        Regex("(?<!\\p{L})(?:$MONTH)\\.? \\d{1,2}(?:st|nd|rd|th)? ?[-–] ?\\d{1,2}(?![\\d:.h]| ?[ap]\\.?m)"),
        Regex("(?<![\\d:.h])(?<!(?:$MONTH)\\.? )\\d{1,2}(?:[:.]\\d{2})? ?(?:[-–]|to|until|đến) ?\\d{1,2}(?:[:.]\\d{2})? ?(?:[ap]\\.?m)(?!\\p{L})"),
        Regex("\\d ?(?:h|giờ)?(?: ?\\d{2})? (?:đêm|khuya)(?!\\p{L})|(?<!\\d)12 ?(?:h|giờ|:00) ?(?:tối)|midnight|nửa đêm"),
        Regex("(?:\\d|[ap]\\.?m) ?\\(?(?:[ecmp][sd]?t|cest|bst|ist|jst|kst|sgt|aest|aedt|utc|gmt)(?!\\p{L})(?! ?\\+ ?0?7)"),
    )
    private const val PART = "sáng|trưa|chiều|tối"
    private val LATE = setOf("chiều", "tối")
    /** Hour, minutes and the part of the day. */
    private val TIMES = listOf(
        Regex("(?<![\\d:.,])(\\d{1,2})[:.](\\d{2}) ?([ap]\\.?m)(?![\\p{L}\\d])") to 0,
        Regex("(?<![\\d:.,])(\\d{1,2}):(\\d{2})(?::\\d{2})?( (?:$PART))?(?![\\p{L}\\d:])") to 0,
        Regex("(?<![\\d:.,])(\\d{1,2})()? ?([ap]\\.?m)(?![\\p{L}\\d])") to 0,
        Regex("(?<![\\d:.,])(\\d{1,2}) ?(?:h|giờ)(?: ?(\\d{2}|rưỡi))?( (?:$PART))?(?![\\p{L}\\d])") to 0,
    )

    private const val PIECE = "(?:\\p{Lu}[\\p{L}.']*|\\d{1,3}[A-Za-z]?|(?i:quận|phường|đường|phố|thành phố|tp\\.?|tầng|lầu)(?![\\p{L}]))"
    /** A number, a street with a capital, and what follows between commas. */
    private val ADDRESS = Regex("(?<![\\p{L}\\d/:.,])(?:[Ss]ố )?\\d{1,4}[A-Za-z]?(?:[/-]\\d{1,4}[A-Za-z]?)* (?:(?:[Đđ]ường|[Pp]hố|[Nn]gõ|[Hh]ẻm) )?\\p{Lu}[\\p{L}.']*(?: $PIECE)*(?:, ?$PIECE(?: $PIECE)*)*")
    private val STREET = Regex("(?<![\\p{L}])(?:đường|phố|ngõ|hẻm|street|st|road|rd|avenue|ave|lane|boulevard|blvd|quận|phường)(?![\\p{L}])", RegexOption.IGNORE_CASE)
    private val MONTHLY = Regex("^\\d{1,2} (?:$MONTH|Tháng)(?![\\p{L}])", RegexOption.IGNORE_CASE)
}
