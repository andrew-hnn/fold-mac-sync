package io.github.andrewhnn.agent.voice

/** Writes the numbers of a sentence as words, because the voice can't read digits. In Vietnamese when [vi] is true, else in English. */
class Numbers private constructor(private val vi: Boolean) {
    private fun say(line: String): String {
        var s = line
        fun each(pattern: Regex, how: (List<String>) -> String?) { s = pattern.replace(s) { m -> how(m.groupValues)?.let { " $it " } ?: m.value } }
        each(PHONE) { (all) -> all.filter { it.isDigit() }.takeIf { it.length in 8..12 }?.let { (if (all[0] != '+') "" else if (vi) "cộng " else "plus ") + digits(it) } }
        // "9:00-10:30", before its times become words.
        s = TIMES.replace(s, if (vi) "$1 đến " else "$1 to ")
        each(TIME) { (_, h, m, half) -> if (h.toInt() > 24 || m.isNotEmpty() && m.toInt() > 59) null else time(h.toInt(), m.ifEmpty { "0" }.toInt(), half) }
        each(DAY) { (_, y, m, d) -> date(d.toInt(), m.toInt(), y) }
        each(ROUND_THE_CLOCK) { if (vi) "hai mươi bốn trên bảy" else "twenty-four seven" }
        // "ngày 1/2" is a day, and "1/2 muỗng" a half.
        s = DATE.replace(s) { m ->
            val (d, n, y) = m.destructured
            val day = y.isNotEmpty() || BEFORE_A_DAY.containsMatchIn(s.substring(0, m.range.first)) || d.toInt() > n.toInt()
            " ${(if (day) date(d.toInt(), n.toInt(), y) else null) ?: part(d.toInt(), n.toInt())} "
        }
        if (!vi) each(ORDINAL) { (_, n) -> ordinal(n.toLong()) }
        each(VERSION) { (all) -> all.split('.').takeIf { parts -> !grouped(all) && parts.size > 2 }?.joinToString(if (vi) " chấm " else " point ") { whole(it) } }
        // "5-10" is a range, and a minus stands before its number without another one in front.
        s = RANGE.replace(s) { it.groupValues[1] + (if (vi) " đến " else " to ") + it.groupValues[2] }
        s = MINUS.replace(s, if (vi) "âm " else "minus ")
        each(AMOUNT) { (_, dollar, n, size, unit) -> amount(dollar, n, size, unit) }
        s = s.replace("%", if (vi) " phần trăm" else " percent").replace("&", if (vi) " và " else " and ")
        return s.replace(Regex("\\s+"), " ").replace(Regex("\\s+([,.!?;:)…])"), "$1").replace("( ", "(").trim()
    }

    private fun time(h: Int, m: Int, half: String): String {
        val late = half.lowercase().startsWith("p")
        if (vi) return "${whole(h)} giờ" + (if (m > 0) " ${whole(m)}" else "") + if (half.isEmpty()) "" else if (!late) " sáng" else if (h in 1..5) " chiều" else if (h == 12) " trưa" else " tối"
        val minutes = if (m == 0) if (half.isEmpty()) " o'clock" else "" else if (m < 10) " oh ${whole(m)}" else " ${whole(m)}"
        return (if (h > 12 && m == 0) "${whole(h)} hundred hours" else whole(h) + minutes) + if (half.isEmpty()) "" else if (late) " PM" else " AM"
    }

    private fun date(d: Int, m: Int, y: String): String? {
        if (d !in 1..31 || m !in 1..12) return null
        if (vi) return "${whole(d)} tháng ${if (m == 4) "tư" else whole(m)}" + if (y.isEmpty()) "" else " năm ${whole(y)}"
        return "the ${ordinal(d.toLong())} of ${MONTHS[m - 1]}" + if (y.isEmpty()) "" else " ${year(y.toInt())}"
    }

    /** A fraction, or a score such as 8/10. */
    private fun part(a: Int, b: Int): String {
        val score = a > b || b == 5 || b >= 10
        if (vi) return "${whole(a)} ${if (score) "trên" else "phần"} ${whole(b)}"
        if (score || b == 0) return "${whole(a)} out of ${whole(b)}"
        return "${whole(a)} ${when (b) { 1 -> "whole"; 2 -> "half"; 4 -> "quarter"; else -> ordinal(b.toLong()) }}${if (a > 1) "s" else ""}"
    }

    private fun amount(dollar: String, n: String, size: String, unit: String): String {
        val dong = unit in DONG
        val number = number(n, dong)
        val big = when (size.lowercase()) {
            "k" -> if (vi) " nghìn" else " thousand"
            "tr" -> if (vi) " triệu" else " million"
            "m" -> if (dollar.isEmpty()) return "$number ${if (vi) "mét" else "metres"}" else if (vi) " triệu" else " million"
            "b" -> if (dollar.isEmpty()) return "$number B" else if (vi) " tỷ" else " billion"
            else -> ""
        }
        val one = n == "1" && big.isEmpty()
        val what = when {
            dollar.isNotEmpty() || unit == "$" -> if (vi) " đô la" else if (one) " dollar" else " dollars"
            dong -> if (vi) " đồng" else " dong"
            unit.isEmpty() -> ""
            else -> UNITS.getValue(unit.replace(" ", "")).let { (a, b) -> " " + if (vi) a else b }
        }
        return number + big + what
    }

    /** [n] can have points and commas, which mean the opposite of each other in the two languages. */
    private fun number(n: String, dong: Boolean): String {
        val point = if (vi || dong) ',' else '.'
        val group = if (point == ',') '.' else ','
        // Several of them, or both kinds, tell which is which.
        val last = n.lastOrNull { !it.isDigit() }
        val mark = when {
            last == null -> null
            n.count { it == last } > 1 -> null
            n.any { it != last && !it.isDigit() } -> last
            last == point && !(dong && n.substringAfter(last).length == 3) -> last
            last == group && n.substringAfter(last).length == 3 && n[0] != '0' -> null
            else -> last
        }
        val (a, b) = if (mark == null) n to "" else n.substringBeforeLast(mark) to n.substringAfterLast(mark)
        val front = a.filter { it.isDigit() }
        val plainYear = !vi && mark == null && last == null && front.length == 4 && front.toInt() in 1100..2099
        return (if (plainYear) year(front.toInt()) else whole(front)) + if (b.isEmpty()) "" else if (vi) " phẩy ${if (b[0] == '0' || b.length > 2) digits(b) else whole(b)}" else " point ${digits(b)}"
    }

    private fun year(y: Int) = when {
        y % 1000 < 10 || y !in 1100..2099 -> whole(y)
        y % 100 == 0 -> "${whole(y / 100)} hundred"
        else -> "${whole(y / 100)} ${if (y % 100 < 10) "oh " else ""}${whole(y % 100)}"
    }

    private fun digits(s: String) = s.map { (if (vi) VI else EN)[it.digitToInt()] }.joinToString(" ")
    private fun whole(n: Int) = whole(n.toLong())
    /** A number with a zero in front is a code, and so is one that is too long. */
    private fun whole(s: String) = if (s.length > 1 && s[0] == '0' || s.length > 15) digits(s) else whole(s.toLong())

    private fun whole(n: Long): String {
        if (n == 0L) return if (vi) "không" else "zero"
        val groups = generateSequence(n) { it / 1_000 }.takeWhile { it > 0 }.map { (it % 1_000).toInt() }.toList()
        return groups.indices.reversed().filter { groups[it] > 0 }.joinToString(" ") { i ->
            val first = i == groups.lastIndex
            if (vi) vietnamese(groups[i], first) + VI_BIG[i] else english(groups[i]) + EN_BIG[i]
        }
    }

    private fun vietnamese(n: Int, first: Boolean): String = buildList {
        val (h, t, u) = Triple(n / 100, n / 10 % 10, n % 10)
        if (h > 0 || !first) add("${VI[h]} trăm")
        if (t == 0 && u > 0 && (h > 0 || !first)) add("lẻ")
        if (t == 1) add("mười") else if (t > 1) add("${VI[t]} mươi")
        if (u > 0) add(if (u == 1 && t > 1) "mốt" else if (u == 5 && t > 0) "lăm" else VI[u])
    }.joinToString(" ")

    private fun english(n: Int): String {
        val rest = (n % 100).let { if (it < 20) EN[it] else EN_TENS[it / 10] + if (it % 10 > 0) "-${EN[it % 10]}" else "" }
        return if (n < 100) rest else "${EN[n / 100]} hundred" + if (n % 100 > 0) " $rest" else ""
    }

    private fun ordinal(n: Long): String {
        val words = whole(n)
        val at = words.lastIndexOfAny(charArrayOf(' ', '-')) + 1
        val last = words.substring(at)
        return words.substring(0, at) + (ORDINALS[last] ?: if (last.endsWith("y")) last.dropLast(1) + "ieth" else last + "th")
    }

    companion object {
        /** [line] with its numbers in the language of the words around them, or else of the sentence, or else of the whole answer, which is Vietnamese when [vi]. */
        fun read(line: String, vi: Boolean): String {
            val all = Language.vietnamese(line) ?: vi
            return line.split(CLAUSE).joinToString(" ") { words(it, Language.vietnamese(it) ?: all) }
        }

        fun words(line: String, vi: Boolean) = if (line.none { it.isDigit() || it == '%' || it == '&' }) line else Numbers(vi).say(line)

        private fun grouped(s: String) = Regex("\\d{1,3}(?:\\.\\d{3})+").matches(s)

        private val VI = "không một hai ba bốn năm sáu bảy tám chín".split(' ')
        private val VI_BIG = listOf("", " nghìn", " triệu", " tỷ", " nghìn tỷ")
        private val EN = "zero one two three four five six seven eight nine ten eleven twelve thirteen fourteen fifteen sixteen seventeen eighteen nineteen".split(' ')
        private val EN_TENS = "- - twenty thirty forty fifty sixty seventy eighty ninety".split(' ')
        private val EN_BIG = listOf("", " thousand", " million", " billion", " trillion")
        private val ORDINALS = mapOf("one" to "first", "two" to "second", "three" to "third", "five" to "fifth", "eight" to "eighth", "nine" to "ninth", "twelve" to "twelfth")
        private val MONTHS = "January February March April May June July August September October November December".split(' ')
        private val DONG = setOf("đ", "₫", "đồng", "VND", "VNĐ")
        private val UNITS = mapOf(
            "%" to ("phần trăm" to "percent"), "°C" to ("độ C" to "degrees Celsius"), "°F" to ("độ F" to "degrees Fahrenheit"), "°" to ("độ" to "degrees"),
            "km/h" to ("ki lô mét trên giờ" to "kilometres per hour"), "km" to ("ki lô mét" to "kilometres"), "kg" to ("ki lô gam" to "kilograms"), "cm" to ("xen ti mét" to "centimetres"), "mm" to ("mi li mét" to "millimetres"),
            "ml" to ("mi li lít" to "millilitres"), "mAh" to ("mi li ampe giờ" to "milliamp hours"),
        )

        private const val ALONE = "(?<![\\p{L}\\d.,/:-])"
        private const val END = "(?![\\p{L}\\d])"
        private val CLAUSE = Regex("(?<=[,;:]) ")
        private val TIMES = Regex("(\\d(?:h(?:\\d{2})?)?(?:\\s?[AaPp]\\.?[Mm]\\.?)?)\\s?[-–]\\s?(?=\\d{1,2}(?::\\d{2}|h(?:\\d{2})?$END|\\s?[AaPp]\\.?[Mm]))")
        private val BEFORE_A_DAY = Regex("(?:ngày|sáng|trưa|chiều|tối|nhật|thứ \\p{L}+|mùng|đường|lễ|on|by|due|until|from|day)\\s+$", RegexOption.IGNORE_CASE)
        private val PHONE = Regex("(?<![\\d.,/:-])\\(0\\d{1,3}\\)(?:[ .-]?\\d){7,8}(?!\\d)|(?<![\\d.,/:-])1[89]00(?:[ .-]?\\d){4,6}(?![\\d.,])|(?<![\\d.,/:-])(?:\\+\\d|0\\d)\\d(?:[ .-]?\\d){6,9}(?!\\d)")
        private val TIME = Regex("$ALONE(\\d{1,2})(?::|h(?=\\d\\d|$END))(\\d{2})?(?::\\d{2})?$END(?:\\s?([AaPp]\\.?[Mm]\\b\\.?))?")
        private val DAY = Regex("$ALONE(\\d{4})-(\\d{2})-(\\d{2})$END")
        private val DATE = Regex("$ALONE(\\d{1,3})/(\\d{1,3})(?:/(\\d{4}))?(?![\\d/])")
        private val ROUND_THE_CLOCK = Regex("${ALONE}24/7$END")
        private val ORDINAL = Regex("$ALONE(\\d{1,6})(?:st|nd|rd|th)$END")
        private val VERSION = Regex("(?<![\\d.,])\\d+(?:\\.\\d+){2,}(?!\\d)")
        private val RANGE = Regex("(?<![\\d-])([\\d.,]*\\d(?:\\s?(?:%|k))?)\\s?[-–]\\s?(\\d[\\d.,]*)(?![\\d-])")
        private val MINUS = Regex("(?<=^|[\\s(])[-−](?=\\d)")
        private val AMOUNT = Regex("(\\$?)(\\d+(?:[.,]\\d+)*)(?:(k|tr|[MmBb])$END)?(?:\\s?(%|° ?C$END|° ?F$END|°|đồng$END|đ$END|₫|VNĐ$END|VND$END|km/h$END|km$END|kg$END|cm$END|mm$END|ml$END|mAh$END|\\$))?")
    }
}
