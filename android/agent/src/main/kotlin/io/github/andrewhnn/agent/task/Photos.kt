package io.github.andrewhnn.agent.task

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Finds the user's own photos with the search inside Google Photos, which knows their faces, places and dates. Google lets no other app
 * search the whole library, so Agent types the question there and leaves the results open. Code does all of it: no model sees a photo or
 * the page.
 */
class Photos(goal: String, today: LocalDate = LocalDate.now(), private val settleMs: Long = SETTLE_MS) {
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
        var tapped = false
        var before = ""
        var backs = 0
        repeat(STEPS) {
            currentCoroutineContext().ensureActive()
            val screen = hands.look(app, say) ?: return failed(if (hands.alive()) "I couldn't read the screen." else LOST)
            if (screen.app != app) return failed("Stopped, because another app came to the front.")
            Guard.stop(screen)?.let { return failed(it) }
            val field = screen.items.filter { asks(it) }.singleOrNull()
            val entry = screen.items.filter { opens(it, screen) }.maxByOrNull { it.y }
            val notice = screen.items.firstOrNull { it.tappable && Guard.closes(it.label) }
            before = screen.outline()
            when {
                // Before the search has been opened, a field can belong to something else, such as a comment.
                field != null && (tapped || Guard.searches(field)) -> {
                    val now = hands.find(field, app) { i, _ -> asks(i) } ?: return@repeat
                    say("Typing the search")
                    if (hands.type(now.x, now.y, query, true)) return results(hands, app, before, say)
                    hands.tap(now.x, now.y)
                }
                notice != null -> hands.touch(notice, app) { i, s -> Guard.closes(i.label) && !Guard.rings(s) }
                entry != null && !tapped -> { say("Opening the search"); tapped = hands.touch(entry, app) { i, s -> opens(i, s) } }
                // The app can open on a photo or an album from last time.
                entry == null && !tapped && backs < 2 -> { backs++; hands.key(KEY_BACK) }
                else -> {}
            }
            hands.settle(before, settleMs)
        }
        return failed("I need you: I can't find the search field in Google Photos. If it asks you to set something up there, do that once and try again.")
    }

    /** Waits for the answer. Google Photos can think for some seconds, and shows its suggestions meanwhile. */
    private suspend fun results(hands: Hands, app: String, before: String, say: (String) -> Unit): End {
        hands.settle(before, settleMs)
        val end = System.currentTimeMillis() + WAIT_MS
        var last = ""
        var since = System.currentTimeMillis()
        while (true) {
            currentCoroutineContext().ensureActive()
            val screen = hands.look(app, say)?.takeIf { it.app == app } ?: return failed("I lost sight of Google Photos.")
            val now = screen.outline()
            val time = System.currentTimeMillis()
            if (now != last) since = time
            last = now
            val busy = screen.spins || screen.loading || screen.items.any { THINKS.containsMatchIn(it.label) }
            if (!busy && time - since >= settleMs / 2 || time >= end) {
                if (now == before) return failed("I need you: Google Photos didn't take the search. Open it and tap search on the keyboard.")
                return if (screen.items.any { !it.field && NONE.containsMatchIn(it.label) }) End("Answer: Google Photos found no $said.", false)
                else End("Done. I searched Google Photos for $said. Open it to see them.", true)
            }
            delay(CHECK_MS)
        }
    }

    private fun failed(why: String) = End(why, false)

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

        /** A field to search in. Google words it as a question to it, which [Guard.searches] takes for a message. */
        private fun asks(i: Screen.Item) = i.field && !WRITES.containsMatchIn(i.text)
        private fun opens(i: Screen.Item, s: Screen) = !i.field && SEARCH.matches(Wish.name(i).trim()) && !Guard.never(i, s)

        private fun words(any: String) = Past.words(any)
        private const val NOUN = "photos?|pictures?|pics?|images?|selfies?|screenshots?|videos?|ảnh|hình(?: ảnh)?|tấm ảnh|bức ảnh|video"
        private val PHOTOS = words(NOUN)
        private val IN_PHOTOS = words("(?:(?:on|in|from|using|with|trên|trong|ở|bằng|từ) )?(?:my |the )?google (?:photos|ảnh)(?: app)?|(?:on|in|trên|trong) (?:the )?photos(?: app)?")
        private val ME = words("(?:of|with|has|have|showing) (?:just |only )?(?:me|myself)|(?:i am|i'm|am i) in|(?:me|i) in (?:them|it)|có (?:mặt )?(?:tôi|mình|tui)|(?:chụp|của) (?:chính )?(?:mình tôi|bản thân)|(?:ảnh|hình) (?:chụp )?(?:tôi|mình)")
        private val MY = words("my|mine|i (?:took|take|shot|have)|(?:tôi|mình|tui|em|anh) (?:đã )?chụp|của (?:tôi|mình|tui|(?:em|anh)(?! (?:gái|trai|họ|ấy|em|chị)))")
        private val ELSE = words("send|share|delete|remove|edit|crop|upload|post|print|take (?:a|an|some|another)|make|create|move|copy|back ?up|save|download|set|use|gửi|chia sẻ|xoá|xóa|sửa|chỉnh|cắt|tải|đăng|chụp (?:một|1|cho|giúp|giùm|đi)|in ra|tạo|lưu|sao lưu|đặt|dùng|gallery|bộ sưu tập|instagram|facebook|messenger|zalo|whatsapp|telegram|wallpaper|hình nền|youtube|tiktok|remind|nhắc")
        private val HOW = words("how (?:do|to|can|does)|why|làm sao|làm thế nào|cách(?! đây)|tại sao|vì sao")
        /** Words that say nothing about what the photos show. "screenshots", "selfies" and "videos" do. */
        private val COMMON = words("photos?|pictures?|pics?|images?|tấm ảnh|bức ảnh|hình ảnh|ảnh|hình|find|show|search|see|look(?:ing)?|get|give|open|pull|bring|up|for|with|please|can|could|you|do|did|i|me|my|mine|all|any|the|a|an|of|on|in|at|from|that|were|was|are|is|have|has|there|what|which|where|some|taken|took|take|shot|want|to|hey|" +
            "tìm|xem|cho|mở|kiếm|lấy|giúp|hãy|những|các|mấy|tất cả|mọi|của|tôi|mình|tui|đã|chụp|được|ngày|vào|hôm|trong|ở|có|nào|không|muốn|với|nhé|đi|lúc|tấm|bức|cái|mà|là|gì|hồi|xin")
        private val SEARCH = Regex("search|ask(?: photos)?|tìm kiếm|tìm|hỏi(?: photos)?", RegexOption.IGNORE_CASE)
        private val WRITES = Regex("comment|message|caption|album|title|description|say something|bình luận|tin nhắn|chú thích|mô tả|tiêu đề|nói gì", RegexOption.IGNORE_CASE)
        private val THINKS = Regex("^(?:thinking|searching|looking|loading|finding|gathering|đang (?:tìm|nghĩ|tải|suy nghĩ))(?![\\p{L}])", RegexOption.IGNORE_CASE)
        private val NONE = Regex("no (?:results|photos|matches|items)(?![\\p{L}])|(?:couldn['’]t|could not|didn['’]t|can['’]t) find|nothing found|không (?:có|tìm thấy) (?:kết quả|ảnh|mục|hình)|không tìm thấy", RegexOption.IGNORE_CASE)

        private val DAY = DateTimeFormatter.ofPattern("MMMM d, yyyy", Locale.ENGLISH)
        private val MONTH = DateTimeFormatter.ofPattern("MMMM yyyy", Locale.ENGLISH)
        private const val STEPS = 10
        private const val SETTLE_MS = 3_000L
        private const val WAIT_MS = 25_000L
        private const val KEY_BACK = 4
    }
}
