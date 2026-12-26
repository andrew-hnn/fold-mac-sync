package io.github.andrewhnn.agent.recall

import io.github.andrewhnn.agent.task.Screen
import java.text.Normalizer

/** Something the user had on the screen, as text. [picture] is the address of a screenshot that they took themselves, or null. */
data class Moment(
    val id: Long, val time: Long, val app: String, val label: String, val title: String, val lines: List<String>, val picture: String? = null,
) {
    /** The same page a little later, scrolled or with news on it. */
    fun continues(before: Moment): Boolean = before.picture == null && app == before.app && time - before.time in 0..SAME_VISIT &&
        (title == before.title || lines.count { it in before.lines.toSet() } * 3 >= lines.size)

    /** Both readings of one page as one. The newest lines win when there is no room for all. */
    fun after(before: Moment) = copy(id = before.id, title = before.title, lines = (before.lines + lines).distinct().takeLast(MOST_LINES))

    companion object {
        private const val SAME_VISIT = 10 * 60_000L
        const val MOST_LINES = 200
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
