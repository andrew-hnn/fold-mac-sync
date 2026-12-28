package io.github.andrewhnn.agent.recall

import java.text.Normalizer
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** A line from an earlier page that belongs to what is on the screen now. [key] is what both have in common. */
data class Cue(val from: Moment, val line: String, val clue: Clue, val key: String)

/** Where earlier pages are looked up. The words are [plain] ones that stand next to each other. */
interface Earlier {
    /** The newest pages with [words], at most [most]. */
    fun with(words: String, most: Int): List<Moment>
    /** How many pages have [words]. */
    fun count(words: String): Int
}

/**
 * Finds what fits the page in front. It only speaks up when that page and an earlier one from another app share something that hardly
 * any other page has: a code, a number, an address or a full name. A wrong hint costs more than a missing one.
 */
object Cues {
    /** Two to five words in a row that start with a capital, as names of people, places and companies do. */
    private val NAME = Regex("(?<![\\p{L}\\d])\\p{Lu}[\\p{L}'’]+(?:[ ]\\p{Lu}[\\p{L}'’]+){1,4}(?![\\p{L}])")
    private const val MOST_KEYS = 24
    private const val MOST_PAGES = 8
    /** A name on more pages than this is part of an app, such as "New Message". */
    private const val COMMON = 12
    private const val NEAR = 4

    private fun solid(kind: Clue.Kind) = kind != Clue.Kind.WHEN

    /** The [key]s of a page, the surest first. */
    fun keys(lines: List<String>): List<String> {
        val clues = Clue.all(lines).filter { solid(it.kind) }.map { it.text }
        val names = lines.flatMap { line -> NAME.findAll(line).map { it.value } }
        return (clues + names).distinctBy(::plain).filter { plain(it).length >= 5 }.take(MOST_KEYS)
    }

    /** The best line for the page [now], or null. [allowed] says whether a page may be used, for example because it was shown already. */
    fun find(now: Moment, earlier: Earlier, allowed: (Moment, Clue) -> Boolean = { _, _ -> true }): Cue? {
        val shown = " " + plain(now.lines.joinToString(" ")) + " "
        var best: Cue? = null
        var most = 0.0
        fun day(time: Long) = Instant.ofEpochMilli(time).atZone(ZoneId.systemDefault()).toLocalDate()
        val today = day(now.time)
        for (key in keys(now.lines)) {
            val words = plain(key)
            val name = NAME.matches(key)
            if (earlier.count(words) > COMMON) continue
            for (page in earlier.with(words, MOST_PAGES)) {
                // A page of the same app is one tap away.
                if (page.id == now.id || page.picture == null && page.app == now.app || page.picture != null && page.label == now.label) continue
                val at = page.lines.indices.filter { " $words " in " ${plain(page.lines[it])} " }
                for (i in page.lines.indices) {
                    val away = at.minOfOrNull { kotlin.math.abs(it - i) } ?: continue
                    if (away > NEAR) continue
                    for (clue in Clue.at(page.lines, i)) {
                        // A number beside "Hồ Chí Minh" says little when it stands lines away.
                        if (name && away > 1 && weight(clue.kind) <= 2) continue
                        // An appointment that is over.
                        if (clue.kind == Clue.Kind.WHEN && Clue.day(clue.text, day(page.time))?.isBefore(today) == true) continue
                        // What the page shows already helps nobody.
                        if (" ${plain(clue.text)} " in shown || !allowed(page, clue)) continue
                        val days = (now.time - page.time).coerceAtLeast(0) / 86_400_000.0
                        val score = weight(clue.kind) + 1 / (1 + days) - away * .2
                        if (score > most) { most = score; best = Cue(page, page.lines[i], clue, key) }
                    }
                }
            }
        }
        return best
    }

    private fun weight(kind: Clue.Kind) = when (kind) { Clue.Kind.CODE -> 3.0; Clue.Kind.WHEN -> 2.5; Clue.Kind.PHONE -> 2.0; Clue.Kind.EMAIL, Clue.Kind.LINK -> 1.0 }
}

/** A search in the user's words: "mã đặt chỗ hôm qua". [words] must be on the page, [since] and [until] are days counted back from today, both included. */
data class Search(val words: List<String>, val since: Int? = null, val until: Int = 0) {
    companion object {
        /** [monday] is how many days ago this week began. */
        private fun days(monday: Int) = listOf("hom qua" to (1 to 1), "yesterday" to (1 to 1), "hom nay" to (0 to 0), "today" to (0 to 0),
            "tuan nay" to (monday to 0), "this week" to (monday to 0), "tuan truoc" to (monday + 7 to monday + 1), "last week" to (monday + 7 to monday + 1))
        /** Words of a question that are not on the page it asks for. */
        private val FILLER = ("a an the of in on at to for from is are was were what whats when where which who how much many my me i did do does it that this show find look search " +
            "tôi mình của là cho ở trên trong từ nào gì đâu bao nhiêu khi mấy tìm xem đã có cái").split(' ').toSet()
        private val BETWEEN = Regex("[^\\p{L}\\p{N}\\p{M}]+")

        fun of(asked: String, today: LocalDate = LocalDate.now()): Search {
            // The accents tell "cho", which is no use here, from "chỗ".
            val said = Normalizer.normalize(asked.lowercase(), Normalizer.Form.NFC).split(BETWEEN).filter { it.isNotEmpty() }
            val day = " ${plain(asked)} ".let { s -> days(today.dayOfWeek.value - 1).firstOrNull { (name, _) -> " $name " in s } }
            val dayWords = day?.first?.split(' ').orEmpty()
            val all = said.map { it to plain(it) }.filter { it.second.isNotEmpty() }
            // The words of the day stand together.
            val at = if (day == null) -1 else all.map { it.second }.windowed(dayWords.size).indexOf(dayWords)
            val rest = all.filterIndexed { i, _ -> at < 0 || i !in at until at + dayWords.size }
            return Search(rest.filter { it.first !in FILLER }.ifEmpty { if (day == null) rest else emptyList() }.map { it.second }.distinct(), day?.second?.first, day?.second?.second ?: 0)
        }
    }

    /** The line to show for this search: the one with most of its words. */
    fun line(m: Moment): String = m.lines.maxByOrNull { l -> plain(l).split(' ').let { on -> words.count { w -> on.any { it.startsWith(w) } } } }.orEmpty()
}
