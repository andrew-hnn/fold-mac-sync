package io.github.andrewhnn.agent.chat

import io.github.andrewhnn.agent.task.Agenda
import java.text.Normalizer

/** Who gets a message that isn't a simple command. */
enum class Way { OWN, APP, GEMINI }

object Follow {
    /**
     * Gemini only gets what is left over: a question that is Agent's [own], about the calendar, photos, mails or a service, is none of its business, and one that names an [app] first shows the card
     * that says what Google gets. [task] is true for a ride or a watch, which need an app even when none is named.
     */
    fun way(text: String, app: String?, own: Boolean, task: Boolean): Way = when {
        own -> Way.OWN
        task -> Way.APP
        app != null && !about(text, app) -> Way.APP
        else -> Way.GEMINI
    }

    fun calendar(goal: String) = Agenda.asks(goal)

    /** The calendar question that "and on Friday?" means after another one. Null when it is about something else. */
    fun up(text: String): String? {
        val said = norm(text).replace(JOIN, " ").replace(SIGNS, " ").trim()
        return if (said.isNotEmpty() && DAYS.matches(said)) "calendar $said" else null
    }

    /** Whether [text] asks about the [app] itself, such as "what is Spotify", and not for something in it. */
    private fun about(text: String, app: String): Boolean {
        val said = norm(text)
        return KNOW.containsMatchIn(said) && !OWN.containsMatchIn(said) && !words("(?:on|in|from|trên|ở|trong|từ) (?:the |app )?${Regex.escape(norm(app))}").containsMatchIn(said)
    }

    private fun norm(s: String) = Normalizer.normalize(s, Normalizer.Form.NFC).lowercase().replace('’', '\'').trim()
    private fun words(any: String) = Regex("(?<![\\p{L}\\p{N}])(?:$any)(?![\\p{L}\\p{N}])")

    private val KNOW = words("what is|what's|what are|who (?:is|owns|made)|why|how (?:do|does|to|can|safe|good)|explain|difference between|compare|better than|là gì|là ai|tại sao|vì sao|như thế nào|thế nào là|làm sao|so sánh|khác gì|có tốt không|có an toàn không")
    private val OWN = words("my|mine|me|i|của (?:tôi|mình|em|anh)")
    private val SIGNS = Regex("[?!.,\\s]+")
    private val JOIN = words("and|then|what about|how about|on|for|còn|thế|vậy|thì sao|thì|sao|vào|nhé|nha|ạ")
    private const val DAY = "today|tonight|tomorrow|yesterday|the day after tomorrow|day after tomorrow|(?:next |this )?(?:week|weekend|monday|tuesday|wednesday|thursday|friday|saturday|sunday)|" +
        "hôm nay|hôm qua|ngày mai|ngày kia|(?:sáng|chiều|tối) (?:nay|mai)|(?:tuần|cuối tuần)(?: này| sau| tới)?|(?:thứ (?:hai|ba|tư|năm|sáu|bảy|[2-7])|chủ nhật)(?: tuần (?:này|sau|tới)| này| sau| tới)?|(?:ngày )?\\d{1,2}/\\d{1,2}"
    private val DAYS = Regex(DAY)
}
