package io.github.andrewhnn.agent.recall

import java.text.Normalizer
import java.time.DayOfWeek
import java.time.LocalDate
import kotlin.math.abs

/** A detail that is useful on another page. Code finds them, so no model has to run while the user does something else. */
data class Clue(val kind: Kind, val text: String) {
    enum class Kind { CODE, PHONE, EMAIL, LINK, WHEN }

    companion object {
        private val EMAIL = Regex("[\\w.+-]+@[\\w-]+(?:\\.[\\w-]+)+")
        private val LINK = Regex("https?://[^\\s|]+[^\\s|.,;)]")
        /** Vietnamese numbers, and any with a country code. */
        private val PHONE = Regex("(?<![\\d.,+])(?:\\+\\d{1,3}[ .-]?\\d(?:[ .-]?\\d){6,11}|0[235789]\\d(?:[ .-]?\\d){7,8}|(?:1800|1900)(?:[ .-]?\\d){4,6})(?![\\d,])")
        /** What a code is called where it stands. Then it may have letters only, as an airline's has. */
        private const val NAMES = "(?:booking|reservation|confirmation|order|tracking|ticket|pnr|reference|ref|mã đặt chỗ|mã đơn(?: hàng)?|mã vé|mã vận đơn|mã đặt phòng|số vé|mã)" +
            "(?: (?:code|number|no|id|reference|ref))?\\.?(?: ?\\([a-z]{2,6}\\))?(?: (?:của bạn|của quý khách))?"
        private val NAMED = Regex("(?<![\\p{L}\\d])$NAMES(\\s*[:#|]\\s*(?:(?:is|là)\\s+)?|\\s+(?:is|là)\\s+|\\s+)#?([A-Z0-9][A-Z0-9-]{4,19})(?![\\p{L}\\d])", RegexOption.IGNORE_CASE)
        private val LABEL = Regex("$NAMES\\s*:?", RegexOption.IGNORE_CASE)
        /** A code to pay less is no detail of the user's. */
        private val VOUCHER = Regex("giảm giá|khuyến mãi|ưu đãi|nhập mã|voucher|coupon|promo|discount|% off", RegexOption.IGNORE_CASE)
        /** Letters and digits together. */
        private val CODE = Regex("(?<![\\p{L}\\d./@_-])(?=[A-Z-]*\\d)(?=[\\d-]*[A-Z])[A-Z\\d]{2,}(?:-?[A-Z\\d]+)*(?![\\p{L}\\d./@_])")
        private const val CLOCK = "\\d{1,2}(?::\\d{2}(?: ?[ap]m)?|h\\d{0,2}| ?[ap]m| giờ(?: \\d{1,2})?)"
        private const val DATE = "\\d{1,2}[/-]\\d{1,2}(?:[/-]\\d{2,4})?|\\d{1,2} (?:tháng|th) ?\\d{1,2}|\\d{1,2} (?:jan|feb|mar|apr|may|jun|jul|aug|sep|oct|nov|dec)[a-z]*|(?:jan|feb|mar|apr|may|jun|jul|aug|sep|oct|nov|dec)[a-z]* \\d{1,2}"
        private const val DAY = "tomorrow|tonight|(?:mon|tues|wednes|thurs|fri|satur|sun)day|(?:ngày |sáng |chiều |tối )mai|thứ (?:hai|ba|tư|năm|sáu|bảy)|chủ nhật"
        private val WHEN = Regex("(?<![\\p{L}\\d])(?:$CLOCK[^|]{0,20}?(?:$DATE|$DAY)|(?:$DATE|$DAY)[^|]{0,20}?$CLOCK)(?![\\p{L}\\d])", RegexOption.IGNORE_CASE)
        /** When a message came, which is no appointment. It is a part of its own at either end of the line. */
        private val STAMP = Regex("^\\s*(?:(?:$DATE|$DAY|yesterday|today|hôm (?:qua|nay))[, ]*)?(?:$CLOCK)?\\s*$", RegexOption.IGNORE_CASE)

        /** The details in line [i] of a page. The line before can say what a code is. */
        fun at(lines: List<String>, i: Int): List<Clue> {
            val before = lines.getOrNull(i - 1)?.trim()?.let { Normalizer.normalize(it, Normalizer.Form.NFC) }
            val own = of(lines[i])
            if (before == null || ' ' in lines[i].trim() || !LABEL.matches(before)) return own
            return (of("${before.removeSuffix(":").trim()}: ${lines[i].trim()}") + own).distinct()
        }

        fun all(lines: List<String>) = lines.indices.flatMap { at(lines, it) }.distinct()

        fun of(text: String): List<Clue> {
            val line = Normalizer.normalize(text, Normalizer.Form.NFC)
            val parts = line.split(" | ")
            val said = if (parts.size > 1) parts.dropWhile { STAMP.matches(it) }.dropLastWhile { STAMP.matches(it) }.joinToString(" | ") else line
            if (STAMP.matches(said)) return emptyList()
            val links = LINK.findAll(said).map { Clue(Kind.LINK, it.value) }.toList()
            val rest = said.replace(LINK, " ")
            val emails = EMAIL.findAll(rest).map { Clue(Kind.EMAIL, it.value) }.toList()
            val phones = PHONE.findAll(rest).map { Clue(Kind.PHONE, it.value.trim()) }.toList()
            val left = phones.fold(rest.replace(EMAIL, " ")) { s, p -> s.replace(p.text, " ") }
            // Capitals alone are only a code when the line says so: "ORDER HISTORY" has none.
            val named = NAMED.findAll(left).filter { m -> m.groupValues[2].any(Char::isDigit) || m.groupValues[1].isNotBlank() }.map { it.groupValues[2] }.filter { c -> c == c.uppercase() }
            val codes = if (VOUCHER.containsMatchIn(left)) emptyList() else (named + CODE.findAll(left).map { it.value })
                .filter { it.length in 5..20 && !(it.all(Char::isDigit) && it.length < 6) }.distinct().map { Clue(Kind.CODE, it) }.toList()
            return codes + phones + emails + links + WHEN.findAll(left).map { Clue(Kind.WHEN, it.value.trim()) }
        }

        private val NUMBERS = Regex("(\\d{1,2})(?:[/-]| (?:tháng|th) ?)(\\d{1,2})(?:[/-](\\d{2,4}))?")
        private const val MONTHS = "jan feb mar apr may jun jul aug sep oct nov dec"
        private val MONTH = Regex("(?:(\\d{1,2}) )?(${MONTHS.replace(' ', '|')})[a-z]*(?: (\\d{1,2}))?")
        private val WEEKDAYS = listOf("monday|thứ hai", "tuesday|thứ ba", "wednesday|thứ tư", "thursday|thứ năm", "friday|thứ sáu", "saturday|thứ bảy", "sunday|chủ nhật")

        /** The day that the words of a [Kind.WHEN] mean when they were on the screen on the day [seen], or null. */
        fun day(words: String, seen: LocalDate): LocalDate? {
            val said = words.lowercase()
            fun near(day: Int, month: Int) = (-1L..1L).mapNotNull { y -> runCatching { LocalDate.of(seen.year + y.toInt(), month, day) }.getOrNull() }.minByOrNull { abs(it.toEpochDay() - seen.toEpochDay()) }
            NUMBERS.find(said)?.let { m ->
                val (a, b, y) = m.destructured
                val year = y.toIntOrNull()?.let { if (it < 100) 2000 + it else it }
                fun date(day: Int, month: Int) = if (year != null) runCatching { LocalDate.of(year, month, day) }.getOrNull() else near(day, month)
                return date(a.toInt(), b.toInt()) ?: date(b.toInt(), a.toInt())
            }
            MONTH.find(said)?.let { m -> (m.groupValues[1].ifEmpty { m.groupValues[3] }).toIntOrNull()?.let { return near(it, MONTHS.split(' ').indexOf(m.groupValues[2]) + 1) } }
            val weekday = WEEKDAYS.indexOfFirst { Regex(it).containsMatchIn(said) }
            if (weekday >= 0) return (0L..6L).map(seen::plusDays).first { it.dayOfWeek == DayOfWeek.of(weekday + 1) }
            return if ("tonight" in said) seen else if ("tomorrow" in said || "mai" in said) seen.plusDays(1) else null
        }
    }
}
