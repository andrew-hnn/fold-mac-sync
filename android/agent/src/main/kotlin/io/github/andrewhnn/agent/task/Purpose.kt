package io.github.andrewhnn.agent.task

/**
 * What several installed apps can do alike. A request that names one of them goes to that app: "book a Grab bike". One that only says
 * what it is for lets the user choose: "book a bike". Apps go by the names that the user sees.
 */
enum class Purpose(private val apps: Regex) {
    RIDE(names("grab|be(?: ?[-–:].*)?|(?:xanh|green) ?sm.*|gojek|uber|bolt|tada|maxim|indrive|vato|mai linh.*|vinasun.*")),
    FOOD(names("grab|shopeefood.*|be(?: ?[-–:].*)?|gojek|foodpanda|uber eats")),
    MAIL(names("gmail|e-?mail|samsung email|outlook|proton ?mail|spark.*|yahoo mail|thunderbird|k-9 mail|fairemail|bluemail|edison mail|canary mail|zoho mail"));

    /** What to ask when the user has to choose. */
    val question get() = when (this) { RIDE -> "Which app for the ride?"; FOOD -> "Which app for the order?"; MAIL -> "Which mail app?" }

    /** Whether the app called [label] does this. */
    fun has(label: String) = apps.matches(label.trim())

    private fun asked(goal: String) = when (this) {
        RIDE -> Plan.saysRide(goal) || BOOK.containsMatchIn(Past.plain(goal))
        FOOD -> ORDER.containsMatchIn(Past.plain(goal)) && !NO_ORDER.containsMatchIn(Past.plain(goal))
        MAIL -> Mails.asks(goal)
    }

    companion object {
        /** The apps among [installed] that can do [goal] alike, with what they are for. Null when it names an app, or when no app is known for it. */
        fun of(goal: String, installed: List<String>): Pair<Purpose, List<String>>? {
            val purpose = entries.firstOrNull { it.asked(goal) } ?: return null
            if (installed.any { named(it, goal) }) return null
            return installed.filter { purpose.has(it) }.distinct().ifEmpty { null }?.let { purpose to it }
        }

        /** Whether [goal] names the app [label]. "Email" and "be" are common words too, so those only count behind "in" or "on". */
        fun named(label: String, goal: String): Boolean {
            val name = Regex.escape(Past.plain(label))
            val said = Past.plain(goal)
            return if (COMMON.matches(label.trim())) Past.words("(?:in|on|with|using|from|trên|trong|bằng|qua|ở) (?:the |my |app |ứng dụng )?${name}s?").containsMatchIn(said)
                else Past.words(name).containsMatchIn(said) || Past.words(name).containsMatchIn(Past.plain(goal.replace(JOINED, " ")))
        }

        /** [goal] with the app that the user chose, as they could have said it. */
        fun on(goal: String, app: String): String = goal.trim().trimEnd('.', '?', '!') + (if (VIETNAMESE.containsMatchIn(Past.plain(goal))) " trên " else " on ") + app

        /** [goal] without the words for the phone itself, because "my phone" doesn't mean the app called Phone. */
        fun bare(goal: String): String = DEVICE.replace(goal, " ")

        /** Whether [goal] asks something about the phone itself, such as "how much storage does my phone have". Settings knows that. */
        fun device(goal: String): Boolean = DEVICE.containsMatchIn(goal) && QUESTION.containsMatchIn(Past.plain(goal))

        private val DEVICE = Regex("(?i)(?<![\\p{L}\\p{N}])(?:(?:my|this|your|our) (?:own |new |old )?phone(?:['’]s)?(?! (?:app|number))|điện thoại (?:của (?:tôi|mình|tớ|em|anh|chị)|này|tôi|mình))(?![\\p{L}\\p{N}])")
        private val QUESTION = Regex("^(?:what|which|how (?:much|many|old|full|big|long)|is|are|does|do|has|when|check|show)\\b|(?<!\\p{L})(?:gì|nào|mấy|bao nhiêu|bao lâu)(?!\\p{L})|(?<!\\p{L})(?:không|chưa)\\s*\\??$")

        private val COMMON = names("e-?mail|mail|be|spark|bolt|maxim|messages?|photos?|calendar|camera|phone|contacts?|clock|maps?|notes?|music|video|internet|store|home|settings|files|gallery|search|weather|health|wallet|tasks?")
        /** "GrabBike" names Grab. */
        private val JOINED = Regex("(?<=\\p{Ll})(?=\\p{Lu})")
        private val VIETNAMESE = Regex("[ăâđêôơưàảãáạằẳẵắặầẩẫấậèẻẽéẹềểễếệìỉĩíịòỏõóọồổỗốộờởỡớợùủũúụừửữứựỳỷỹýỵ]")
        /** A ride without a place to go to, which the app or Agent asks for later. */
        private val BOOK = Regex("^(?:(?:please|can you|could you|hãy|giúp (?:tôi|mình)|cho (?:tôi|mình)) )*(?:book|get|call|order|need|i need|đặt|gọi|bắt) (?:me |us |for me |cho (?:tôi|mình) )?(?:a |an |the |một |1 )?(?:(?:cheap|cheapest|normal|premium|electric) )?(?:(?:motor)?bike|motorbike taxi|car|ride|taxi|cab|xe máy|xe ôm|ô tô|xe hơi|xe)(?: (?:ride|taxi))?(?: (?:now|please|for me|rẻ nhất|thường|đi|nhé|ngay))*[.!?]?$")
        private val ORDER = Past.words("(?:order|get me|buy me|đặt|gọi|mua)(?: \\S+){0,4} (?:food|lunch|dinner|breakfast|meal|coffee|milk tea|bubble tea|tea|pizza|burgers?|noodles|rice|drinks?|snacks?|phở|bún|cơm|bánh(?: mì)?|mì|cháo|gà rán|trà(?: sữa)?|cà phê|cafe|bạc xỉu|đồ ăn|đồ uống|món|ăn (?:trưa|tối|sáng))")
        private val NO_ORDER = Past.words("tables?|bàn|recipes?|công thức|machines?|máy|how|cách|remind|nhắc|find|tìm|near me|gần đây")
    }
}

private fun names(any: String) = Regex(any, RegexOption.IGNORE_CASE)
