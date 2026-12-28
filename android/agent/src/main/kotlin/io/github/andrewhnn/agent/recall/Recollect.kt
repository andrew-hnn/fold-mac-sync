package io.github.andrewhnn.agent.recall

import io.github.andrewhnn.agent.task.Ask
import io.github.andrewhnn.agent.task.Evidence
import io.github.andrewhnn.agent.task.Past
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

/**
 * Answers questions about what was on the screen, such as "what was the address I saw yesterday". Code finds the pages and the lines around the
 * words of the question, and Gemma, on the phone, picks the ones that answer it. The answer says where it stood, so that the user can check it.
 */
object Recollect {
    /**
     * Whether [goal] asks for something the user had on the screen before. It needs a sign of that, "did I see", "the page I read" or a
     * screenshot, because "I read that coffee is bad" is a question for anyone.
     */
    fun asks(goal: String, today: LocalDate = LocalDate.now()): Boolean {
        val said = Past.plain(goal)
        if (ELSE.containsMatchIn(said)) return false
        // "The clinic I saw yesterday that said I should call" is still about the screen.
        if (ADVICE.containsMatchIn(said) && !(THAT.containsMatchIn(said) && Past.of(goal, today) != null)) return false
        if (SHOT.containsMatchIn(said) || DID.containsMatchIn(said) || THAT.containsMatchIn(said) || VUA.containsMatchIn(said)) return true
        val past = Past.of(goal, today)
        val before = BEFORE.containsMatchIn(said) || past != null && past.last < today
        return before && (SCREEN.containsMatchIn(said) || XEM.containsMatchIn(said)) || past != null && READ.containsMatchIn(said)
    }

    /** The answer to [goal] from the pages that [find] gives. [ask] is only needed when the question is about something, and not about a whole day. */
    fun answer(goal: String, now: LocalDateTime, zone: ZoneId, ask: Ask, find: (Search) -> List<Moment>, say: (String) -> Unit = {}): String {
        val today = now.toLocalDate()
        val past = Past.of(goal, today)
        fun at(m: Moment) = LocalDateTime.ofInstant(Instant.ofEpochMilli(m.time), zone)
        fun look(words: List<String>) = find(Search(words, past?.first?.ago(today), past?.let { (it.last.ago(today) - 1).coerceAtLeast(0) }?.takeIf { past.first != past.last } ?: past?.last?.ago(today) ?: 0))
            .filter { past == null || at(it).toLocalDate() in past.first..past.last }
        fun source(m: Moment) = "${m.label}, ${TIME.format(at(m))}"

        val words = words(past?.rest ?: goal)
        if (words.isEmpty()) {
            val pages = look(words).distinctBy { it.label to it.title }
            if (pages.isEmpty()) return NOTHING
            return "Answer: " + pages.take(MOST).joinToString("\n") { "${it.title} (${source(it)})" } + if (pages.size > MOST) "\nThere is more under Memory." else ""
        }
        // The words of the question needn't stand on the page, so a named day is looked through as well.
        val pages = look(words).ifEmpty { if (past == null) emptyList() else look(emptyList()) }
        val lines = pages.take(PAGES).flatMap { m -> around(m, words).map { m to it.take(LONGEST) } }.distinctBy { it.second }
        val data = lines.map { (m, line) -> "${source(m)} | $line" to "$line (${source(m)})" }
        val shown = data.take(Evidence.fitting(data.map { it.first }).size)
        say("${pages.size} pages, ${shown.size} lines read")
        var proof = emptyList<Int>()
        // The days are taken care of, and a small model takes "Friday" for the next one.
        val text = Evidence.answer(past?.rest ?: goal, shown, now, ask, say) { proof = it } ?: return NOTHING
        val from = "(${source(lines[proof[0]].first)})"
        return "Answer: $text" + if (proof.size > 1 || text.endsWith(from)) "" else "\n$from"
    }

    /** What the page has to say, in [plain] words. A kind of thing, such as "address", often isn't written on it, so it only counts when there is nothing else. */
    private fun words(asked: String): List<String> {
        val rest = Past.plain(asked).replace(SIGNS, " ").replace(NOISE, " ")
        // With a day in it, a search may consist of nothing else. Without one it keeps words such as "what".
        fun of(s: String) = Search.of("$s today").words
        return of(rest.replace(KINDS, " ")).ifEmpty { of(rest) }
    }

    /** The lines of [m] near those with most of the [words], in their order. Its first ones when only its name fits. */
    private fun around(m: Moment, words: List<String>): List<String> {
        val hits = m.lines.map { l -> plain(l).split(' ').let { on -> words.count { w -> on.any { it.startsWith(w) } } } }
        val best = hits.maxOrNull() ?: return emptyList()
        if (best == 0) return m.lines.take(FEW)
        val near = hits.indices.filter { hits[it] == best }.flatMap { i -> (i - NEAR..i + NEAR).sortedBy { kotlin.math.abs(it - i) } }.distinct().filter { it in m.lines.indices }.take(FEW)
        return near.sorted().map { m.lines[it] }
    }

    private fun LocalDate.ago(today: LocalDate) = ChronoUnit.DAYS.between(this, today).toInt()

    const val OFF = "Turn on Memory first, on Agent’s start page. Then I remember what you see, only on this phone."
    private const val NOTHING = "Answer: I found nothing about that in what I remember of your screen."
    private const val MOST = 8
    private const val PAGES = 8
    private const val FEW = 14
    private const val NEAR = 4
    private const val LONGEST = 200
    private val TIME = DateTimeFormatter.ofPattern("EEE d MMM, HH:mm", Locale.ENGLISH)

    private const val SEEN = "saw|seen|see|read|reading|looked (?:at|up)|looking at|look(?:ing)? (?:at|up)|opened|had open|have open|visited"
    private const val ME = "(?:mình|tôi|tui|em|anh)"
    private const val SHOTS = "screenshots?|(?:ảnh|hình) (?:chụp )?màn hình"
    private const val AGO = "lúc nãy|hồi nãy|ban nãy|khi nãy|lúc trước|hồi trước|vừa nãy|earlier|before|just now|a (?:moment|while|minute) ago"
    private val DID = Past.words("(?:did|have|had|was) i (?:\\p{L}+ )?(?:$SEEN|open|visit)")
    /** "The address I saw", "where I read". */
    private val THAT = Past.words("(?:(?:the|that|which|a|an) (?:[\\p{L}\\p{N}'-]+ ){1,5}|where |what )(?:that |which )?(?:i|i've|i'd) (?:just |was |have |had |last )*(?:$SEEN)")
    private val SHOT = Past.words(SHOTS)
    private val SCREEN = Past.words("on (?:my|the) screen|(?:trên )?màn hình")
    private val VUA = Past.words("(?<!cho )$ME (?:đã |vừa |mới )+(?:xem|thấy|đọc|mở)")
    /** Alone, these also mean "let me see" and "I feel". */
    private val XEM = Past.words("(?<!cho )$ME (?:có )?(?:xem|thấy|đọc|mở)")
    private val READ = Past.words("(?<!cho )$ME (?:có )?(?:xem|đọc) (?:gì|những gì|cái gì)")
    private val BEFORE = Past.words(AGO)
    /** Something is to be done, or it is about how things work. */
    private val ELSE = Past.words("how (?:do|to|can|does)|take (?:a|an|another)|send|share|delete|remove|edit|crop|record|remind|brightness|resolution|" +
        "làm sao|làm thế nào|cách(?! đây)|chụp (?:một|cho|giúp|đi)|gửi|chia sẻ|xoá|xóa|sửa|nhắc|quay|độ sáng")
    private val ADVICE = Past.words("why|should|tại sao|vì sao")
    private val SIGNS = Past.words("(?:$SHOTS)|(?:on|in|from) (?:my|the) screen|(?:trên )?màn hình|$AGO|(?:did|have|had|was) i|(?:i|i've|i'd) (?:just |was |have |had |last )*(?:$SEEN)|$SEEN|open|visit|$ME (?:đã |vừa |mới |có )*(?:xem|thấy|đọc|mở)|xem|thấy|đọc|mở")
    private val NOISE = Past.words("page|pages|website|site|app|thing|things|something|anything|again|remember|called|tell|give|about|with|had|have|been|there|just|last|said|say|please|recently|đã|vừa|mới|trang|cái|những|các|gì|nhỉ|vậy|thế|lúc|hồi|hôm|đó|kia|mà|với|về|nói|nhớ|lại")
    private val KINDS = Past.words("address|name|price|cost|number|code|link|time|place|text|article|địa chỉ|tên|giá|số|mã|link|giờ|chỗ|bài|bài viết")
}
