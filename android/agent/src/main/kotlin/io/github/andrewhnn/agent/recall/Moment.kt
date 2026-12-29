package io.github.andrewhnn.agent.recall

import io.github.andrewhnn.agent.task.Screen
import java.text.Normalizer

/** Something the user had on the screen, as text. [picture] is the address of a screenshot that they took themselves, or null. */
data class Moment(
    val id: Long, val time: Long, val app: String, val label: String, val title: String, val lines: List<String>, val picture: String? = null,
) {
    /** The same page a little later, scrolled or with news on it. */
    fun continues(before: Moment): Boolean = before.picture == null && app == before.app && time - before.time in 0..SAME_VISIT &&
        (title == before.title || lines.count { it in before.lines.toSet() } * 3 >= lines.size || completes(before))

    /** Of a page that was still loading, only the title bar may have been read a moment before. A short page that was finished has more than one line. */
    fun completes(before: Moment): Boolean {
        val bar = before.lines.filter { !WAIT.containsMatchIn(it) }
        return before.picture == null && app == before.app && bar.size == 1 && lines.size > 1 && time - before.time in 0..LOADING && still(bar[0]) in lines.map(::still)
    }

    /** Both readings of one page as one. The newest lines win when there is no room for all. */
    fun after(before: Moment): Moment {
        if (completes(before)) return copy(id = before.id)
        // A countdown is one line, not a new one every second.
        val clocks = lines.filter { CLOCK.containsMatchIn(it) }.map(::still).toSet()
        val all = (before.lines.filter { it in lines || !CLOCK.containsMatchIn(it) || still(it) !in clocks } + lines).distinct()
        // The beginning of a long page says what it is.
        val kept = if (all.size <= MOST_KEPT) all else all.take(FIRST) + all.drop(FIRST).takeLast(MOST_KEPT - FIRST)
        return copy(id = before.id, title = before.title, lines = kept)
    }

    private fun still(line: String) = line.replace(CLOCK, ":")

    companion object {
        private const val SAME_VISIT = 10 * 60_000L
        private const val LOADING = 60_000L
        private val WAIT = Regex("^(?:(?:loading|please wait|just a moment|đang tải|vui lòng đợi|vui lòng chờ).{0,30}|\\d{1,3} ?%)$", RegexOption.IGNORE_CASE)
        const val MOST_LINES = 200
        /** After scrolling. */
        const val MOST_KEPT = 600
        private const val FIRST = 40
        private val CLOCK = Regex("\\d{1,2}(?::\\d{2}){1,2}")
        private const val LONGEST = 400

        /** What is worth keeping of a page: what stands on it, without its menus and without what the user is typing. */
        fun of(screen: Screen, label: String, time: Long): Moment? {
            val rows = screen.rows().filter { !it.menu && "field: " !in it.text }
            val lines = Private.clean(rows.map { it.text.take(LONGEST) }).distinct().take(MOST_LINES)
            if (lines.sumOf { it.length } < 20) return null
            val title = rows.firstOrNull { it.heading && it.text in lines }?.text ?: lines.first()
            return Moment(0, time, screen.app, label, title.take(80), lines)
        }

        /** What was read in a screenshot that the user took. */
        fun of(picture: String, label: String, time: Long, read: List<String>): Moment {
            val lines = Private.clean(read.map { it.trim().take(LONGEST) }.filter { it.isNotEmpty() }).distinct().take(MOST_LINES)
            // The first lines are the clock and the battery.
            val title = lines.firstOrNull { line -> line.count(Char::isLetter) >= 6 && line.count(Char::isLetter) > line.count(Char::isDigit) }
            return Moment(0, time, "", label, title.orEmpty().take(80), lines, picture)
        }

    /** Samsung ends the name with the app: "Screenshot_20261225_101500_Chrome.jpg". */
    fun app(name: String): String = Regex("^Screenshot_\\d+_\\d+_(.+)\\.\\w+$").find(name)?.groupValues?.get(1)?.trim() ?: "Screenshot"
    }
}

/** Lower case without accents and signs, one space between words. So "Đặt chỗ: VN-123" is found by "dat cho vn 123". */
fun plain(s: String): String = Normalizer.normalize(s.lowercase(), Normalizer.Form.NFD).replace(MARKS, "").replace('đ', 'd').replace(OTHER, " ").trim()
private val MARKS = Regex("\\p{M}+")
private val OTHER = Regex("[^\\p{L}\\p{N}]+")
