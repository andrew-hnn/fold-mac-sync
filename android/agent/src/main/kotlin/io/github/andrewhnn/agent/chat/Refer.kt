package io.github.andrewhnn.agent.chat

import io.github.andrewhnn.agent.Command
import io.github.andrewhnn.agent.Commands
import io.github.andrewhnn.agent.Ears
import io.github.andrewhnn.agent.Switch
import io.github.andrewhnn.agent.Words
import io.github.andrewhnn.agent.task.Outcome
import io.github.andrewhnn.agent.task.Plan
import io.github.andrewhnn.agent.task.Shape
import io.github.andrewhnn.agent.task.Work
import java.text.Normalizer

/** What the user wants, as [text] that is whole without the chat. */
data class Request(
    val text: String,
    /** The user's own words, where they were only a follow-up. */
    val asked: String = text,
    /** False when it repeats something or Gemma worked it out. Then even a simple command waits for the user's tap. */
    val sure: Boolean = true,
    /** Something in it was only on this phone, so Gemini never works on it. */
    val local: Boolean = false,
    /** It goes back to a request that Agent did on the phone, which Gemini's side of the chat doesn't know. */
    val phone: Boolean = false,
    /** Nothing has to be looked up in the chat any more. */
    val ready: Boolean = false,
    /** The setting that "turn it off again" means. */
    val command: Command? = null,
    /** What Agent says itself, because it can't do this and nobody else can either. */
    val answer: String? = null,
    /** The user picked a web search for it, or said so. */
    val web: Boolean = false,
    val page: Boolean = false,
) {
    /** The same for spoken words that [Refer.spoken] didn't take: a recogniser can have dropped a part, so a setting waits for the user's tap. */
    fun aloud() = if (command == null) this else copy(sure = false)
}

/**
 * Turns a follow-up into a whole request, from what was asked in the same chat. Code does the usual ones in no time. For the others Gemma
 * reads the chat, on the phone. Only the whole request goes on from here, never the chat itself.
 */
object Refer {
    /** What [text] means after [turns], when code can tell. [own] and [calendar] say whether Agent answers a request itself, and [whole] whether one has a way of its own. */
    fun code(text: String, turns: List<Turn>, own: (String) -> Boolean, calendar: (String) -> Boolean, whole: (String) -> Boolean, now: Long = System.currentTimeMillis()): Request? {
        (switch(text, turns, now) ?: limited(text, turns))?.let { return it }
        val last = turns.lastOrNull()?.work ?: return null
        val fresh = now - turns.last().id <= JUST_MS
        fun after(goal: String, sure: Boolean = true) = Request(goal, text, sure, last.local, phone = true, ready = true)
        (last.outcome as? Outcome.Question)?.takeIf { last.ask == null }?.let { question ->
            picked(text, last.options.sortedByDescending { it.chosen }.map { it.name to it.pick })?.let { return after(question.answered(last.goal, it)) }
            // Someone who comes back to an old chat wants something new.
            if (fresh && answers(text) && !whole(text)) return after(question.answered(last.goal, text.trim()))
        }
        val mine = own(last.goal)
        // Looking something up again does no harm. Anything else waits for a tap.
        if (again(text)) return after(last.goal, sure = mine)
        if (!mine) return null
        return (if (last.app.isEmpty() && calendar(last.goal)) Follow.up(text) else Follow.again(text, last.goal))?.let(::after)
    }

    // Settings

    /** The setting that "turn it off again" or "and Bluetooth?" means. It has to be the last thing done on the phone. When Gemini answered since, or some time went by, "it" can be something else, and the user is asked. */
    fun switch(text: String, turns: List<Turn>, now: Long = System.currentTimeMillis()): Request? {
        val turn = turns.lastOrNull { it.work != null } ?: return null
        val last = turn.work!!
        val just = turn === turns.last() && now - turn.id <= JUST_MS
        val (setting, light) = switched(last)
        if (setting == null && !light) return null
        val said = Commands.normalize(text)
        (TURN.matchEntire(said) ?: BACK.matchEntire(said) ?: LAI.matchEntire(said))?.let { m ->
            val on = m.groupValues.drop(1).first { it.isNotEmpty() } in ON
            return Request("Turn ${if (on) "on" else "off"} ${setting?.label ?: LIGHT}", text, sure = just, phone = true, ready = true, command = if (setting != null) Command.Set(setting, on) else Command.Flashlight(on))
        }
        if (setting != null && IS_IT.matches(said)) return Request("Is ${setting.label} on", text, phone = true, ready = true, command = Command.Set(setting, null))
        // Another setting, for which the same is wanted.
        val too = TOO.containsMatchIn(said)
        val name = TOO.replace(ALSO.replace(said, ""), "").trim()
        if (name.isEmpty() || name == said) return null
        val wish = Words.now.wish(Commands.normalize(last.goal))
        val goal = when (wish) { null -> listOf("is $name on", "$name có bật không"); true -> listOf("turn on $name", "bật $name"); false -> listOf("turn off $name", "tắt $name") }.firstOrNull { Commands.setting(it) != null } ?: return null
        // "And Bluetooth?" can also only ask.
        return Request(goal, text, sure = too && just || wish == null, phone = true, ready = true, command = Commands.setting(goal))
    }

    /** The setting that [work] was about, or whether that was the flashlight. Also when Agent only said that it can't do more with it. */
    private fun switched(work: Work): Pair<Switch?, Boolean> {
        // An answer about a page can say the same words, and no command is local.
        if (work.local) return null to false
        val said = work.outcome?.text.orEmpty()
        return Switch.entries.firstOrNull { said == "${it.label} is on" || said == "${it.label} is off" || said == limit(it.label) } to (work.outcome is Outcome.Answer && said.startsWith("Flashlight ") || said == limit(LIGHT))
    }

    /** "Turn it off at ten", right after a setting. Only this phone knows what "it" is, and Agent can't wait for a time or a condition. */
    private fun limited(text: String, turns: List<Turn>): Request? {
        val (setting, light) = switched(turns.lastOrNull()?.work ?: return null)
        if (setting == null && !light || !MORE.containsMatchIn(Commands.normalize(text))) return null
        return Request(text, phone = true, ready = true, answer = limit(setting?.label ?: LIGHT))
    }
    private fun limit(name: String) = "I can only turn $name on or off right away, not at a set time or together with something else. I left it as it is."
    private const val LIGHT = "the flashlight"

    /** The same for a spoken follow-up, from what each recogniser [heard]. Nothing is switched when one of them heard more than that, see [Ears]. Then the longer words count, and Agent says that it can't do those. */
    fun spoken(heard: List<List<String>>, turns: List<Turn>, now: Long = System.currentTimeMillis()): Request? {
        val all = heard.flatten()
        val longer = all.filter { Ears.more(it) || NOT.containsMatchIn(Commands.normalize(it)) }
        if (longer.isNotEmpty()) return longer.firstNotNullOfOrNull { limited(it, turns) }
        // The likeliest words of each count. A less likely "turn it off" beside "turn it up" only shows that nobody can tell.
        return heard.mapNotNull { it.firstOrNull() }.mapNotNull { switch(it, turns, now) }.distinctBy { it.command }.singleOrNull()
    }
    private val NOT = Regex("(?<!\\p{L})(?:don t|do not|not|never|đừng|khỏi|không cần)(?!\\p{L})")

    /** "Turn it off" as the first words of a chat. Nobody can know what "it" is, and Gemini can't do it either. */
    fun nothing(text: String): Request? {
        val said = Commands.normalize(text)
        if (!TURN.matches(said) && !BACK.matches(said) && !LAI.matches(said)) return null
        return Request(text, phone = true, ready = true, answer = "This is a new chat, so I don’t know what you mean by that. Name it, such as “turn off battery saver”.")
    }

    private const val IT = "it|that|this|them"
    private const val NO = "nó|cái (?:đó|này|kia|ấy)"
    private val ON = setOf("on", "bật", "mở")
    private val TURN = Regex("(?:(?:and|then|now|ok|actually) )*(?:turn|switch|put) (?:(?:$IT) (?:back )?(on|off)|back (on|off)(?: (?:$IT))?|(on|off) (?:$IT|again))(?: (?:again|now|back))*")
    private val BACK = Regex("(?:(?:and|now) )?(?:back (on|off)|(on|off) again)(?: now)?")
    /** One of the words behind the verb has to be there. A recogniser that only knows Vietnamese hears "tắt dark mode" as "tắt". */
    private val LAI = Regex("(?:(?:rồi|giờ|thôi|và) )*(bật|mở|tắt|ngắt)(?: (?:lên|luôn|ngay))*(?: (?:$NO|lại))(?: (?:$NO|lại|lên|luôn|ngay|đi))*")
    private val MORE = Regex("^(?:(?:and|then|now|ok|actually|don t|do not|rồi|giờ|thôi|và|đừng) )*(?:(?:turn|switch|put) (?:(?:$IT) (?:back )?(?:on|off)|(?:back )?(?:on|off) (?:$IT))|(?:bật|mở|tắt|ngắt) (?:(?:lên|lại) )?(?:$NO))(?= |$)")
    private val IS_IT = Regex("is (?:it|that) (?:(?:still|now|turned|switched) )*(?:on|off)(?: now| or (?:on|off))?|(?:$NO) (?:(?:có|đang|còn|vẫn) )*(?:bật|tắt|mở)(?: hay tắt)?(?: không| chưa)?")
    private val ALSO = Regex("^(?:(?:and|what about|how about|(?:thế |vậy )?còn|và) )+")
    private val TOO = Regex(" (?:too|as well|also|nữa|luôn|cũng vậy|thì sao)$")

    // Questions and repeats

    /** What the user picks from [options], by its place in the list or by its name. */
    private fun picked(text: String, options: List<Pair<String, String>>): String? {
        val said = Commands.normalize(text)
        val at = PLACE.matchEntire(said)?.groupValues?.get(1)?.let { w -> w.toIntOrNull() ?: PLACES[w] ?: options.size }
        val option = if (at != null) options.getOrNull(at - 1) else options.filter { Commands.normalize(it.first) == said }.singleOrNull()
        return option?.second?.ifEmpty { null }
    }
    private val PLACES = mapOf("first" to 1, "đầu tiên" to 1, "nhất" to 1, "second" to 2, "third" to 3, "fourth" to 4, "fifth" to 5)
    private val PLACE = Regex("(?:(?:take|choose|pick|chọn|lấy) )?(?:the |number |option |số |(?:cái|món|quán|lựa chọn)(?: số)? )?(?:thứ )?(\\d|first|second|third|fourth|fifth|last|đầu tiên|nhất|cuối(?: cùng)?)(?: (?:one|1))?")

    /** Whether [text] can be the answer to a question of Agent's, such as an address. */
    private fun answers(text: String) = plain(text).let { said -> said.isNotEmpty() && '?' !in text && said.split(' ').size <= 14 && !leans(text) && !ASKS.containsMatchIn(said) && !NO_ANSWER.matches(said) }
    private val ASKS = Regex("^(?:what|which|who|whose|when|where|why|how|is|are|do|does|did|can|could|will|would|should|tell|show|write|explain|find|turn|tại sao|vì sao|làm sao|ai|khi nào|bao giờ|có phải)(?!\\p{L})|(?<!\\p{L})(?:gì|là ai|ở đâu|như thế nào|thế nào|bao nhiêu|mấy|không|chưa)$")
    private val NO_ANSWER = Regex("(?:yes|yeah|yep|ok|okay|no|nope|sure|thanks?|thank you|stop|cancel|never ?mind|forget it|có|ừ|ờ|vâng|dạ|được|không|thôi|cảm ơn|cám ơn|huỷ|hủy|dừng)(?: .{0,12})?")
    private val AGAIN = Regex("(?:(?:please|ok|and|now) )*(?:(?:do|try|run|ask|check|look)(?: (?:it|that|this))? (?:again|once more|one more time)|again|once more|one more time|repeat(?: (?:it|that))?|(?:the )?same again)(?: please)?|(?:làm|thử|xem|kiểm tra|hỏi|tìm) lại(?: (?:đi|lần nữa|giúp (?:tôi|mình)|nhé|xem))*|(?:một |1 )?lần nữa(?: đi)?")

    /** Whether [text] seems to need what was said before it. */
    fun leans(text: String): Boolean = plain(text).let { said -> POINTS.containsMatchIn(said) || STARTS.containsMatchIn(said) || BARE.matches(said) }

    /**
     * Whether [text] goes back to a private answer when it comes right after one. It is wider than [leans]: "how long will that take?", and a question that names nothing, such as "who's coming?".
     * One too many only means that Agent asks for a whole question. "Will it rain" and "how much is gold" are whole.
     */
    fun back(text: String): Boolean = leans(text) || THAT.containsMatchIn(RAIN.replace(plain(text), " ")) || !(Web.needs(text) && !THE.containsMatchIn(plain(text))) && OPENS.containsMatchIn(plain(text)) && terms(text).map { it.lowercase() }.count { it.length > 1 && it !in LITTLE } <= 1
    private val THAT = words("it|that|this|đó|này|ấy|đấy")
    private val RAIN = words("(?:will|is|does|did) it (?:be |going to )?(?:rain|raining|snow|snowing|sunny)")
    private val THE = words("the")
    private val OPENS = Regex("^(?:who|whom|whose|when|where|which|how (?:long|far|many|much)|what time|ai|khi nào|bao giờ|mấy giờ|ở đâu|bao lâu|bao xa|bao nhiêu)(?!\\p{L})")

    /** [request], which Gemma made of [text] after the private answer [last]. Gemma often leaves "how long does it last?" as it is, so code decides that Gemini doesn't get it. */
    fun guarded(request: Request, text: String, last: Work): Request = if (back(text) || echoes(text, last)) request.copy(phone = true) else request

    /** Whether [text] can be about the [last] answer although nothing in it points back, such as "who's coming?" after a look at the calendar. */
    fun near(text: String, last: Work) = terms(text).size <= 4 || echoes(text, last)
    /**
     * Whether [text] goes back to a [private] answer further up, although Gemini gave the last one: "when does that clinic close?". It points at something, and names what only
     * the private answer had. What Gemini or the user said since is known there.
     */
    fun further(text: String, turns: List<Turn>, private: (Work) -> Boolean): Boolean {
        if (!leans(text) && !THAT.containsMatchIn(RAIN.replace(plain(text), " "))) return false
        val open = turns.filter { it.work == null }.flatMap { terms("${it.asked} ${it.text}") }.map { it.lowercase() }.toSet()
        val rest = terms(text).filter { it.lowercase() !in open }.joinToString(" ")
        return turns.takeLast(20).any { t -> t.work != null && echoes(rest, t.work) && private(t.work) }
    }

    /** Whether [text] has a word that the user can only have from the [last] answer. */
    fun echoes(text: String, last: Work): Boolean {
        fun words(s: String) = terms(s).map { it.lowercase() }.filter { it.length > 2 && it !in LITTLE }.toSet()
        val answer = words(last.outcome?.text.orEmpty()) + last.options.flatMap { words("${it.name} ${it.detail}") }
        return words(text).any { it in answer - words(last.goal) }
    }

    private val POINTS = words("(?<!time is )it(?! (?:take|takes|rain|rains|raining|snow|snows))|its|them|they|their|he|she|him|her|his|this one|these|those|(?<!(?:is|are|was|were) )there|that one|(?:the )?same|instead|again|(?:to|in|at|for|of|from|with|about|after|before|is|was|do|like|than|on|open|call|show|send|play|find|book|order|buy|read|check|cancel) that$|that (?:place|day|time|event|class|meeting|person|address|shop|ride|mail|app|setting)|" +
        "(?:the |an? )(?:first|second|third|fourth|fifth|last|next|other|cheaper|cheapest|faster|earlier|later|bigger|smaller|another) one|another one|nó|cái (?:đó|này|kia|ấy)|(?:ở|tới|đến|chỗ|nơi|hôm|lúc|người|quán|món|lớp|buổi|ngày|bạn|anh|chị|cô|em) (?:đó|ấy)|cái thứ \\S+|cái còn lại|như (?:vậy|thế)|lần nữa|lúc nãy|vừa (?:nãy|rồi)")
    private val STARTS = Regex("^(?:and|what about|how about|or|but|then|còn(?! (?:bao nhiêu|bao lâu|mấy|gì|ai|lại)(?!\\p{L}))|thế còn|vậy còn|thế|vậy|và|rồi)(?!\\p{L})")
    private val BARE = Regex("(?:when|where|who|which|which one|how long|how much|how many|how far|what time|with whom|who with|until when|since when|khi nào|ở đâu|ai|với ai|mấy giờ|bao lâu|bao nhiêu|bao xa|đến mấy giờ)")

    // Everything else

    val RULES = """You complete the newest message that a user sends to the assistant on their phone, so that it can be understood on its own. You get the conversation before it, the oldest first.
- request (text): the newest message as one whole request, in the language of that message and in the user's voice.
- What the message leaves out or points to, with words such as "it", "there" or "the second one", or by naming only what is different, is filled in from the conversation. Names, places and times are copied as they are written there.
- What the newest message says itself always counts. The conversation only fills the gaps.
- A message that is whole already is copied word for word.
Reply with one JSON object: {"request": "<the whole request>"}"""

    val SHAPE = Shape.all("request" to Shape.TEXT)

    /** The newest [turns] that fit, and [text]. Gemma has 4,096 tokens for everything. */
    fun situation(text: String, turns: List<Turn>, now: String): String {
        var room = ROOM
        val shown = turns.asReversed().filter { it.done }.map(::lines).takeWhile { room -= it.length; room >= 0 }.asReversed()
        return "It is now $now.\n\nConversation:\n${shown.joinToString("\n")}\n\nNewest message: ${text.take(400)}"
    }

    private fun lines(turn: Turn): String {
        val work = turn.work
        val options = work?.options.orEmpty().sortedByDescending { it.chosen }.take(6).mapIndexed { i, o -> "${i + 1}. ${o.name}${if (o.detail.isEmpty()) "" else ", ${o.detail}"}" }
        val answer = (listOf(work?.outcome?.text ?: turn.text) + options).joinToString("\n")
        return "User: ${short(work?.goal ?: turn.asked, 200)}\nAssistant: ${short(answer, 700)}"
    }
    private fun short(s: String, most: Int) = if (s.length <= most) s else s.take(most) + "…"

    /**
     * The request in Gemma's [answer]. Code finds out where its words come from: what neither the user said for something that Google may see, nor
     * Gemini, makes it [Request.local]. A name that is also a common word, such as An or Long, has to stand there as a name. [here] says whether a request stays on the phone.
     */
    fun read(answer: String, text: String, turns: List<Turn>, here: (String) -> Boolean): Request {
        val whole = Plan.json(answer)?.optString("request")?.trim()?.trim('"').orEmpty()
        if (whole.isEmpty() || whole.length > 400) return Request(text, ready = true)
        val (phone, gemini) = turns.partition { it.work != null }
        val (open, closed) = phone.partition { !it.work!!.local && !here(it.work.goal) }
        val secret = (phone.flatMap { t -> listOf(t.work!!.outcome?.text.orEmpty()) + t.work.options.map { "${it.name} ${it.detail}" } } + closed.flatMap { listOf(it.asked, it.work!!.goal) })
            .flatMap(::terms).filter { it[0].isUpperCase() }.map { it.lowercase() }.toSet()
        val more = terms(whole).filterIndexed { i, w -> w.lowercase().let { it !in LITTLE || i > 0 && w[0].isUpperCase() || it in NAMES && it in secret } }
        /** What is left of [words] without those in [texts]. */
        fun without(words: List<String>, texts: List<String>): List<String> {
            val all = texts.flatMap(::terms)
            val names = all.filter { it[0].isUpperCase() }.map { it.lowercase() }.toSet()
            val any = all.map { it.lowercase() }.toSet()
            return words.filter { w -> w.lowercase().let { it !in if (it in secret && (it in NAMES || it in LITTLE)) names else any } }
        }
        val new = without(more, listOf(text))
        if (new.isEmpty()) return Request(text, ready = true)
        val unknown = without(new, gemini.flatMap { listOf(it.asked, it.text) })
        return Request(whole, text, sure = false, local = without(unknown, open.flatMap { listOf(it.asked, it.work!!.goal) }).isNotEmpty(), phone = unknown.isNotEmpty(), ready = true)
    }

    /** With their capitals. */
    private fun terms(s: String) = Regex("[\\p{L}\\p{N}]+").findAll(Normalizer.normalize(s, Normalizer.Form.NFC)).map { it.value }.toList()
    /** Common words that are names of people or places too. */
    private val NAMES = "an long my will can do anh hay hai ba tư năm mai hoa thu xuân đông nam bắc sơn hà bình may mark rose".split(' ').toSet()
    /** Words that tell nobody anything. */
    private val LITTLE = ("a an the is are was were do does did be to of in on at for from with by and or my me i you your what which when where who how much many long far that this it there will can " +
        "là có của tôi mình ở tại trên trong cho với và hay hoặc gì nào khi đâu ai bao nhiêu lâu xa không được đi đến tới từ lúc vào một các những này đó").split(' ').toSet()

    /** Whether [text] only asks for the last request once more. */
    fun again(text: String) = AGAIN.matches(plain(text))

    private fun plain(s: String) = Normalizer.normalize(s, Normalizer.Form.NFC).lowercase().replace('’', '\'').replace(Regex("\\s+"), " ").trim().trimEnd('?', '!', '.', ' ')
    private fun words(any: String) = Regex("(?<![\\p{L}\\p{N}])(?:$any)(?![\\p{L}\\p{N}])")
    /** For this long "it" is the setting that was switched last, without a question. Someone who comes back to a chat later can mean something else. */
    const val JUST_MS = 30 * 60_000L
    /** About 2,500 tokens, which leaves enough for the rules and the answer, also in Vietnamese. */
    private const val ROOM = 5_000
}
