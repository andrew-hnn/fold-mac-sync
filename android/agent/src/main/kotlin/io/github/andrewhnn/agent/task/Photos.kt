package io.github.andrewhnn.agent.task

import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Finds the user's own photos with the search inside Google Photos, which knows their faces, places and dates. Google lets no other app
 * search the whole library, so Agent types the question there and leaves the results open. Code does all of it: no model sees a photo or
 * the page.
 */
class Photos(goal: String, private val today: LocalDate = LocalDate.now(), private val settleMs: Long = AppSearch.SETTLE_MS) {
    private val past = Past.of(goal, today)
    private val about = past?.rest ?: Past.plain(goal)
    private val me = ME.containsMatchIn(about)

    /** What else the photos show, in the user's words, such as "đà lạt" or "receipts". */
    private val what = about.replace(IN_PHOTOS, " ").replace(ME, " ").replace(MY, " ").replace(COMMON, " ").replace(Regex("[?!.,;:]+"), " ").replace(Regex("\\s+"), " ").trim()

    /** What goes into the search field. English dates are the ones Google Photos shows in its own examples. */
    val query = listOf(if (me) "me" else "", what, past?.let(::days).orEmpty()).filter { it.isNotEmpty() }.joinToString(" ")

    /** The same for the user. */
    private val said = listOf("photos", if (me) "of you" else "", if (what.isEmpty()) "" else "with “$what”", past?.let { "from " + days(it) }.orEmpty()).filter { it.isNotEmpty() }.joinToString(" ")

    private fun days(p: Past): String = when {
        p.whole == Past.Whole.YEAR -> p.first.year.toString()
        p.whole == Past.Whole.MONTH -> MONTH.format(p.first)
        p.first == p.last -> DAY.format(p.first)
        else -> "${DAY.format(p.first)} to ${DAY.format(p.last)}"
    }

    /** What the search ended with. [found] is false when Google Photos says that there is nothing. */
    class End(val text: String, val found: Boolean)

    /** Searches in the app that is open on [hands], and stays on the page with the results. */
    suspend fun search(hands: Hands, app: String, say: (String) -> Unit): End {
        val search = AppSearch(hands, app, "Google Photos", say, settleMs, quietMs = { if (past == null || days(it).any(::fits)) settleMs * 3 / 2 else settleMs * 5 / 2 })
        // Google Photos first shows something else for some seconds, so only a clear answer ends the waiting early. The latest photos can be
        // that something else, so a day that fits is only clear for older ones.
        val old = past != null && past.last < today.minusDays(RECENT)
        val page = search.run(query) { AppSearch.nothing(it) || old && days(it).any(::fits) } ?: return End(search.failed, false)
        val shown = days(page)
        return if (AppSearch.nothing(page)) End("Answer: Google Photos found no $said.", false)
            // It shows its nearest photos when there are none of that day.
            else if (past != null && shown.isNotEmpty() && shown.none(::fits)) End("Answer: Google Photos probably has no $said. The first photos it shows are from other days.", false)
            else End("Done. I searched Google Photos for $said. Open it to see them.", true)
    }

    private fun fits(day: LocalDate) = past != null && day in past.first..past.last

    /** The days of the photos on [page], which Google Photos names for screen readers: "Photo taken on Dec 10, 2026, 3:04 PM". */
    private fun days(page: Screen): List<LocalDate> = page.items.filter { !it.field && TAKEN.containsMatchIn(it.text) }
        .mapNotNull { i -> Past.of(i.text.replace("thg", "tháng"), today)?.takeIf { it.first == it.last }?.first }

    companion object {
        const val APP = "com.google.android.apps.photos"

        /**
         * Whether [goal] asks for the user's own photos. It needs a sign that they are theirs, a day, the user in them, "my", or the app's
         * name, because "photos of the Eiffel Tower" can also mean the web. Anything that makes, sends or changes a photo is another task.
         */
        fun asks(goal: String): Boolean = Past.plain(goal).let { said ->
            PHOTOS.containsMatchIn(said) && !ELSE.containsMatchIn(said) && !HOW.containsMatchIn(said) &&
                (listOf(ME, MY, IN_PHOTOS).any { it.containsMatchIn(said) } || Past.of(goal, LocalDate.now()) != null)
        }

        private fun words(any: String) = Past.words(any)
        private const val NOUN = "photos?|pictures?|pics?|images?|selfies?|screenshots?|videos?|ảnh|hình(?: ảnh)?|tấm ảnh|bức ảnh|video"
        private val PHOTOS = words(NOUN)
        private const val RECENT = 31L
        private val TAKEN = Regex("(?<![\\p{L}])(?:taken|recorded|captured|chụp|quay)(?![\\p{L}])", RegexOption.IGNORE_CASE)
        private val IN_PHOTOS = words("(?:(?:on|in|from|using|with|trên|trong|ở|bằng|từ) )?(?:my |the )?google (?:photos|ảnh)(?: app)?|(?:on|in|trên|trong) (?:the )?photos(?: app)?")
        private val ME = words("(?:of|with|has|have|showing) (?:just |only )?(?:me|myself)|(?:i am|i'm|am i) in|(?:me|i) in (?:them|it)|có (?:mặt )?(?:tôi|mình|tui)|(?:chụp|của) (?:chính )?(?:mình tôi|bản thân)|(?:ảnh|hình) (?:chụp )?(?:tôi|mình)")
        private val MY = words("my|mine|i (?:took|take|shot|have)|(?:tôi|mình|tui|em|anh) (?:đã )?chụp|của (?:tôi|mình|tui|(?:em|anh)(?! (?:gái|trai|họ|ấy|em|chị)))")
        private val ELSE = words("send|share|delete|remove|edit|crop|upload|post|print|take (?:a|an|some|another)|make|create|move|copy|back ?up|save|download|set|use|gửi|chia sẻ|xoá|xóa|sửa|chỉnh|cắt|tải|đăng|chụp (?:một|1|cho|giúp|giùm|đi)|in ra|tạo|lưu|sao lưu|đặt|dùng|gallery|bộ sưu tập|instagram|facebook|messenger|zalo|whatsapp|telegram|wallpaper|hình nền|youtube|tiktok|remind|nhắc")
        private val HOW = words("how (?:do|to|can|does)|why|làm sao|làm thế nào|cách(?! đây)|tại sao|vì sao")
        /** Words that say nothing about what the photos show. "screenshots", "selfies" and "videos" do. */
        private val COMMON = words("photos?|pictures?|pics?|images?|tấm ảnh|bức ảnh|hình ảnh|ảnh|hình|find|show|search|see|look(?:ing)?|get|give|open|pull|bring|up|for|with|please|can|could|you|do|did|i|me|my|mine|all|any|the|a|${Past.AN}|of|on|in|at|from|that|were|was|are|is|have|has|there|what|which|where|some|taken|took|take|shot|want|to|hey|" +
            "tìm|xem|cho|mở|kiếm|lấy|giúp|hãy|những|các|mấy|tất cả|mọi|của|tôi|mình|tui|đã|chụp|được|ngày|vào|hôm|trong|ở|có|nào|không|muốn|với|nhé|đi|lúc|tấm|bức|cái|mà|là|gì|hồi|xin")

        private val DAY = DateTimeFormatter.ofPattern("MMMM d, yyyy", Locale.ENGLISH)
        private val MONTH = DateTimeFormatter.ofPattern("MMMM yyyy", Locale.ENGLISH)
    }
}
