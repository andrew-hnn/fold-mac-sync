package io.github.andrewhnn.agent.task

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive

/**
 * Types something into the search of an [app] that the user knows as [name], and waits for the results. Code finds the way by the names
 * that a search has, and taps nothing but the search and what closes a notice.
 */
class AppSearch(private val hands: Hands, private val app: String, private val name: String, private val say: (String) -> Unit, private val settleMs: Long = SETTLE_MS,
    /** How long a page of results has to stay the same before it counts. */ private val quietMs: (Screen) -> Long = { settleMs / 2 }) {
    /** What to tell the user after [run] gave null. */
    var failed = ""
        private set

    /** The page with the results of [query], or null when it didn't get there. It doesn't wait any longer for a page that is [sure]. */
    suspend fun run(query: String, sure: (Screen) -> Boolean = { false }): Screen? {
        var tapped = false
        var backs = 0
        repeat(STEPS) {
            currentCoroutineContext().ensureActive()
            val screen = look() ?: return null
            val field = screen.items.filter { asks(it) }.singleOrNull()
            val entry = screen.items.filter { opens(it, screen) }.maxByOrNull { it.y }
            val notice = screen.items.firstOrNull { it.tappable && Guard.closes(it.label) }
            val before = screen.outline()
            when {
                // Before the search has been opened, a field can belong to something else, such as a comment.
                field != null && (tapped || Guard.searches(field)) -> {
                    val now = hands.find(field, app) { i, _ -> asks(i) } ?: return@repeat
                    say("Typing the search")
                    if (hands.type(now.x, now.y, query, true)) return results(before, sure)
                    hands.tap(now.x, now.y)
                }
                notice != null -> hands.touch(notice, app) { i, s -> Guard.closes(i.label) && !Guard.rings(s) }
                entry != null && !tapped -> { say("Opening the search"); tapped = hands.touch(entry, app) { i, s -> opens(i, s) } }
                // The app can open on something from last time, such as a photo.
                entry == null && !tapped && backs < 2 -> { backs++; hands.key(KEY_BACK) }
                else -> {}
            }
            hands.settle(before, settleMs)
        }
        return fail("I need you: I can't find the search field in $name. If it asks you to set something up there, do that once and try again.")
    }

    /** The screen of the app, or null when nothing may be done on it. */
    suspend fun look(): Screen? {
        val screen = hands.look(app, say) ?: return fail(hands.unread())
        if (screen.app != app) return fail("Stopped, because another app came to the front.")
        return Guard.stop(screen)?.let { fail(it) } ?: screen
    }

    /** Waits for the answer. An app can think for some seconds, and shows its suggestions meanwhile. */
    private suspend fun results(before: String, sure: (Screen) -> Boolean): Screen? {
        hands.settle(before, settleMs)
        val end = System.currentTimeMillis() + WAIT_MS
        var last = ""
        var since = System.currentTimeMillis()
        while (true) {
            currentCoroutineContext().ensureActive()
            val screen = look() ?: return null
            val now = screen.outline()
            val time = System.currentTimeMillis()
            if (now != last) since = time
            last = now
            val busy = screen.spins || screen.loading || screen.items.any { THINKS.containsMatchIn(it.label) }
            if (now != before && sure(screen)) return screen
            if (!busy && time - since >= quietMs(screen) || time >= end)
                return if (now == before) fail("I need you: $name didn't take the search. Open it and tap search on the keyboard.") else screen
            delay(CHECK_MS)
        }
    }

    private fun fail(why: String): Screen? { failed = why; return null }

    companion object {
        /** Whether [page] says that the search found nothing. */
        fun nothing(page: Screen) = page.items.any { !it.field && NONE.containsMatchIn(it.text) }

        /** A field to search in. Google words it as a question to it, which [Guard.searches] takes for a message. */
        private fun asks(i: Screen.Item) = i.field && !WRITES.containsMatchIn(i.text)
        private fun opens(i: Screen.Item, s: Screen) = !i.field && SEARCH.matches(Wish.name(i).trim()) && !Guard.never(i, s)

        private val SEARCH = Regex("(?:search|tìm kiếm|tìm)(?: (?:(?:in|your) )?(?:(?:e-?)?mails?|photos?)| (?:trong )?(?:thư|email|ảnh))?|(?:ask|hỏi)(?: photos)?", RegexOption.IGNORE_CASE)
        private val WRITES = Regex("comment|message|caption|album|title|description|say something|compose|subject|bình luận|tin nhắn|chú thích|mô tả|tiêu đề|nói gì|soạn|chủ đề", RegexOption.IGNORE_CASE)
        private val THINKS = Regex("^(?:thinking|searching|looking|loading|finding|gathering|đang (?:tìm|nghĩ|tải|suy nghĩ))(?![\\p{L}])", RegexOption.IGNORE_CASE)
        private val NONE = Regex("no (?:results|photos|matches|items|e?mails|messages)(?![\\p{L}])|(?:couldn['’]t|could not|didn['’]t|can['’]t) find|there (?:are|were|is) no(?:t any)?(?![\\p{L}])|there (?:aren|weren|isn)['’]t any|(?:wasn['’]t|not|weren['’]t) able to find|unable to find|(?:doesn['’]t|does not|don['’]t|do not) (?:have|contain) any(?![\\p{L}])|nothing (?:found|in )|không (?:có|tìm thấy) (?:(?:bất (?:kỳ|kì|cứ)|bức|tấm|một|cái) )*(?:kết quả|ảnh|mục|hình|thư|email|video)|không (?:tìm|thể tìm) (?:thấy|được)", RegexOption.IGNORE_CASE)

        const val SETTLE_MS = 3_000L
        private const val STEPS = 10
        private const val WAIT_MS = 25_000L
        private const val KEY_BACK = 4
    }
}
