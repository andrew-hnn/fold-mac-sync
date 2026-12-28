package io.github.andrewhnn.agent.chat

import io.github.andrewhnn.agent.Command
import io.github.andrewhnn.agent.Commands
import io.github.andrewhnn.agent.Ears
import io.github.andrewhnn.agent.Switch
import io.github.andrewhnn.agent.Words
import io.github.andrewhnn.agent.task.Outcome
import io.github.andrewhnn.agent.task.Plan
import io.github.andrewhnn.agent.task.Shape
import java.text.Normalizer

/** What the user wants, as [text] that is whole without the session. */
data class Request(
    val text: String,
    /** The user's own words, where they were only a follow-up. */
    val asked: String = text,
    /** False when it repeats something or Gemma worked it out. Then even a simple command waits for the user's tap. */
    val sure: Boolean = true,
    /** Something in it was only on this phone, so Gemini never works on it. */
    val local: Boolean = false,
    /** It goes back to a request that Agent did on the phone, which Gemini's side of the session doesn't know. */
    val phone: Boolean = false,
    /** Nothing has to be looked up in the session any more. */
    val ready: Boolean = false,
    /** The setting that "turn it off again" means. */
    val command: Command? = null,
)

/**
 * Turns a follow-up into a whole request, from what was asked in the same session. Code does the usual ones in no time. For the others Gemma
 * reads the session, on the phone. Only the whole request goes on from here, never the session itself.
 */
object Refer {
    /** What [text] means after [turns], when code can tell. [own] and [calendar] say whether Agent answers a request itself, and [whole] whether one has a way of its own. */
    fun code(text: String, turns: List<Turn>, own: (String) -> Boolean, calendar: (String) -> Boolean, whole: (String) -> Boolean): Request? {
        switch(text, turns)?.let { return it }
        val last = turns.lastOrNull()?.work ?: return null
        fun after(goal: String, sure: Boolean = true) = Request(goal, text, sure, last.local, phone = true, ready = true)
        (last.outcome as? Outcome.Question)?.takeIf { last.ask == null }?.let { question ->
            picked(text, last.options.sortedByDescending { it.chosen }.map { it.name to it.pick })?.let { return after(question.answered(last.goal, it)) }
            if (answers(text) && !whole(text)) return after(question.answered(last.goal, text.trim()))
        }
        val mine = own(last.goal)
        // Looking something up again does no harm. Anything else waits for a tap.
        if (AGAIN.matches(plain(text))) return after(last.goal, sure = mine)
        if (!mine) return null
        return (if (last.app.isEmpty() && calendar(last.goal)) Follow.up(text) else Follow.again(text, last.goal))?.let(::after)
    }

    // Settings

    /** The setting that "turn it off again" or "and Bluetooth?" means. It has to be the last thing done on the phone. */
    fun switch(text: String, turns: List<Turn>): Request? {
        val last = turns.lastOrNull { it.work != null }?.work ?: return null
        val answer = last.outcome as? Outcome.Answer ?: return null
        val setting = Switch.entries.firstOrNull { answer.text.matches(Regex("${Regex.escape(it.label)} is (?:on|off)")) }
        val light = answer.text.startsWith("Flashlight ")
        if (setting == null && !light) return null
        val said = Commands.normalize(text)
        (TURN.matchEntire(said) ?: BACK.matchEntire(said) ?: LAI.matchEntire(said))?.let { m ->
            val on = m.groupValues.drop(1).first { it.isNotEmpty() } in ON
            return Request("Turn ${if (on) "on" else "off"} ${setting?.label ?: "the flashlight"}", text, phone = true, ready = true, command = if (setting != null) Command.Set(setting, on) else Command.Flashlight(on))
        }
        if (setting != null && IS_IT.matches(said)) return Request("Is ${setting.label} on", text, phone = true, ready = true, command = Command.Set(setting, null))
        // Another setting, for which the same is wanted.
        val too = TOO.containsMatchIn(said)
        val name = TOO.replace(ALSO.replace(said, ""), "").trim()
        if (name.isEmpty() || name == said) return null
        val wish = Words.now.wish(Commands.normalize(last.goal))
        val goal = when (wish) { null -> listOf("is $name on", "$name có bật không"); true -> listOf("turn on $name", "bật $name"); false -> listOf("turn off $name", "tắt $name") }.firstOrNull { Commands.setting(it) != null } ?: return null
        // "And Bluetooth?" can also only ask.
        return Request(goal, text, sure = too || wish == null, phone = true, ready = true, command = Commands.setting(goal))
    }

    /** The same for a spoken follow-up, from what each recogniser [heard]. Nothing is switched when one of them heard more than that, see [Ears]. */
    fun spoken(heard: List<List<String>>, turns: List<Turn>): Request? {
        if (heard.mapNotNull { it.firstOrNull() }.any(Ears::more)) return null
        return heard.flatten().mapNotNull { switch(it, turns) }.distinctBy { it.command }.singleOrNull()
    }

    private const val IT = "it|that|this|them"
    private const val NO = "nó|cái (?:đó|này|kia|ấy)"
    private val ON = setOf("on", "bật", "mở")
    private val TURN = Regex("(?:(?:and|then|now|ok|actually) )*(?:turn|switch|put) (?:(?:$IT) (?:back )?(on|off)|back (on|off)(?: (?:$IT))?|(on|off) (?:$IT|again))(?: (?:again|now|back))*")
    private val BACK = Regex("(?:(?:and|now) )?(?:back (on|off)|(on|off) again)(?: now)?")
    /** One of the words behind the verb has to be there. A recogniser that only knows Vietnamese hears "tắt dark mode" as "tắt". */
    private val LAI = Regex("(?:(?:rồi|giờ|thôi|và) )*(bật|mở|tắt|ngắt)(?: (?:lên|luôn|ngay))*(?: (?:$NO|lại))(?: (?:$NO|lại|lên|luôn|ngay|đi))*")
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

    private val POINTS = words("(?<!time is )it(?! (?:take|takes|rain|rains|raining|snow|snows))|its|them|they|their|he|she|him|her|his|this one|these|those|(?<!(?:is|are|was|were) )there|that one|(?:the )?same|instead|again|(?:to|in|at|for|of|from|with|about|after|before|is|was|do|like|than|on|open|call|show|send|play|find|book|order|buy|read|check|cancel) that$|that (?:place|day|time|event|class|meeting|person|address|shop|ride|mail|app|setting)|" +
        "(?:the |an? )(?:first|second|third|fourth|fifth|last|next|other|cheaper|cheapest|faster|earlier|later|bigger|smaller|another) one|another one|nó|cái (?:đó|này|kia|ấy)|(?:ở|tới|đến|chỗ|nơi|hôm|lúc|người|quán|món|lớp|buổi|ngày|bạn|anh|chị|cô|em) (?:đó|ấy)|cái thứ \\S+|cái còn lại|như (?:vậy|thế)|lần nữa|lúc nãy|vừa (?:nãy|rồi)")
    private val STARTS = Regex("^(?:and|what about|how about|or|but|then|còn|thế còn|vậy còn|thế|vậy|và|rồi)(?!\\p{L})")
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
     * Gemini, makes it [Request.local]. [here] says whether a request stays on the phone.
     */
    fun read(answer: String, text: String, turns: List<Turn>, here: (String) -> Boolean): Request {
        val whole = Plan.json(answer)?.optString("request")?.trim()?.trim('"').orEmpty()
        val more = terms(whole) - terms(text) - LITTLE
        if (whole.isEmpty() || whole.length > 400 || more.isEmpty()) return Request(text, ready = true)
        val (phone, gemini) = turns.partition { it.work != null }
        val told = gemini.flatMap { terms(it.asked) + terms(it.text) }.toSet()
        val said = phone.filter { !it.work!!.local && !here(it.work.goal) }.flatMap { terms(it.asked) + terms(it.work!!.goal) }.toSet()
        return Request(whole, text, sure = false, local = (more - told - said).isNotEmpty(), phone = (more - told).isNotEmpty(), ready = true)
    }

    private fun terms(s: String) = Regex("[\\p{L}\\p{N}]+").findAll(plain(s)).map { it.value }.toSet()
    /** Words that tell nobody anything. */
    private val LITTLE = ("a an the is are was were do does did be to of in on at for from with by and or my me i you your what which when where who how much many long far that this it there will can " +
        "là có của tôi mình ở tại trên trong cho với và hay hoặc gì nào khi đâu ai bao nhiêu lâu xa không được đi đến tới từ lúc vào một các những này đó").split(' ').toSet()

    private fun plain(s: String) = Normalizer.normalize(s, Normalizer.Form.NFC).lowercase().replace('’', '\'').replace(Regex("\\s+"), " ").trim().trimEnd('?', '!', '.', ' ')
    private fun words(any: String) = Regex("(?<![\\p{L}\\p{N}])(?:$any)(?![\\p{L}\\p{N}])")
    /** About 2,500 tokens, which leaves enough for the rules and the answer, also in Vietnamese. */
    private const val ROOM = 5_000
}
