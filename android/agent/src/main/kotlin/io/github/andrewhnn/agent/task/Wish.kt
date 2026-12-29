package io.github.andrewhnn.agent.task

import org.json.JSONObject
import java.text.Normalizer

/**
 * What has to be true at the end of a task. The list has the same lines for every request, so no kind of task needs one of its own: the
 * right [thing] by its name, [wanted] for it, every one of [details], and the last tap left to the user. What the user didn't mention
 * stays as the app has it. The model takes the words out of the request, and code checks them against it.
 */
class Wish(val thing: String, val wanted: String, val details: List<String>, private val looks: Boolean, /** For a request to switch something: whether it should be on. */ val on: Boolean? = null) {
    /** What is looked for, for a question. */
    val what = if (wanted.isEmpty()) thing else if (looks) "$wanted of $thing" else "$thing, $wanted"

    /** The list in short, for the notification. */
    val steps = listOf("Find ${short(thing)}") + (if (looks || wanted.isEmpty()) emptyList() else listOf(short(wanted).replaceFirstChar(Char::uppercase))) +
        details.map(::short) + if (looks) "Read the answer" else "Leave the last tap to you"

    /**
     * The details that [s] doesn't show as they were asked for. One line has to have all the words, and a choice has to be the selected
     * one. A limit or a "not" can't be seen in one line, so those are always for the user to check.
     */
    fun missing(s: Screen, written: Boolean = true) = details.filter { d -> LIMIT.containsMatchIn(d) || NOT.containsMatchIn(d) || s.items.none { (!it.target || it.on || written && it.field && !Guard.searches(it)) && has(it.text, d.replace(AT, "")) } }

    /** The switch of [thing] on [s], by exactly its name. A row and the switch in it can both have that name. */
    fun switch(s: Screen, thing: String = this.thing) = s.items.filter { it.sets && same(name(it), thing) }.takeIf { all -> all.all { it.y == all[0].y && on(it) == on(all[0]) } }?.firstOrNull()

    /** The one of two choices, such as "Light" and "Dark", that switches [thing] to what is wanted. */
    fun choice(s: Screen): Screen.Item? {
        if (on == null) return null
        val choices = s.items.filter { it.choice }
        val named = choices.filter { val w = words(name(it)); w.isNotEmpty() && words(thing).take(w.size) == w }.singleOrNull() ?: return null
        return if (on) named else (choices - named).singleOrNull()
    }

    /** [line] is another value than the one asked for, such as "5 minutes" for "2 minutes". It counts as soon as it is tapped. */
    fun another(line: Screen.Item) = wanted.isNotEmpty() && !has(line.label, wanted) && (line.choice || listOf(wanted, name(line)).all { VALUE.matches(it.trim()) })

    /** The line of [s] that says that [thing] is as [wanted], or null. One that says more can say something else, such as "Large text is off". */
    fun shown(s: Screen): Screen.Item? {
        if (wanted.isEmpty() || on != null || missing(s).isNotEmpty()) return null
        val about = s.items.any { !it.target && same(it.label, thing) }
        val all = words("$thing $wanted")
        return s.items.firstOrNull { !it.field && !it.button && has(it.text, wanted) && (has(it.text, thing) && all.containsAll(words(it.text)) || about && it.on && same(name(it), wanted)) }
    }

    companion object {
        const val FORM = """- thing (text): the person, place, setting or other thing that the request is about.
- wanted (text): what the user wants to know about it, or what it should become.
- day (text): the day and the time that the request names.
- details (list of texts): every other limit, number and choice that the request names, one in each entry.
Each text is a few words copied from the request. A field that the request says nothing about is empty."""
        val SHAPE = Shape.needs(listOf("thing"), "thing" to Shape.TEXT, "wanted" to Shape.TEXT, "day" to Shape.TEXT, "details" to Shape.TEXTS)

        /**
         * The form for a simple request, read by code: a verb, a name, perhaps what it should become, and the [app]. Null when anything
         * is left over that code can't place, and then the model reads it. [of] finds the numbers, limits and days by itself.
         */
        fun read(goal: String, app: String, looks: Boolean): JSONObject? {
            if (NOT.containsMatchIn(goal)) return null
            val said = without(goal, app)
            val (thing, wanted) = if (looks) ((IS.matchEntire(said) ?: LOOKS.matchEntire(said))?.groupValues?.get(1) ?: return null) to "" else
                SWITCHES.firstNotNullOfOrNull { it.matchEntire(said) }?.let { it.groupValues[1] to "" } ?: SET.matchEntire(said)?.let { it.groupValues[1] to it.groupValues[2] } ?:
                GET.matchEntire(said)?.let { it.groupValues[2] to it.groupValues[1] } ?: OPEN.matchEntire(said)?.let { it.groupValues[1] to "" } ?: return null
            val name = thing.trim()
            if (listOf(name, wanted).any { MORE.containsMatchIn(it) || words(it).size > 5 } || words(name).isEmpty() || words(name) == listOf("may") || Plan.days(name).any() || NUMBERS.containsMatchIn(name)) return null
            return JSONObject().put("thing", name).put("wanted", wanted.trim())
        }
        /** [goal] without the name of the [app] and without "please". */
        private fun without(goal: String, app: String) = goal.trim().trimEnd('?', '.', '!').replace(Regex("(?:^| )(?:on|in|from|with|using|trên|trong|ở|bằng) (?:the |my )?(?:app )?${Regex.escape(app)}(?: app)?(?![\\p{L}])", RegexOption.IGNORE_CASE), "")
            .replace(POLITE, "").trim()
        /** What to look for when the model named nothing that is in the [goal]: what it says, without the app and the words that begin a question. */
        fun about(goal: String, app: String) = without(goal, app).replace(ASKING, "").trim().ifEmpty { goal.trim() }
        private val ASKING = whole("^(?:(?:what|which|who|whose|where|when|why|how|much|many|is|are|do|does|did|the|my|i|have)(?:['’]s|['’]re)? )+")
        private fun whole(words: String) = Regex(words, RegexOption.IGNORE_CASE)
        private val POLITE = whole("^(?:(?:please|can you|could you|hey|hãy|giúp (?:tôi|mình|em)|làm ơn|cho (?:tôi|mình))[ ,]+)+|[ ,]+(?:please|for me|giúp (?:tôi|mình|em)|nhé|đi|với)$")
        private const val MY = "(?:(?:me|for me) )?(?:(?:the|my|a|an) )?"
        private val SWITCHES = listOf(whole("(?:turn|switch) (?:on|off) $MY(.+)"), whole("(?:turn|switch) $MY(.+) (?:on|off)"), whole("(?:enable|disable|bật|tắt) $MY(.+)"))
        private val SET = whole("(?:set|change|đổi|chỉnh|đặt|chuyển) $MY(.+?) (?:to|thành|sang|về|là) (.+)")
        private val GET = whole("(install|update|download|cài đặt|cài|cập nhật|tải) $MY(.+)")
        private val OPEN = whole("(?:open|go to|mở|vào) $MY(.+?)(?: page)?")
        private val LOOKS = whole("(?:what(?:['’]s| is| are)|show(?: me)?|check|see|tell me|xem|kiểm tra|cho xem) $MY(.+?)(?: (?:là gì|là bao nhiêu|thế nào))?")
        private val IS = whole("(?!(?:what|which|who|how|when|where|why) )(?:(?:is|are) $MY)?(.+?)(?: (?:is|are|có|đang|có đang))? (?:(?:turned |switched |still )?(?:on|off|enabled|disabled|active)|(?:bật|tắt)(?: (?:không|chưa))?)")
        /** What [goal] asks about, when it only asks if that is on or off, without a number or a day that says which one. */
        fun state(goal: String): String? = IS.matchEntire(goal.trim().trimEnd('?', '.', '!', ' '))?.groupValues?.get(1)?.takeIf { Plan.asks(goal) && !NUMBERS.containsMatchIn(goal) && Plan.days(goal).none() }
        /** Joins a second thing to do, or says more than a name. */
        private val MORE = Regex("(?<![\\p{L}])(?:and|then|also|if|when|because|và|rồi|nếu|khi|vì|or|hoặc|to|for|at|cho|lúc)(?![\\p{L}])|[,;:]", RegexOption.IGNORE_CASE)

        /** The list from the filled in [form]. Words that aren't in the [goal] are the model's own and don't count. Days and numbers that it left out do. */
        fun of(form: JSONObject, goal: String, looks: Boolean): Wish {
            fun said(name: String) = form.optString(name).trim().takeIf { it != "null" && has(goal, it) }.orEmpty()
            val thing = said("thing")
            val wanted = said("wanted")
            val details = (listOf(said("day")) + form.optJSONArray("details")?.let { a -> List(a.length()) { a.optString(it).trim() } }.orEmpty().filter { has(goal, it) })
                .filter { it.isNotEmpty() && it != thing && it != wanted }.toMutableList()
            fun add(part: String) { details.removeAll { has(part, it) }; details += part }
            fun covered(part: String) = (details + thing + wanted).any { has(it, part) }
            // What the words around a number say belongs to it: "under 50k", "4 pm", "Landmark 81".
            for (n in NUMBERS.findAll(goal)) {
                val (limit, before, number, after) = n.destructured
                val ways = if (limit.isNotEmpty()) listOf(limit + number + after) else listOf(number + after, before.replace(AT, "").let { if (':' in number && it.startsWith("for ")) "" else it } + number).filter { it != number }.ifEmpty { listOf(number) }
                if (ways.none(::covered)) add(ways[0])
            }
            for (part in (NOT.findAll(goal) + Plan.days(goal)).map { it.value.trim() }) if (!covered(part)) add(part)
            val switch = goal.replace(NOT, " ").let { g -> listOf(ON, OFF).map { it.containsMatchIn(g) } }
            return Wish(thing.ifEmpty { goal.trim() }, wanted, details.distinct().take(MOST), looks, if (looks || switch[0] == switch[1]) null else switch[0])
        }

        /** The words of [s] without accents, in small letters. */
        fun words(s: String) = WORDS.findAll(Normalizer.normalize(s.lowercase(), Normalizer.Form.NFD).replace(MARKS, "").replace('đ', 'd')).map { it.value }.toList()
        /** Whether [text] has every word of [part]. */
        fun has(text: String, part: String): Boolean {
            val (all, p) = words(text) to words(part)
            // "wifi" is there in "Wi-Fi 6".
            return p.isNotEmpty() && (all.containsAll(p) || p.joinToString("").let { one -> one.length > 3 && all.indices.any { i -> (i + 1..minOf(all.size, i + 4)).any { all.subList(i, it).joinToString("") == one } } })
        }
        /** The same name, however it is written: "Wi-Fi" is "wifi". */
        fun same(a: String, b: String) = words(a).joinToString("").let { it.isNotEmpty() && it == words(b).joinToString("") }
        /** The name in a row, without its state and what stands under it. */
        /** Whether the switch in [line] is on. A switch that can be tapped by itself only shows in the text of its row. */
        fun on(line: Screen.Item) = line.on || line.text.endsWith(" (on)")
        fun name(line: Screen.Item) = line.label.replace(STATE, "").substringBefore(", ").removeSuffix(" (on)").removeSuffix(" (off)")

        /** What Samsung's rows say before their name: "Off, Switch, Show on Apps screen". */
        private val STATE = whole("^(?:(?:on|off|(?:đang )?(?:bật|tắt)), )?(?:switch|công tắc), ")

        private fun short(s: String) = s.take(60)
        private const val MOST = 8
        private val VALUE = Regex("\\d+(?:[.,:]\\d+)*(?: ?\\p{L}+){0,2}")
        private val WORDS = Regex("[\\p{L}\\p{N}]+(?:[.,:]\\d+)*")
        private val MARKS = Regex("\\p{Mn}+")
        private const val LIMITS = "(?:không quá|không dưới|ít nhất|nhiều nhất|tối đa|tối thiểu|dưới|trên|hơn|no more than|no less than|at most|at least|less than|more than|up to|under|below|above|over|before|after|within|trước|sau)"
        private val LIMIT = Regex("(?<![\\p{L}])$LIMITS (?:\\p{L}+ )?\\d", RegexOption.IGNORE_CASE)
        private val NUMBERS = Regex("(?:((?<![\\p{L}])$LIMITS )|(\\p{L}+ ))?((?<![\\p{L}\\p{N}])\\d+(?:[.,:]\\d+)*)((?: ?(?!(?:at|in|on|for|to|of|and|from|with|trên|ở|tại|cho|từ|lúc|đến|tới|và|dưới|ngày (?:mai|kia)|hôm|under|below|over|above|before|after|within|up|no|less|more|trước|sau|không|tối|hơn|trên|mai|today|tonight|tomorrow|next|this)(?![\\p{L}]))\\p{L}+(?: (?:sáng|trưa|chiều|tối|đêm)(?![\\p{L}]))?)?)", RegexOption.IGNORE_CASE)
        /** Says when, and a page shows the time without it. */
        private val AT = Regex("^(?:at|on|by|lúc|vào) ", RegexOption.IGNORE_CASE)
        /** What the user doesn't want, up to the end of that part. "Không quá" is a limit. */
        private val NOT = Regex("(?<![\\p{L}])(?:đừng|không(?! quá| dưới| làm phiền)|chưa|don['’]?t|do not(?! disturb)|never|(?<!do )not|without|except|trừ)(?![\\p{L}])[^,.;]*", RegexOption.IGNORE_CASE)
        private val ON = Regex("(?<![\\p{L}])(?:(?:turn|switch) (?:[\\p{L}\\p{N}-]+ ){0,4}on|enable|bật)(?![\\p{L}])", RegexOption.IGNORE_CASE)
        private val OFF = Regex("(?<![\\p{L}])(?:(?:turn|switch) (?:[\\p{L}\\p{N}-]+ ){0,4}off|disable|tắt)(?![\\p{L}])", RegexOption.IGNORE_CASE)
    }
}
