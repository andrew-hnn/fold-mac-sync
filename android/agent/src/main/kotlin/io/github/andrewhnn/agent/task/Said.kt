package io.github.andrewhnn.agent.task

import org.json.JSONObject
import java.text.Normalizer

/**
 * Reads a ride or an order by its words, in English and Vietnamese, without a model: "đặt <item> trên Grab", "a bike to <place>". The
 * words around a name are a short list, and the name is what is left. Null as soon as one word has no place in it, and then the model reads it.
 */
object Said {
    fun read(goal: String, app: String): Pair<Plan.Kind, JSONObject>? {
        val said = clean(goal, app)
        if (said.isEmpty() || LEFT.containsMatchIn(said)) return null
        return ride(said, app)?.let { Plan.Kind.RIDE to it } ?: if (Purpose.FOOD.has(app)) order(said)?.let { Plan.Kind.ORDER to it } else null
    }

    /** [goal] without the app, the price limit and polite words, which others read. */
    private fun clean(goal: String, app: String): String {
        val name = Regex.escape(app)
        var said = Normalizer.normalize(Pick.without(goal), Normalizer.Form.NFC).replace(Regex("\\s+"), " ").trim()
        said = said.replace(any("(?:on|in|with|using|via|trên|trong|bằng|qua) (?:the |my )?(?:app |ứng dụng )?$name(?: app)?"), " ").replace(PRICE, " ")
        while (true) {
            val next = said.replace(Regex("\\s+"), " ").trim(' ', '.', ',', '!', '?').replace(POLITE, "").replace(TAIL, "")
            if (next == said) return said
            said = next
        }
    }

    private fun ride(said: String, app: String): JSONObject? {
        val kinds = "$CAR|$BIKE|$ANY|${Regex.escape(app)}"
        val m = whole("(?:(?:$ASK|(?:i )?(?:need|want)|take|(?:cho )?(?:tôi|mình|em) (?:cần|muốn)) )?(?:(?:me|us|(?:for|cho) (?:me|us|tôi|mình|em)) )?(?:(?:a|an|the|một|1) )?(?:(?:chuyến|cuốc|chiếc|con) )?(?:$TIER )?($kinds)(?: (?:ride|taxi))?(?: $TIER)?(?: (?:for me|cho (?:tôi|mình|em)))?(?: (?:to go|đi|để đi))? $TO (.+)").matchEntire(said)
            ?: whole("(?:take|drive|đưa|chở) (?:me|us|tôi|mình|em) (?:to|tới|đến|đi|về) (.+?) (?:by|bằng) (?:a )?(?:$TIER )?($CAR|$BIKE)(?: $TIER)?").matchEntire(said)
            ?: return null
        val (vehicle, place) = m.groupValues.drop(1).let { (a, b) -> if (whole("$CAR|$BIKE|$ANY|${Regex.escape(app)}").matches(a)) a to b else b to a }
        val to = place.replace(any("$TIER$"), "").trim().removePrefix("the ").trim()
        if (Wish.words(to).size !in 1..8 || JOINS.containsMatchIn(to) || whole("(?:$CAR|$BIKE|$ANY).*").matches(to)) return null
        return JSONObject().put("destination", to).apply { if (whole(CAR).matches(vehicle)) put("vehicle", "car") else if (whole(BIKE).matches(vehicle)) put("vehicle", "bike") }
    }

    private fun order(said: String): JSONObject? {
        val m = whole("(?:$ASK|buy|mua|i (?:need|want)|(?:tôi|mình|em) muốn) (?:(?:me|us|(?:for|cho) (?:me|us|tôi|mình|em)) )?(?:(\\d|a|an|some|one|two|three|một|hai|ba) )?(?:(?:$COUNTED)(?: of)? )?(.+?)(?: (?:from|at|ở|tại|của) (.+))?").matchEntire(said) ?: return null
        val (count, item, shop) = m.destructured
        if (Wish.words(item).size !in 1..6 || Wish.words(shop).size > 6 || listOf(item, shop).any { JOINS.containsMatchIn(it) }) return null
        // "Call mom": a call orders something only when it says how many.
        if (whole("(?:call|gọi) .*").matches(said) && count.isEmpty() && !any(COUNTED).containsMatchIn(said)) return null
        if (NO_ITEM.containsMatchIn(item) || HOW.containsMatchIn(item) || any("$CAR|$BIKE|$ANY").containsMatchIn(item)) return null
        return JSONObject().put("item", item).put("quantity", when (count.lowercase()) { "two", "hai" -> 2; "three", "ba" -> 3; else -> count.toIntOrNull() ?: 1 }).apply { if (shop.isNotEmpty()) put("shop", shop) }
    }

    private fun any(words: String) = Regex("(?<![\\p{L}\\p{N}])(?:$words)(?![\\p{L}\\p{N}])", RegexOption.IGNORE_CASE)
    private fun whole(words: String) = Regex(words, RegexOption.IGNORE_CASE)

    private const val ASK = "(?:book|get|call|order|grab|đặt|gọi|bắt|kêu|lấy)"
    private const val CAR = "(?:grab ?)?car|taxi|cab|ô tô|xe hơi|xe ô tô"
    private const val BIKE = "(?:grab ?)?bike|motor(?:bike|cycle)(?: taxi)?|xe máy|xe ôm|moto"
    private const val ANY = "ride|xe"
    private const val TO = "(?:to|tới|đến|đi|về|ra)"
    private const val TIER = "(?:(?:the |loại )?(?:cheapest|saver|rẻ nhất|tiết kiệm|premium|plus|vip|cao cấp|normal|standard|regular|thường|tiêu chuẩn))"
    private const val COUNTED = "ly|cốc|phần|suất|tô|bát|cái|hộp|đĩa|dĩa|chai|lon|cups?|bowls?|portions?|boxes|box|bottles?|cans?"
    private val PRICE = any("(?:dưới|không quá|tối đa|under|below|at most|no more than|less than|max) (?:\\d{1,3}(?:[.,]\\d{3})+|\\d+(?= ?(?:k|nghìn|ngàn)(?!\\p{L})))(?: ?(?:k|nghìn|ngàn|đồng|vnd|đ|₫))*")
    private val POLITE = whole("^(?:please|can you|could you|hey|hãy|giúp (?:tôi|mình|em)|làm ơn) ")
    private val TAIL = whole(" (?:please|for me|now|right now|giúp (?:tôi|mình|em)|cho (?:tôi|mình|em)|nhé|với|đi|ngay)$")
    /** What the user doesn't want, a time, or a limit that isn't a price. */
    private val LEFT = any("đừng|không|chưa|don['’]?t|not|never|without|except|trừ|under|below|within|dưới|tối đa|trong vòng|less|more|\\d+ ?(?:am|pm|h|giờ|phút|mins?|minutes?|k|nghìn)|\\d+:\\d+|today|tonight|tomorrow|later|hôm nay|tối nay|ngày mai|sáng mai|chiều mai|tối mai|lúc")
    /** Joins another thing to do, or says more than a name. */
    private val JOINS = Regex("[,;:?\"]|(?<![\\p{L}\\p{N}])(?:and|then|also|if|when|because|và|rồi|nếu|khi|vì|or|hoặc|to|for|from|with|by|but|for|cho|từ|bằng|nhưng|với|near(?:est)?|closest|gần(?: nhất)?|which|that|be|my next|next)(?![\\p{L}\\p{N}])", RegexOption.IGNORE_CASE)
    /** Said of how a dish is made, which is a field of its own. */
    private val HOW = any("ít|nhiều|thêm|extra|no|size|large|small|medium|lớn|nhỏ|nóng|hot|iced|spicy|cay")
    /** Too wide to search for, or no goods at all. */
    private val NO_ITEM = any("again|lại|history|status|usual|last|same|my|it|this|that|one|something|anything|món|đồ (?:ăn|uống)|food|lunch|dinner|breakfast|ăn (?:trưa|tối|sáng)|tables?|rooms?|tickets?|seats?|appointments?|bàn|phòng|vé|chỗ|lịch|hàng|giờ|báo thức|alarms?|địa chỉ|address|driver|tài xế|help")
}
