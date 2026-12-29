package io.github.andrewhnn.agent.task

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.time.LocalDate
import java.time.chrono.IsoChronology
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeFormatterBuilder
import java.time.format.FormatStyle
import java.util.Locale

/**
 * Finds the user's mails in the lists of the Gmail app, whatever account is in it. Code works out the days, reads the lists and writes
 * the answer. Gemma, on the phone, only says which mails a request means. No mail is opened, because that would mark it as read.
 */
class Mails(private val goal: String, private val today: LocalDate = LocalDate.now(), private val settleMs: Long = AppSearch.SETTLE_MS) {
    private val past = Past.of(goal, today)
    /** Who or what the mails are about, in the user's words, such as "school". */
    val about = (past?.rest ?: Past.plain(goal)).replace(COMMON, " ").replace(Regex("[?!.,;:]+"), " ").replace(Regex("\\s+"), " ").trim()

    /** One line of a list. */
    data class Mail(val text: String, val day: LocalDate,
        /** The day or time as the list writes it. */ val at: String = "",
        /** How many mails above it on the page look the same. */ val same: Int = 0)

    /** Whether [more] came to the end of the list or of what was asked. */
    private var ended = false
    /** A swipe went past mails that weren't seen. */
    private var gap = false

    /** Answers from the app that is open on [hands], and leaves the list there. [ask] is only used when the request says more than a day. */
    suspend fun find(hands: Hands, app: String, say: (String) -> Unit, ask: () -> Ask): String {
        val search = AppSearch(hands, app, "Gmail", say, settleMs)
        if (past == null) {
            if (about.isEmpty()) return "I need you: Which mails do you mean? Name a day, a sender or a word in them."
            val page = search.run(about) ?: return search.failed
            val found = mails(page, today)
            // A mail can say "no results" too, so that only counts on a page without any.
            if (found.isEmpty()) return if (AppSearch.nothing(page) && page.items.none { ROW.containsMatchIn(it.text) }) answer(found, about, "") else UNREAD
            val all = more(found, search, hands, HITS) { false }
            return search.failed.ifEmpty { answer(all, about, "") + if (ended) "" else "\nThere can be more." }
        }
        val days = "from ${DAY.format(past.first)}" + if (past.first == past.last) "" else " to ${DAY.format(past.last)}"
        val first = past.first
        // The last days are near the top of the inbox, which is open already. On the user's own screen it can be another list.
        val near = if (first >= today.minusDays(NEAR) && hands.hidden) mails(search.look() ?: return search.failed, today) else emptyList()
        // Gmail documents these words for its own accounts only. The days in the list show whether they worked.
        val page = if (near.isNotEmpty()) null else search.run("after:${QUERY.format(past.first)} before:${QUERY.format(past.last.plusDays(1))}") ?: return search.failed
        var short = false
        // A list that ignores the days can begin with some that fit.
        val found = page?.let { mails(it, today) }?.takeIf { all -> all.isNotEmpty() && all.all(::fits) }
            ?.let { more(it, search, hands) { list -> !list.all(::fits) } }?.takeIf { it.all(::fits) }
            ?: run {
                say("Going through the inbox")
                val start = near.ifEmpty {
                    // Out of the results, and out of the search.
                    hands.back()
                    mails(search.look() ?: return search.failed, today).ifEmpty { hands.back(); mails(search.look() ?: return search.failed, today) }
                }
                if (start.isEmpty()) return UNREAD
                val all = more(top(start, search, hands), search, hands) { list -> list.isNotEmpty() && list.takeLast(2).all { it.day < first } }
                // A day that the list stopped in can have more.
                short = all.none { it.day < first }
                all.filter(::fits)
            }
        if (search.failed.isNotEmpty()) return search.failed
        val fit = if (about.isEmpty() || found.isEmpty()) found else choose(found, ask())
            // Gemma gave no answer. That isn't the same as none.
            ?: return answer(found, "", days) + "\nI couldn't tell which of them are about “$about”, so these are all."
        return answer(fit, about, days) + (if (short) "\nI didn't get further back than ${DAY.format(past.first)}, so there can be more." else "") + if (gap) "\nThe list jumped, so some can be missing." else ""
    }

    private fun fits(m: Mail) = past != null && m.day in past.first..past.last

    /** The page at the top of the list, after [start]. It is pulled down too when the request is about today, so that new mails come in. */
    private suspend fun top(start: List<Mail>, search: AppSearch, hands: Hands): List<Mail> {
        var page = start
        if (past == null || past.last < today && page.first().day > past.last) return page
        repeat(PAGES) {
            val now = page(search, hands, 0.3, 0.8)?.ifEmpty { null } ?: return page
            val same = now == page
            page = now
            if (same || past.last < today && page.first().day > past.last) return page
        }
        return page
    }

    /** Scrolls on from the mails in [first] until [enough] of a page, its end, or [pages]. */
    private suspend fun more(first: List<Mail>, search: AppSearch, hands: Hands, pages: Int = PAGES, enough: (List<Mail>) -> Boolean): List<Mail> {
        val all = LinkedHashSet(first)
        var last = first
        var still = 0
        ended = false
        repeat(pages) {
            if (enough(last)) { ended = true; return all.toList() }
            currentCoroutineContext().ensureActive()
            last = page(search, hands, 0.8, 0.25) ?: return all.toList()
            // It rolled on past some mails, so back until the list joins.
            if (last.isNotEmpty() && last.none { it in all }) {
                val between = LinkedHashSet<Mail>()
                var joined = false
                for (i in 1..BACK) {
                    val back = page(search, hands, 0.35, 0.7) ?: return all.toList()
                    between.addAll(back)
                    if (back.any { it in all }) { joined = true; break }
                }
                if (!joined) gap = true
                all.addAll(between)
            }
            // At the bottom, Gmail can still be loading older ones.
            if (all.addAll(last)) still = 0 else if (++still == ENDS) { ended = true; return all.toList() }
        }
        return all.toList()
    }

    /** The mails after a slow swipe, which doesn't roll far. */
    private suspend fun page(search: AppSearch, hands: Hands, from: Double, to: Double): List<Mail>? {
        val s = search.look() ?: return null
        hands.swipe(s.width / 2, (s.height * from).toInt(), s.width / 2, (s.height * to).toInt(), SWIPE_MS)
        hands.settle(s.outline(), settleMs)
        return mails(search.look() ?: return null, today)
    }

    private suspend fun Hands.back() { val before = read().outline(); key(KEY_BACK); settle(before, settleMs) }

    /** Which of [mails] the request means, or null when Gemma didn't say. A long list is asked about in parts. */
    private fun choose(mails: List<Mail>, ask: Ask): List<Mail>? {
        val parts = mutableListOf(mutableListOf<Mail>())
        for (m in mails) {
            if (parts.last().sumOf { it.line().length + 6 } + m.line().length > ROOM) parts += mutableListOf<Mail>()
            parts.last() += m
        }
        return parts.filter { it.isNotEmpty() }.flatMap { part ->
            val answer = Plan.json(ask("""Find the mails in a user's inbox that a request means. Each line is one mail and starts with its number: its day, its sender, its subject and how it begins.
- A mail fits when its sender, its subject or its text is about who or what the request names. The name can be in another language, or be a word for the kind of sender, such as "school" for a university.
- The day is right already.
- `ids`: the numbers of the mails that fit. Empty when none of them does.
Shape: {"ids": [<numbers>]}""", "Mails:\n${part.mapIndexed { i, m -> "[${i + 1}] ${m.line()}" }.joinToString("\n")}\n\nRequest: $goal\nIt names: $about", Shape.all("ids" to Shape.list(part.indices.map { it + 1 }))))
            if (answer?.has("ids") != true) return null
            val ids = Regex("\\d+").findAll(answer.optString("ids")).mapNotNull { it.value.toIntOrNull() }.toSet()
            part.filterIndexed { i, _ -> i + 1 in ids }
        }
    }

    private fun answer(mails: List<Mail>, about: String, days: String): String {
        val what = listOf(if (about.isEmpty()) "" else "about “$about”", days).filter { it.isNotEmpty() }.joinToString(" ")
        if (mails.isEmpty()) return "Answer: I found no mails $what in Gmail."
        val rest = mails.size - MOST
        return "Answer: " + mails.take(MOST).joinToString("\n") { it.line() } + if (rest > 0) "\nand $rest more" else ""
    }

    private fun Mail.line() = "${Event.DAY.format(day)}: ${text.take(LINE)}"

    companion object {
        const val APP = "com.google.android.gm"

        /** Whether [goal] asks for mails that the user has. Writing one, or changing any, is another task. */
        fun asks(goal: String): Boolean = Past.plain(goal).let { said ->
            !ELSE.containsMatchIn(said) && !HOW.containsMatchIn(said) && Past.of(goal, LocalDate.now()).let { past ->
                (MAIL.containsMatchIn(said) && (past != null || WHOSE.containsMatchIn(said))) || past != null && SENT.containsMatchIn(said)
            }
        }

        /** The mails in the list on [s]. A line without a day is something else, such as an advert or a heading. */
        fun mails(s: Screen, today: LocalDate): List<Mail> = s.rows().mapNotNull { row ->
            val parts = row.text.replace(SPACES, " ").split(" | ", ", ").map { it.trim() }.filter { it.any { c -> c.isLetterOrDigit() || c.isSurrogate() || c.category == CharCategory.OTHER_SYMBOL } }
                // "Dec 25, 2025" is one date.
                .fold(listOf<String>()) { all, p -> if (YEAR.matches(p) && all.isNotEmpty() && dated(all.last(), today) != null && !all.last().contains(':')) all.dropLast(1) + "${all.last()}, $p" else all + p }
            if (parts.any { ADVERT.matches(it) }) return@mapNotNull null
            // The text of a mail can name a day too. Its own is the last one.
            val at = parts.indexOfLast { dated(it, today) != null }
            if (at < 0 || parts.size < 3) return@mapNotNull null
            val (before, day) = dated(parts[at], today)!!
            // Marks stand before the sender and behind the date. In between, the same words are the mail's own.
            val own = parts.take(at).dropWhile { STATE.matches(it) }
            val text = listOf(own.firstOrNull().orEmpty().replace(PICTURE, "")) + own.drop(1) + before + parts.drop(at + 1).filterNot { STATE.matches(it) }
            Mail(text.filter { it.isNotEmpty() }.distinct().joinToString(", "), day, parts[at].removePrefix(before).trim())
        }.let { all -> all.mapIndexed { i, m -> m.copy(same = all.take(i).count { it == m }) } }

        /** What [part] says before its day, and that day. Gmail ends a mail with "at 15:44" or "on 25 Dec", and other lists only have the time or the day. */
        private fun dated(part: String, today: LocalDate): Pair<String, LocalDate>? = day(part, today)?.let { "" to it }
            ?: AT.findAll(part).firstNotNullOfOrNull { at -> day(part.substring(at.range.last + 1).trim(), today)?.let { part.substring(0, at.range.first).trim() to it } }

        /** The day that a list writes as "14:05", "2:05 PM", "Dec 22", "22 thg 12" or "22/12/2025". */
        fun day(s: String, today: LocalDate, monthFirst: Boolean = MONTH_FIRST): LocalDate? {
            if (TIME.matches(s)) return today
            if (!DATE.matches(s)) return null
            // An American phone writes the month first.
            val said = Regex("(\\d{1,2})/(\\d{1,2})/(\\d{2,4})").matchEntire(s)?.destructured?.let { (a, b, y) -> if (b.toInt() > 12 || monthFirst && a.toInt() <= 12) "$b/$a/$y" else s } ?: s
            return Past.of(said.replace("thg", "tháng"), today)?.takeIf { it.first == it.last }?.first
        }

        private fun words(any: String) = Past.words(any)
        private const val MAILS = "e-?mails?|mails?|inbox|gmail|hộp thư|thư|hòm thư"
        private val MAIL = words(MAILS)
        private val WHOSE = words("my|mine|from|about|did i get|have i got|do i have|of|tôi|mình|em|của|từ|về|có|find|search|show|tìm|xem")
        private val SENT = words("(?:did|has|have|what) (?:[\\p{L}\\p{N}'.-]+ ){1,5}(?:e-?mail(?:ed)?|sen[dt]|write|written|wrote) (?:to )?me")
        private val ELSE = Regex("^(?:please |can you |could you |hãy |giúp (?:tôi|mình) )*(?:send|e-?mail(?! (?:from|about|on|của|từ|về|nào|gì|hôm|ngày|trong|tuần|tháng)(?![\\p{L}]))|reply|write|compose|draft|forward|answer|gửi|soạn|viết|trả lời|chuyển tiếp)(?![\\p{L}])|" +
            "(?<![\\p{L}])(?:delete|remove|archive|unsubscribe|mark|move|snooze|star|sign up|e-?mail address|remind|nhắc|xoá|xóa|lưu trữ|huỷ đăng ký|hủy đăng ký|đánh dấu|thư viện|thư mục|outlook|gửi (?:e-?mail|mail|thư)? ?(?:cho|tới|đến))(?![\\p{L}])")
        private val HOW = words("how (?:do|to|can|does)|why|làm sao|làm thế nào|cách(?! đây)|tại sao|vì sao")
        private val COMMON = words("$MAILS|find|show|search|see|look|check|read|get|got|give|tell|open|for|please|can|could|you|do|did|does|i|me|my|mine|all|any|the|a|${Past.AN}|of|on|in|at|from|by|about|that|which|were|was|are|is|have|has|there|what|who|some|received?|sen[dt]|write|written|wrote|e-?mailed|to|hey|app|" +
            "tìm|xem|cho|mở|đọc|kiếm|hãy|giúp|những|các|cái|tất cả|của|tôi|mình|đã|được|nhận|gửi|từ|về|ngày|vào|hôm|trong|có|nào|không|gì|là|đến|tới|bởi|ai")
        /** How a list marks a mail for a screen reader. */
        private val STATE = Regex("(?:un)?read|(?:not )?starred|important|chưa đọc|đã đọc|(?:chưa |đã )?gắn dấu sao|quan trọng", RegexOption.IGNORE_CASE)
        /** The picture of the sender, which can stand before the name. */
        private val PICTURE = Regex("^(?:(?:contact|profile|sender)(?:['’]s)? (?:image|photo|picture|icon)|ảnh (?:hồ sơ|liên hệ|đại diện))(?: (?:for|of|của)(?![\\p{L}]))?[ :]*", RegexOption.IGNORE_CASE)
        /** Android puts narrow spaces into times such as "3:44 PM". */
        private val SPACES = Regex("[\\u00A0\\u2009\\u202F]")
        private val YEAR = Regex("(?:19|20)\\d\\d")
        private val ADVERT = Regex("ad|ads|advert|advertisement|sponsored|promoted|quảng cáo|được tài trợ", RegexOption.IGNORE_CASE)
        /** A line with several parts, as a mail has. */
        private val ROW = Regex(", .*, ")
        private val MONTH_FIRST by lazy { DateTimeFormatterBuilder.getLocalizedDateTimePattern(FormatStyle.SHORT, null, IsoChronology.INSTANCE, Locale.getDefault()).startsWith("M") }
        private val AT = Regex("(?<![\\p{L}\\p{N}])(?:at|on|lúc|vào|ngày)\\s+", RegexOption.IGNORE_CASE)
        private val TIME = Regex("\\d{1,2}:\\d{2}(?:[  ]?(?:am|pm|sa|ch))?", RegexOption.IGNORE_CASE)
        private val DATE = Regex("\\d{1,2}/\\d{1,2}(?:/\\d{2,4})?|\\p{L}{3,9}\\.? \\d{1,2}(?:,? \\d{4})?|\\d{1,2} (?:\\p{L}{3,9}\\.?|(?:thg|tháng) \\d{1,2})(?:,? \\d{4})?|yesterday|hôm qua", RegexOption.IGNORE_CASE)

        private val DAY = DateTimeFormatter.ofPattern("d MMMM yyyy", Locale.ENGLISH)
        private val QUERY = DateTimeFormatter.ofPattern("yyyy/M/d")
        private const val UNREAD = "I need you: I can't read the list of mails in Gmail. Open it to look yourself."
        private const val PAGES = 40
        private const val HITS = 3
        private const val BACK = 5
        private const val ENDS = 2
        private const val NEAR = 2L
        private const val SWIPE_MS = 700
        private const val MOST = 8
        private const val LINE = 180
        private const val ROOM = 4_000
        private const val KEY_BACK = 4
    }
}
