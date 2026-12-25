package io.github.andrewhnn.agent.task

import java.text.Normalizer

/**
 * Finds the function for a request by its words, without a model. A function's name says what it does and to what, such as
 * "find" and "alarms". The score is how well that fits, times how reliable the function has been on this phone.
 */
object FunctionMatch {
    /** What to do with a request: run [Use] at once, let the model choose from [Ask], or work on the screen. */
    sealed interface Choice {
        data class Use(val offer: Offer, val score: Double) : Choice
        data class Ask(val offers: List<Offer>, val best: Double) : Choice
        data object Screen : Choice
    }

    /** [named]: the user said the app's name, so [offers] are only its own. [trust] is from 0 to 1. */
    fun choose(goal: String, offers: List<Offer>, named: Boolean, trust: (Fn) -> Double): Choice {
        val said = Normalizer.normalize(goal, Normalizer.Form.NFC).lowercase()
        // "And then" is more than one function can do.
        val many = MORE.containsMatchIn(said)
        val scored = offers.map { it to fit(said, it.function.name) * trust(it.function) }.filter { it.second > 0 }.sortedByDescending { it.second }
        val best = scored.firstOrNull()?.second ?: 0.0
        val next = scored.getOrNull(1)?.second ?: 0.0
        return when {
            !many && best >= SURE && best - next >= AHEAD -> Choice.Use(scored[0].first, best)
            // An app that was named can call the thing something else, so its functions are worth a question.
            scored.isNotEmpty() -> Choice.Ask(scored.take(MOST).map { it.first }, best)
            named && offers.isNotEmpty() -> Choice.Ask(offers.take(MOST), 0.0)
            else -> Choice.Screen
        }
    }

    /** 1 when the request names both the action and the thing, 0 when it doesn't name the thing. */
    fun fit(said: String, function: String): Double {
        val words = function.replace(Regex("(?<=[a-z])[A-Z]")) { " " + it.value.lowercase() }.lowercase().split(' ')
        val thing = THINGS.entries.firstOrNull { (name, _) -> words.any { it.removeSuffix("s") == name } } ?: return 0.0
        if (!thing.value.containsMatchIn(said)) return 0.0
        val does = ACTIONS.filter { it.value.containsMatchIn(said) }.keys
        val action = when (words[0]) {
            "get", "find", "recall" -> "find"
            "play", "resume" -> "play"
            else -> words[0]
        }
        return when {
            // A question without a verb, such as "what's my next alarm".
            action in does || action == "find" && does.isEmpty() -> 1.0
            else -> 0.4
        }
    }

    /**
     * How far a function is trusted: what is known from tests, moved by how it [worked] and [failed] since. A failure weighs
     * twice, because a wrong function costs more than a look at the screen.
     */
    fun trust(function: Fn, worked: Int, failed: Int): Double {
        val start = if (function.name in PROVEN) 0.95 else 0.6
        return (start * 4 + worked) / (4 + worked + 2 * failed)
    }

    private const val SURE = 0.75
    private const val AHEAD = 0.2
    private const val MOST = 12
    /** Checked by hand on the phone. */
    private val PROVEN = setOf("findAlarms", "findTimers", "findFiles")

    private fun any(words: String) = Regex("(?<![\\p{L}])(?:$words)(?![\\p{L}])")
    private val MORE = any("and then|then|rồi|sau đó")
    private val THINGS = mapOf(
        "alarm" to any("alarms?|báo thức"),
        "timer" to any("timers?|hẹn giờ|đếm ngược"),
        "stopwatch" to any("stopwatch|bấm giờ"),
        "note" to any("notes?|ghi chú"),
        "folder" to any("folders?|thư mục"),
        "file" to any("files?|pdfs?|documents?|tệp|tập tin|tài liệu"),
        "photo" to any("photos?|pictures?|ảnh|hình"),
        "album" to any("albums?"),
        "person" to any("contacts?|phone number|danh bạ|số điện thoại"),
        "call" to any("calls?|cuộc gọi|gọi"),
        "music" to any("music|songs?|nhạc|bài hát"),
        "song" to any("songs?|music|bài(?: hát)?|nhạc"),
        "playing" to any("playing|đang phát|đang nghe"),
    )
    private val ACTIONS = mapOf(
        "find" to any("what|when|which|where|who|how many|any|list|find|search|do i have|is there|tìm|xem|nào|mấy|khi nào|bao nhiêu|có gì|ở đâu|của ai|gì"),
        "show" to any("show|open|mở"),
        "create" to any("create|set|add|new|make|write|tạo|đặt|cài|thêm|viết"),
        "update" to any("change|update|edit|move|turn off|turn on|disable|enable|đổi|sửa|tắt|bật"),
        "delete" to any("delete|remove|cancel|xoá|xóa|huỷ|hủy"),
        "make" to any("call|gọi"),
        "start" to any("start|begin|bắt đầu"),
        "stop" to any("stop|end|dừng"),
        "reset" to any("reset|đặt lại"),
        "play" to any("play|resume|continue|phát|mở|tiếp tục"),
        "pause" to any("pause|stop|dừng|tạm dừng"),
        "skip" to any("skip|next|previous|chuyển|bài tiếp|bài trước"),
    )
}
