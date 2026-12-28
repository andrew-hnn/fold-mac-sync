package io.github.andrewhnn.agent.task

import java.text.Normalizer
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.YearMonth

/**
 * The days that a request about the past names, worked out by code, because a small model gets dates wrong. Where the calendar takes
 * "Tuesday" for the next one, here it is the last one, and a date without a year is the latest that isn't still to come.
 * [rest] is the request without the words for the days.
 */
class Past private constructor(val first: LocalDate, val last: LocalDate, val rest: String, /** They are a whole month or year, even when it isn't over yet. */ val whole: Whole?) {
    enum class Whole { MONTH, YEAR }

    companion object {
        /** Null when [goal] names no day, or only days that are still to come. */
        fun of(goal: String, today: LocalDate): Past? {
            val said = plain(goal)
            val (where, span) = find(said, today) ?: return null
            var (first, last) = span
            var end = where.last + 1
            // "from 10 to 12 December" and "10/12 to 15/12".
            TO.matchAt(said, end)?.let { to ->
                val next = find(said.substring(to.range.last + 1), today)?.takeIf { it.first.first == 0 } ?: return@let
                last = next.second.second
                end = to.range.last + 1 + next.first.last + 1
                // Only the end says the year, or the days lie around New Year.
                if (first > last) first = if (first.minusDays(7) <= last) first.minusDays(7) else first.withYear(last.year).let { if (it > last) it.minusYears(1) else it }
            }
            if (first > today) return null
            val rest = (said.substring(0, where.first).replace(BEFORE, " ") + " " + said.substring(end)).replace(Regex("\\s+"), " ").trim()
            val whole = when (last) { year(first.year).second.takeIf { first.dayOfYear == 1 } -> Whole.YEAR; month(YearMonth.from(first)).second.takeIf { first.dayOfMonth == 1 } -> Whole.MONTH; else -> null }
            return Past(first, minOf(last, today), rest, whole)
        }

        fun plain(s: String): String = Normalizer.normalize(s, Normalizer.Form.NFC).lowercase().replace('’', '\'').replace(Regex("\\s+"), " ").trim()
        fun words(any: String) = Regex("(?<![\\p{L}\\p{N}])(?:$any)(?![\\p{L}\\p{N}])")

        /** The article, and not the name An. */
        const val AN = "an(?= (?!(?:in|on|at|and|or|about|of|if|is|ở|hôm)(?![\\p{L}]))[aeiou])"

        private fun find(said: String, today: LocalDate): Pair<IntRange, Pair<LocalDate, LocalDate>>? =
            WAYS.firstNotNullOfOrNull { (words, days) ->
                // A date that doesn't exist, such as 45/3, is no date.
                words.findAll(said).firstNotNullOfOrNull { m -> runCatching { days(m.groupValues.map { it.trim() }, today) }.getOrNull()?.let { m.range to it } }
            }

        private fun day(d: LocalDate) = d to d
        private fun month(m: YearMonth) = m.atDay(1) to m.atEndOfMonth()
        private fun week(d: LocalDate) = d.with(DayOfWeek.MONDAY).let { it to it.plusDays(6) }
        private fun year(y: Int) = LocalDate.of(y, 1, 1) to LocalDate.of(y, 12, 31)

        private fun date(d: String, m: Int, y: String, today: LocalDate): LocalDate {
            if (y.isNotEmpty()) return LocalDate.of(full(y), m, d.toInt())
            // 29 February isn't in every year.
            return (0..4).firstNotNullOf { back -> runCatching { LocalDate.of(today.year - back, m, d.toInt()) }.getOrNull()?.takeIf { it <= today } }
        }
        private fun full(y: String) = y.toInt().let { if (it < 100) 2000 + it else it }
        private fun monthOf(m: Int, y: String, today: LocalDate) =
            month(if (y.isNotEmpty()) YearMonth.of(full(y), m) else YearMonth.of(today.year, m).let { if (it > YearMonth.from(today)) it.minusYears(1) else it })
        private fun number(name: String) = MONTHS.indexOfFirst { name.startsWith(it) } + 1

        /** The last such day before today, or the one in the week before this one. */
        private fun weekday(name: String, lastWeek: Boolean, today: LocalDate): LocalDate {
            val n = WEEK.indexOfFirst { it.matches(name) }
            val monday = today.with(DayOfWeek.MONDAY)
            if (lastWeek) return monday.minusDays(7).plusDays(n.toLong())
            return monday.plusDays(n.toLong()).let { if (it >= today) it.minusDays(7) else it }
        }
        private fun ago(n: String) = COUNT[n]?.toLong() ?: n.toLong()

        private val MONTHS = listOf("jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec")
        private const val LONG = "january|february|march|april|may|june|july|august|september|october|november|december"
        private const val MONTH = "(?:$LONG|jan|feb|mar|apr|jun|jul|aug|sept?|oct|nov|dec)\\.?"
        private const val YEAR = "(?:19|20)\\d\\d"
        private val WEEK = listOf("monday|thứ (?:hai|2)", "tuesday|thứ (?:ba|3)", "wednesday|thứ (?:tư|4)", "thursday|thứ (?:năm|5)", "friday|thứ (?:sáu|6)", "saturday|thứ (?:bảy|7)", "sunday|chủ nhật|cn").map(::Regex)
        private val WEEKDAY = WEEK.joinToString("|") { it.pattern }
        private val COUNT = mapOf("a" to 1, "one" to 1, "một" to 1, "two" to 2, "hai" to 2, "three" to 3, "ba" to 3, "four" to 4, "bốn" to 4, "five" to 5, "năm" to 5, "six" to 6, "sáu" to 6, "seven" to 7, "bảy" to 7)
        private val N = "(\\d{1,3}|${COUNT.keys.joinToString("|")})"
        /** What joins a day to the request. */
        private val BEFORE = Regex("(?:(?<![\\p{L}\\p{N}])(?:on|from|in|at|of|during|since|between|dated|taken|the|last|this|ngày|vào|hôm|trong|từ|của|lúc|cách đây|$WEEKDAY)[\\s,]*)+$")
        private val TO = Regex("\\s*(?:-|–|to|until|and|đến|tới)\\s*(?:the |ngày )?")

        private val WAYS = listOf<Pair<Regex, (List<String>, LocalDate) -> Pair<LocalDate, LocalDate>>>(
            words("($YEAR)-(\\d{1,2})-(\\d{1,2})") to { g, t -> day(date(g[3], g[2].toInt(), g[1], t)) },
            // "10 to 12 December", "December 10-12", "10 đến 12 tháng 12"
            words("(\\d{1,2})(?:st|nd|rd|th)? ?(?:-|–|to|until|đến|tới) ?(\\d{1,2})(?:st|nd|rd|th)? (?:of )?($MONTH)(?:,? ($YEAR))?") to { g, t -> date(g[2], number(g[3]), g[4], t).let { it.withDayOfMonth(g[1].toInt()) to it } },
            words("($MONTH) (\\d{1,2})(?:st|nd|rd|th)? ?(?:-|–|to|until) ?(\\d{1,2})(?:st|nd|rd|th)?(?!\\d|[/:])(?:,? ($YEAR))?") to { g, t -> date(g[3], number(g[1]), g[4], t).let { it.withDayOfMonth(g[2].toInt()) to it } },
            words("(?<!/)(\\d{1,2}) ?(?:-|–|đến|tới) ?(?:ngày )?(\\d{1,2})(?: tháng |/)(\\d{1,2})(?:(?: năm |/| )($YEAR))?") to { g, t -> date(g[2], g[3].toInt(), g[4], t).let { it.withDayOfMonth(g[1].toInt()) to it } },
            // The day comes first, as everywhere in Agent.
            words("(\\d{1,2})[/.-](\\d{1,2})[/.-]($YEAR|\\d\\d)") to { g, t -> day(date(g[1], g[2].toInt(), g[3], t)) },
            words("(\\d{1,2})/(\\d{1,2})(?!/)") to { g, t -> day(date(g[1], g[2].toInt(), "", t)) },
            words("(\\d{1,2}) tháng (\\d{1,2})(?:(?:,? năm |/|,? )($YEAR))?") to { g, t -> day(date(g[1], g[2].toInt(), g[3], t)) },
            words("($MONTH) (\\d{1,2})(?:st|nd|rd|th)?(?![/:])(?:,? ($YEAR))?") to { g, t -> day(date(g[2], number(g[1]), g[3], t)) },
            words("(\\d{1,2})(?:st|nd|rd|th)? (?:of )?($MONTH)(?:,? ($YEAR))?") to { g, t -> day(date(g[1], number(g[2]), g[3], t)) },
            words("(?:the )?day before yesterday|hôm kia") to { _, t -> day(t.minusDays(2)) },
            words("yesterday(?:'s)?|last night|hôm qua|(?:tối|đêm|sáng|trưa|chiều) (?:hôm )?qua") to { _, t -> day(t.minusDays(1)) },
            words("today(?:'s)?|tonight|this (?:morning|afternoon|evening)|hôm nay|(?:tối|sáng|trưa|chiều) nay") to { _, t -> day(t) },
            // "thứ ba tuần trước" is a Tuesday, not three weeks ago.
            words("($WEEKDAY) (?:of )?(?:last week|tuần (?:trước|rồi|vừa rồi))") to { g, t -> day(weekday(g[1], true, t)) },
            words("(?:the )?(?:last|past) $N days|$N ngày (?:qua|gần đây|vừa qua)") to { g, t -> t.minusDays(ago(g[1].ifEmpty { g[2] })) to t },
            words("(?:the )?(?:last|past) $N weeks|$N tuần (?:qua|gần đây|vừa qua)") to { g, t -> t.minusWeeks(ago(g[1].ifEmpty { g[2] })) to t },
            words("(?:the )?past week") to { _, t -> t.minusDays(7) to t },
            words("$N (?:days? ago|(?:ngày|hôm) trước)|cách đây $N ngày") to { g, t -> day(t.minusDays(ago(g[1].ifEmpty { g[2] }))) },
            words("$N (?:weeks? ago|tuần trước)") to { g, t -> week(t.minusWeeks(ago(g[1]))) },
            words("$N (?:months? ago|tháng trước)") to { g, t -> month(YearMonth.from(t).minusMonths(ago(g[1]))) },
            words("$N (?:years? ago|năm trước)") to { g, t -> year(t.year - ago(g[1]).toInt()) },
            words("last weekend|cuối tuần (?:trước|rồi|vừa rồi|qua)") to { _, t -> week(t).first.let { it.minusDays(2) to it.minusDays(1) } },
            words("(?:this |the )?weekend|cuối tuần(?: này)?") to { _, t -> week(t).let { (monday, sunday) -> if (t.dayOfWeek >= DayOfWeek.SATURDAY) monday.plusDays(5) to sunday else monday.minusDays(2) to monday.minusDays(1) } },
            words("(?:last |past |this )?($WEEKDAY)(?: (?:vừa rồi|vừa qua|rồi|này))?") to { g, t -> day(weekday(g[1], false, t)) },
            words("last week|tuần (?:trước|rồi|vừa rồi|qua)") to { _, t -> week(t.minusWeeks(1)) },
            words("this week|tuần này") to { _, t -> week(t) },
            words("last month|tháng (?:trước|rồi|vừa rồi)") to { _, t -> month(YearMonth.from(t).minusMonths(1)) },
            words("this month|tháng này") to { _, t -> month(YearMonth.from(t)) },
            words("last year|năm (?:ngoái|trước|rồi)") to { _, t -> year(t.year - 1) },
            words("this year|năm nay") to { _, t -> year(t.year) },
            words("tháng (\\d{1,2})(?:(?:,? năm |/| )($YEAR))?") to { g, t -> monthOf(g[1].toInt(), g[2], t) },
            words("(\\d{1,2})/($YEAR)") to { g, t -> monthOf(g[1].toInt(), g[2], t) },
            // Alone, "may" and "march" are other words too.
            words("($MONTH),? ($YEAR)") to { g, t -> monthOf(number(g[1]), g[2], t) },
            Regex("(?<=(?:^|[^\\p{L}])(?:in|from|of|during|since|last|this) )($LONG)(?![\\p{L}\\p{N}])") to { g, t -> monthOf(number(g[1]), "", t) },
            words("(?:năm )?($YEAR)") to { g, t -> year(g[1].toInt()) },
        )
    }
}
