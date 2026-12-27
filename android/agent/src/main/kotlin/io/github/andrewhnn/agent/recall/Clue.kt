package io.github.andrewhnn.agent.recall

/** A detail that is useful on another page. Code finds them, so no model has to run while the user does something else. */
data class Clue(val kind: Kind, val text: String) {
    enum class Kind { CODE, PHONE, EMAIL, LINK, WHEN }

    companion object {
        private val EMAIL = Regex("[\\w.+-]+@[\\w-]+(?:\\.[\\w-]+)+")
        private val LINK = Regex("https?://[^\\s|]+[^\\s|.,;)]")
        /** Vietnamese numbers, and any with a country code. */
        private val PHONE = Regex("(?<![\\d.,+])(?:\\+\\d{1,3}[ .-]?\\d(?:[ .-]?\\d){6,11}|0[235789]\\d(?:[ .-]?\\d){7,8}|(?:1800|1900)(?:[ .-]?\\d){4,6})(?![\\d,])")
        /** What a code is called where it stands. Then it may have letters only, as an airline's has. */
        private val NAMED = Regex("(?:booking|reservation|confirmation|order|tracking|ticket|pnr|reference|ref|mã đặt chỗ|mã đơn(?: hàng)?|mã vé|mã vận đơn|mã đặt phòng|số vé|mã)" +
            "(?: (?:code|number|no|id|reference|ref))?\\.?\\s*[:#|]?\\s*(?:(?:is|là)\\s+)?#?([A-Z0-9][A-Z0-9-]{4,19})(?![\\p{L}\\d])", RegexOption.IGNORE_CASE)
        /** Letters and digits together. */
        private val CODE = Regex("(?<![\\p{L}\\d./@_-])(?=[A-Z-]*\\d)(?=[\\d-]*[A-Z])[A-Z\\d]{2,}(?:-?[A-Z\\d]+)*(?![\\p{L}\\d./@_])")
        private const val CLOCK = "\\d{1,2}(?::\\d{2}(?: ?[ap]m)?|h\\d{0,2}| ?[ap]m| giờ(?: \\d{1,2})?)"
        private const val DATE = "\\d{1,2}[/-]\\d{1,2}(?:[/-]\\d{2,4})?|\\d{1,2} (?:tháng|th) ?\\d{1,2}|\\d{1,2} (?:jan|feb|mar|apr|may|jun|jul|aug|sep|oct|nov|dec)[a-z]*|(?:jan|feb|mar|apr|may|jun|jul|aug|sep|oct|nov|dec)[a-z]* \\d{1,2}"
        private const val DAY = "tomorrow|tonight|(?:mon|tues|wednes|thurs|fri|satur|sun)day|(?:ngày |sáng |chiều |tối )mai|thứ (?:hai|ba|tư|năm|sáu|bảy)|chủ nhật"
        private val WHEN = Regex("(?<![\\p{L}\\d])(?:$CLOCK[^|]{0,20}?(?:$DATE|$DAY)|(?:$DATE|$DAY)[^|]{0,20}?$CLOCK)(?![\\p{L}\\d])", RegexOption.IGNORE_CASE)
        /** When a message came, which is no appointment. It is a part of its own at either end of the line. */
        private val STAMP = Regex("^\\s*(?:(?:$DATE|$DAY|yesterday|today|hôm (?:qua|nay))[, ]*)?(?:$CLOCK)?\\s*$", RegexOption.IGNORE_CASE)

        fun of(line: String): List<Clue> {
            val parts = line.split(" | ")
            val said = if (parts.size > 1) parts.dropWhile { STAMP.matches(it) }.dropLastWhile { STAMP.matches(it) }.joinToString(" | ") else line
            if (STAMP.matches(said)) return emptyList()
            val links = LINK.findAll(said).map { Clue(Kind.LINK, it.value) }.toList()
            val rest = said.replace(LINK, " ")
            val emails = EMAIL.findAll(rest).map { Clue(Kind.EMAIL, it.value) }.toList()
            val phones = PHONE.findAll(rest).map { Clue(Kind.PHONE, it.value.trim()) }.toList()
            val left = phones.fold(rest.replace(EMAIL, " ")) { s, p -> s.replace(p.text, " ") }
            val codes = (NAMED.findAll(left).map { it.groupValues[1] }.filter { c -> c == c.uppercase() } + CODE.findAll(left).map { it.value })
                .filter { it.length in 5..20 && !(it.all(Char::isDigit) && it.length < 6) }.distinct().map { Clue(Kind.CODE, it) }.toList()
            return codes + phones + emails + links + WHEN.findAll(left).map { Clue(Kind.WHEN, it.value.trim()) }
        }
    }
}
