package io.github.andrewhnn.agent.chat

import java.text.Normalizer

/** Who gets a message that isn't a simple command. */
enum class Way { OWN, APP, GEMINI }

object Follow {
    /**
     * Gemini only gets what is left over: a question that is Agent's [own], about the calendar, photos, mails, a service or what was on the screen, is none of its business, and one for an [app] first shows the card
     * that says what Google gets. [task] is true for a ride or a watch, which need an app even when none is named.
     */
    fun way(text: String, app: String?, own: Boolean, task: Boolean): Way = when {
        own -> Way.OWN
        task -> Way.APP
        app != null && !about(text, app) -> Way.APP
        else -> Way.GEMINI
    }

    /** The calendar question that "and on Friday?" means after another one. Null when it is about something else. */
    fun up(text: String): String? {
        val said = said(text)
        return if (said.isNotEmpty() && DAYS.matches(said)) "calendar $said" else null
    }

    /** The question [before] with the day in [text] instead of its own, such as "what do I teach Friday". Null when [text] is more than a day. */
    fun again(text: String, before: String): String? {
        val said = said(text)
        return if (said.isNotEmpty() && ANY_DAY.matches(said)) Normalizer.normalize(before, Normalizer.Form.NFC).replace(ITS_DAY, " ").replace(Regex("\\s+"), " ").trim().trimEnd('?', '!', '.', ' ') + " $said" else null
    }

    private fun said(text: String) = norm(text).replace(JOIN, " ").replace(SIGNS, " ").trim()

    /** Whether [text] asks about the [app] itself, such as "what is Spotify", and not for something in it. Settings is also the app for questions about the phone, which don't name it. */
    private fun about(text: String, app: String): Boolean {
        val said = norm(text)
        return norm(app) in said && KNOW.containsMatchIn(said) && !OWN.containsMatchIn(said) && !words("(?:on|in|from|trên|ở|trong|từ) (?:the |app )?${Regex.escape(norm(app))}").containsMatchIn(said)
    }

    private fun norm(s: String) = Normalizer.normalize(s, Normalizer.Form.NFC).lowercase().replace('’', '\'').trim()
    private fun words(any: String) = Regex("(?<![\\p{L}\\p{N}])(?:$any)(?![\\p{L}\\p{N}])")

    private val KNOW = words("what is|what's|what are|who (?:is|owns|made)|why|how (?:do|does|to|can|safe|good)|explain|difference between|compare|better than|là gì|là ai|tại sao|vì sao|như thế nào|thế nào là|làm sao|so sánh|khác gì|có tốt không|có an toàn không")
    private val OWN = words("my|mine|me|i|của (?:tôi|mình|em|anh)")
    private val SIGNS = Regex("[?!.,\\s]+")
    private val JOIN = words("and|then|what about|how about|on|for|còn|thế|vậy|thì sao|thì|sao|vào|nhé|nha|ạ")
    private const val DAY = "last week|tuần (?:trước|rồi)|today|tonight|tomorrow|yesterday|the day after tomorrow|day after tomorrow|(?:next |this )?(?:week|weekend|monday|tuesday|wednesday|thursday|friday|saturday|sunday)|" +
        "hôm nay|hôm qua|ngày mai|ngày kia|(?:sáng|chiều|tối) (?:nay|mai)|(?:tuần|cuối tuần)(?: này| sau| tới)?|(?:thứ (?:hai|ba|tư|năm|sáu|bảy|[2-7])|chủ nhật)(?: tuần (?:này|sau|tới)| này| sau| tới)?|(?:ngày )?\\d{1,2}/\\d{1,2}"
    private val DAYS = Regex(DAY)
    private const val MONTH = "(?:jan|feb|mar|apr|may|jun|jul|aug|sep|oct|nov|dec)\\p{L}*"
    /** Days that have been too, and dates in words. The longest comes first, because it takes what fits. */
    private const val MORE = "(?:last|past) (?:week|weekend|monday|tuesday|wednesday|thursday|friday|saturday|sunday)|last night|this (?:morning|afternoon|evening)|(?:the )?day before yesterday|hôm kia|(?:sáng|chiều|tối) qua|" +
        "(?:tuần|cuối tuần|thứ (?:hai|ba|tư|năm|sáu|bảy|[2-7])|chủ nhật)(?: tuần)? (?:trước|rồi|vừa rồi)|(?:ngày )?\\d{1,2} tháng \\d{1,2}|$MONTH \\d{1,2}(?:st|nd|rd|th)?|\\d{1,2}(?:st|nd|rd|th)? (?:of )?$MONTH"
    private val ANY_DAY = Regex("$MORE|$DAY")
    private val ITS_DAY = Regex("(?<![\\p{L}\\p{N}])(?:(?:on|for|in|vào|hôm) )?(?:$MORE|$DAY)(?:['’]s)?(?![\\p{L}\\p{N}])", RegexOption.IGNORE_CASE)
}
