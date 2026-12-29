package io.github.andrewhnn.agent.page

import java.text.Normalizer

enum class Kind { PRIVATE, PHONE, OPEN }

internal fun plain(text: String) = Normalizer.normalize(text.lowercase().replace('đ', 'd'), Normalizer.Form.NFD)
    .replace(Regex("\\p{M}+"), "").replace(Regex("[’']"), "").replace(Regex("[^a-z0-9]+"), " ").trim()

enum class Route { USUAL, MISSING, PRIVATE, PHONE, CONFIRM, GEMINI }

object Pages {
    private const val PAGE = "(?:web ?page|page|screen|article|website|tab)"
    /** "The website of X" and "my screen is dim" are about something else, so those words need a verb that goes with a page. */
    private val named = Regex("\\b(?:(?:this|current) $PAGE(?! (?:flicker\\w*|protector|size|time|brightness|resolution|record\\w*|burn\\w*|problem|issue)\\b)|this (?:email|mail|chat|message)|(?:whats|what is|see|read|shown|showing) (?:shown |open )?on (?:the |my )?screen" +
        "|(?:summari[sz]e|translate|explain|describe|read) (?:the|my) $PAGE|what does (?:the|my) $PAGE say" +
        "|(?:trang(?: web)?|bai(?: viet| bao)?|email|tin nhan|doan chat|man hinh) nay|tren man hinh(?: (?:co|dang|la|noi|viet|hien)| *$)|man hinh (?:dang )?(?:co|hien|noi) gi" +
        "|(?:tom tat|dich|giai thich|doc) (?:noi dung )?man hinh)\\b")
    private val question = Regex("\\b(?:summari[sz]e|summary|describe|translate|explain|read|what|whats|how|why|who|is|does|tell me|tom tat|dich|giai thich|doc|gi|sao|khong)\\b")
    /** Something that was read before, or something to do with the page. "Does this page say when they open?" is still a question. */
    private val other = Regex("\\b(?:yesterday|last week|did i (?:read|see)|hom qua|tuan truoc|fix|(?:and|then|va|roi) (?:send|save|share|gui|luu))\\b" +
        "|^(?:(?:please|can you|could you|hay|giup toi) )*(?:send|save|share|email|play|turn|open|close|tat|mo(?! ta )|gui|luu|dong)\\b")
    /** Only polite words can stand before it. "Can my employer read this?" is about something else. */
    private val bare = Regex("(?:(?:please|can you|could you|will you|hey|hi|ok|so|and|but|now|then|quickly|briefly|hay|giup toi|ban|oi|a) )*(?:(?:summari[sz]e|translate|explain|read) (?:this|that|it)(?: (?:to|into|in) [a-z]+)?|what (?:does (?:this|that|it) (?:say|mean)|is this)|whats this|whats (?:this|it) about|(?:tom tat|dich|giai thich|doc) (?:cai )?nay(?: sang tieng [a-z]+)?|cai nay (?:la|noi) gi)(?: please| nhe| giup toi)?")

    private const val IMAGE = "(?:picture|photo|image|chart|graph|map|comic|drawing|painting|diagram|screenshot)"
    private const val HINH = "(?:anh|hinh(?: anh)?|buc tranh|tranh(?: truyen)?|bieu do|do thi|ban do|so do)"
    private val visual = Regex("\\b(?:(?:this|that) $IMAGE|(?:describe|explain|read|in|on|does|shows?) the $IMAGE" +
        "|$HINH (?:nay|do)|(?:mo ta|giai thich|doc|trong|tren) $HINH" +
        "|who (?:drew|painted|made|took) (?:this|that)|ai (?:da )?(?:ve|chup) (?:cai )?nay" +
        "|what colou?r is (?:this|that|it)|what colou?r (?:is|are) .+ on (?:the|my) screen|(?:day|(?:cai )?nay) (?:la )?mau gi|mau (?:nay la mau )?gi tren man hinh)\\b")
    private val seen = Regex("\\b(?:$IMAGE|colou?rs?|$HINH|mau|chup)\\b")
    /** "Anh" is England too, and without its accent it looks like the word for a picture. */
    private val england = Regex("\\b(tieng|nuoc|sang) anh\\b")
    private fun words(text: String) = plain(text).replace(england, "$1")
    private val identify = Regex("(?:.* )?(?:what is this|whats this|(?:cai )?nay la gi|day la (?:cai )?gi)(?: please| nhe)?")

    private val visualQuestion = Regex("\\b(?:ai|mo ta|where|which|can|show|o dau|nao)\\b")

    fun explicit(text: String) = words(text).let {
        !other.containsMatchIn(it) && (named.containsMatchIn(it) && question.containsMatchIn(it) ||
            visual.containsMatchIn(it) && (question.containsMatchIn(it) || visualQuestion.containsMatchIn(it)))
    }

    /** After an answer, "explain this" is about that answer. */
    fun picture(text: String, hasText: Boolean, manual: Boolean? = null, follow: Boolean = false, answered: Boolean = false) = manual ?: words(text).let {
        ((if (answered) explicit(text) else asks(text)) || follow && !other.containsMatchIn(it)) && (!hasText || identify.matches(it) || seen.containsMatchIn(it) || visual.containsMatchIn(it))
    }

    fun asks(text: String) = explicit(text) || plain(text).let { bare.matches(it) || it == "day la gi" || it == "day la cai gi" }
    private val currentMessage = Regex("\\b(?:this (?:email|mail|chat|message)|(?:email|tin nhan|doan chat) nay)\\b")
    fun message(text: String) = explicit(text) && currentMessage.containsMatchIn(plain(text))

    fun route(text: String, kind: Kind?, attached: Boolean, consent: Boolean, answered: Boolean, search: Boolean, otherRequest: Boolean, picture: Boolean = false): Route {
        if (otherRequest || search && !(attached && consent && kind == Kind.OPEN)) return Route.USUAL
        if (picture && kind == Kind.OPEN) return Route.CONFIRM
        if (!attached && !explicit(text) && (answered || !asks(text))) return Route.USUAL
        return when (kind) {
            null -> Route.MISSING
            Kind.PRIVATE -> Route.PRIVATE
            Kind.PHONE -> Route.PHONE
            Kind.OPEN -> if (consent) Route.GEMINI else Route.CONFIRM
        }
    }
}
