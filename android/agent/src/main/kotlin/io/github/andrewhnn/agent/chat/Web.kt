package io.github.andrewhnn.agent.chat

import io.github.andrewhnn.agent.task.Past

/**
 * Whether a message is one for the web. Only plain code, so it is known at once. What it isn't sure about is left to Gemini, which can still search by itself.
 * Neither says that a message may leave the phone. [Chat] decides that, before it asks here.
 */
object Web {
    /** Whether the user says themself that [text] is to be searched for: "search the web for ...", "tìm trên mạng ...". */
    fun asked(text: String): Boolean = Past.plain(text).trimEnd('?', '.', '!', ' ').let { said -> !NOT_ASKED.containsMatchIn(said) && ASKED.any { it.containsMatchIn(said) } }

    /** Whether the answer to [text] changes from day to day, so that only a search knows it: news, the weather, prices, opening hours and results. */
    fun needs(text: String): Boolean {
        val said = Past.plain(text).trimEnd('?', '.', '!', ' ')
        return !MAKES.containsMatchIn(said) && (!TIMELESS.containsMatchIn(said) || FRESH.containsMatchIn(said)) && CHANGES.any { it.containsMatchIn(said) }
    }

    /** Whether [text], such as "and in Đà Lạt?", goes on with [before], which was searched for. It names only what is different, so the kind of question is that of the last one. */
    fun goesOn(text: String, before: Turn?): Boolean = before != null && before.work == null && (before.web || before.searched) && Refer.leans(text) && !TALK.containsMatchIn(Past.plain(text))
    private val TALK = Past.words("why|explain|write|rewrite|translate|shorter|longer|simpler|summari[sz]e|thanks?|thank you|tại sao|vì sao|giải thích|viết|dịch|tóm tắt|ngắn hơn|cảm ơn|cám ơn")

    private const val POLITE = "^(?:(?:please|can you|could you|hey|ok|hãy|làm ơn|giúp (?:tôi|mình|em|anh)|nhờ bạn|bạn) )*"
    private const val PRODUCT = "maps?|play|photos?|drive|calendar|docs|sheets|home|pay|wallet|keep|translate|chrome|meet|chat|lens|lịch|ảnh|dịch|bản đồ"
    private val ASKED = listOf(
        Regex("$POLITE(?:do a )?(?:web|internet|google|online) search(?: |$)"),
        Regex("$POLITE(?:search|browse|check|look (?:on|in|through))(?: (?:on|in|through))? (?:the )?(?:web|internet)(?: (?:for|about|to see|if|whether|what|when|where|who|which|how|why)(?: |$)|$)"),
        Regex("$POLITE(?:search|look|find|check|browse)(?: \\S+)* (?:online|on (?:google|the (?:web|internet)))$"),
        Regex("$POLITE(?:search|look|check) online(?: |$)"),
        Regex("${POLITE}google (?!(?:$PRODUCT|is|has|was|does|did|can|will|accounts?|one|assistant|authenticator|app)(?!\\p{L}))\\S"),
        Regex("$POLITE(?:search|check|ask)(?: (?:on|in|with))? google(?! (?:$PRODUCT)(?!\\p{L}))(?: |$)"),
        Regex("$POLITE(?:lên )(?:mạng|web|internet|google) (?:để )?(?:tìm|tra|xem|coi|kiểm tra|search)(?: |$)"),
        Regex("$POLITE(?:tìm|tra|xem|coi|search|kiểm tra)(?: \\S+)* (?:trên|qua) (?:mạng(?! xã hội)|web|internet|google(?! (?:$PRODUCT)(?!\\p{L})))(?!\\p{L})"),
        Regex("$POLITE(?:tra|search) (?:mạng|web|google)(?! (?:$PRODUCT)(?!\\p{L}))(?: |$)"),
    )

    /** Someone else is online, or something was bought there. */
    private val NOT_ASKED = Regex("(?<!\\p{L})(?:is|are|was|were|be|go|goes|went|stay|still|back|appear|appears) online$|(?<!\\p{L})(?:buy|bought|sell|sold|order|ordered|met|meet)(?!\\p{L}).* online$|(?<!\\p{L})(?:mua|bán|đặt|quen|gặp|học|làm) (?:\\S+ )?(?:trên|qua) (?:mạng|web|internet)")

    /** To write or translate something needs no search, also when it is about the weather. */
    private val MAKES = Regex("$POLITE(?:write|draft|compose|rewrite|translate|imagine|viết|soạn|dịch)(?!\\p{L})")
    /** What only the news of the day explains. */
    private val FRESH = Past.words("today(?:'s)?|tonight|yesterday|latest|right now|this week|hôm nay|hôm qua|bây giờ|hiện nay|tuần này|mới nhất")
    /** Nor does something that is explained the same way every day. */
    private val TIMELESS = Regex("$POLITE(?:explain|define|summari[sz]e|why (?:is|are|do|does)|how (?:do|does) (?!.*\\bcosts?$)|giải thích|định nghĩa|tóm tắt|tại sao|vì sao)(?!\\p{L})|(?: là gì| nghĩa là gì|what does .+ mean)$")

    private const val DAY = "now|right now|today|tonight|tomorrow|this (?:morning|afternoon|evening|week|weekend)|(?:on )?(?:monday|tuesday|wednesday|thursday|friday|saturday|sunday)s?"
    private val CHANGES = listOf(
        // News
        Past.words("(?:latest|breaking|recent|current|today's) (?:\\S+ )?news|news (?:about|on|from|today|in)|headlines|what's happening (?:in|with)|tin tức|tin mới(?: nhất)?|thời sự"),
        Regex("$POLITE(?:(?:what's|what is|show me|tell me) )?(?:the )?news$"),
        // The weather
        Past.words("(?:what's|what is|how's|how is|check) the (?:weather|temperature)|weather (?:in|at|for|today|tomorrow|tonight|now|this|on|forecast|like)|weather forecast|(?:will|is|does) it (?:be |going to )?(?:rain|raining|snow|snowing|sunny)|how (?:hot|cold|warm|humid) (?:is|will) it|air quality|aqi|" +
            "thời tiết|dự báo|trời (?:\\S+ ){0,3}(?:mưa|nắng|lạnh|nóng)|có mưa|mưa không|bao nhiêu độ|chất lượng không khí"),
        Regex("$POLITE(?:the )?weather$"),
        // Prices
        Past.words("(?:price|cost)s? of|(?:gold|stock|share|gas|petrol|oil|bitcoin|ticket) prices?|exchange rate|how much (?:do|does) .+ cost|how much (?:is|are) (?!\\d|(?:too|it|that|this|enough|left|my|in my)(?!\\p{L}))\\S+|" +
            "(?<!đánh |trị |định )giá (?:vàng|xăng|dầu|đô|usd|euro|bitcoin|vé|cổ phiếu)|(?<!đánh |trị |định )giá (?:\\S+ ){0,6}(?:hôm nay|bây giờ|hiện nay|hiện tại|bao nhiêu)|(?:tỷ|tỉ) giá"),
        // Opening hours
        Past.words("opening (?:hours|times)|how late is .+ open|(?:is|are) .+ (?:open|closed) (?:$DAY|late|at .+)|(?:when|what time) (?:do|does|is|will) .+ (?:open|close)|giờ mở cửa|(?:mở|đóng) cửa (?:\\S+ ){0,4}(?:mấy giờ|khi nào|lúc nào|không|chưa)|(?:mấy giờ|khi nào)(?: .+)? (?:mở|đóng) cửa"),
        // Results, and who or what is the newest
        Past.words("who won (?:.+ )?(?:last night|yesterday|today|tonight|this \\S+|the (?:game|match|race)|last \\S+|20\\d\\d)|(?:final |live )?scores? (?:of|for|in|today)|standings|release date|(?:latest|newest) (?:version|release|update|model)|(?:who is|who's) the (?:current|new)|flight status|" +
            "kết quả (?:trận|bóng đá|xổ số)|(?:tỷ|tỉ) số|lịch thi đấu|(?:phiên bản|bản cập nhật|mẫu) mới nhất|(?:tổng thống|thủ tướng|chủ tịch) .*(?:hiện nay|hiện tại|bây giờ)"),
    )
}
