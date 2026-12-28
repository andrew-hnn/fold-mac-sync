package io.github.andrewhnn.agent

import java.text.Normalizer
import kotlin.math.min

/** A simple command that needs no model. */
sealed interface Command {
    data class OpenApp(val label: String) : Command
    data class Timer(val seconds: Int) : Command
    /** [tomorrow] is true when the user said so; without it the next occurrence is meant. */
    data class Alarm(val hour: Int, val minute: Int, val tomorrow: Boolean = false) : Command
    data class Call(val name: String) : Command
    data class Flashlight(val on: Boolean) : Command
    /** Turns a setting [on] or off, or only says how it is when [on] is null. */
    data class Set(val switch: Switch, val on: Boolean?) : Command
}

/**
 * Matches common Vietnamese and English commands with fixed patterns. A command must match as a whole: anything left over
 * returns null, so longer requests go on to Gemma or Gemini instead of being half done.
 */
object Commands {
    fun match(text: String, apps: Collection<String>): Command? {
        val s = normalize(text)
        light(s)?.let { return it }
        switch(s)?.let { return it }
        timer(s)?.let { return it }
        alarm(s)?.let { return it }
        OPEN.matchEntire(s)?.let { m -> app(m.groupValues[1], apps)?.let { return Command.OpenApp(it) } }
        CALL.matchEntire(s)?.let { return Command.Call(it.groupValues[1]) }
        return null
    }

    private val OPEN = Regex("(?:mở|vào|bật|khởi động|open|launch|start|go to)(?: ứng dụng| app| the)? (.+?)(?: app| lên)?")
    // "họ cho" is how the Fold hears "gọi cho". Calls stop at the dialer, so a wrong guess does no harm.
    private val CALL = Regex("(?:gọi điện cho|gọi điện|gọi cho|họ cho|gọi|call|phone|ring) (.+)")

    private const val LIGHT = "(?:đèn pin|đèn flash|(?:the |my )?(?:flashlight|torch))"
    private val LIGHT_ON = Regex("(?:bật|mở|turn on|switch on) $LIGHT|turn $LIGHT on")
    private val LIGHT_OFF = Regex("(?:tắt|turn off|switch off) $LIGHT|turn $LIGHT off")

    private fun light(s: String) = when {
        LIGHT_ON.matches(s) -> Command.Flashlight(true)
        LIGHT_OFF.matches(s) -> Command.Flashlight(false)
        else -> null
    }

    // Switches

    /** The simple command in [text] that sets or reads one setting, for a request that didn't come through [match]. */
    fun setting(text: String): Command.Set? = switch(normalize(text))

    private const val MY = "(?:giúp tôi |giúp mình |giùm )?(?:the |my |phone s )*"
    private const val PLACE = "(?: (?:on|of) (?:my|the|this) phone| (?:trên|của) (?:điện thoại|máy)(?: này| của tôi| của mình)?)?"
    // "Mở" also opens a page, but "mở wifi" is how people turn it on. Verbs and names of both languages go together: "turn on tiết kiệm pin".
    private val SETS = Switch.entries.map { switch ->
        val name = "$MY(?:${switch.words})(?: mode)?"
        Triple(switch,
            either("(?:turn on|switch on|switch to|enable|activate|bật|mở|kích hoạt) $name(?: on| lên)?$PLACE|(?:turn|switch|put) $name on$PLACE|(?:put|set) (?:the |my )?phone (?:in|into|on|to) $name"),
            either("(?:turn off|switch off|disable|deactivate|tắt|ngắt) $name(?: off)?$PLACE|(?:turn|switch) $name off$PLACE"))
    }
    private val STATES = Switch.entries.map { switch ->
        val name = "$MY(?:${switch.words})(?: mode)?"
        switch to either("(?:check (?:if |whether )?)?(?:is )?$name$PLACE(?: is)?(?: currently| still)?(?: turned| switched)? (?:on|off|enabled|disabled|active)$PLACE(?: or (?:not|on|off))?(?: right now| now)?|" +
            "$name$PLACE (?:(?:có )?(?:đang )?(?:được )?(?:bật|tắt|mở|on|off)(?: hay)? (?:không|chưa|tắt|bật)|có (?:bật|tắt|mở|on|off) không)|có (?:đang )?(?:bật|tắt|mở) $name$PLACE (?:không|chưa)")
    }
    /** The [pattern] as it is, or typed without any accents. */
    private fun either(pattern: String) = Regex("(?:$pattern)|(?:${plain(pattern)})")
    /** A state without a question, such as "bluetooth off", is a wish for that state. */
    private val SHORT = Regex("(?!(?:is|check) ).* (on|off)")

    private fun switch(s: String): Command.Set? {
        if (LIGHT_MODE.matches(s)) return Command.Set(Switch.DARK, false)
        for ((switch, on, off) in SETS) if (on.matches(s)) return Command.Set(switch, true) else if (off.matches(s)) return Command.Set(switch, false)
        val asked = STATES.firstOrNull { it.second.matches(s) }?.first ?: return null
        val short = SHORT.matchEntire(s)?.takeIf { " is " !in s && " or " !in s && Regex("$MY(?:${asked.words})(?: mode)? (?:on|off)").matches(s) }
        return Command.Set(asked, short?.let { it.groupValues[1] == "on" })
    }
    /** Whether [text] is only a name and a state, such as "bluetooth off". Typed that is a wish. Spoken, it can be all that is left of a question. */
    fun bare(text: String) = normalize(text).let { s -> BARE.matches(s) && !s.startsWith("is ") }

    /** The command from two halves of a sentence, heard by a recogniser each: [first] with the verb or the question, [second] with the name. */
    fun halves(first: String, second: String): Command.Set? {
        val name = normalize(second).replace(STATE, "")
        if (NAMED.none { it.matches(name) }) return null
        val verb = normalize(first).replace(" it", "")
        return if (VERB.matches(verb)) switch("$verb $name") else if (ASKED.matches(verb)) switch("is $name on") else null
    }

    /** [text] without the names of settings. */
    fun unnamed(text: String) = NAMES.replace(normalize(text), " ")

    /** Whether [text] has a verb that turns something on, one that turns it off, or null for neither or both. */
    fun wish(text: String): Boolean? = normalize(text).let { s -> if (asks(text)) null else (TO_ON.containsMatchIn(s) to TO_OFF.containsMatchIn(s)).let { (on, off) -> if (on == off) null else on } }
    fun asks(text: String) = ASKING.containsMatchIn(normalize(text))

    private val NAMED = Switch.entries.map { either("$MY(?:${it.words})(?: mode)?") }
    private val NAMES = Regex("(?<![\\p{L}])(?:${Switch.entries.joinToString("|") { it.words }})(?: mode)?(?![\\p{L}])")
    private val BARE = Switch.entries.joinToString("|") { it.words }.let { either("$MY(?:$it)(?: mode)? (?:on|off)") }
    // "Ổn" is how a Vietnamese recogniser hears "on".
    private val STATE = Regex(" (?:on|off|ổn|ôn|ốp)$")
    private val VERB = Regex("(?:turn|switch) (?:on|off)|enable|disable|activate|deactivate|bật|mở|kích hoạt|tắt|ngắt")
    private val ASKED = Regex("is(?: on| off)?|check if(?: on| off)?")
    private val TO_ON = Regex("(?<![\\p{L}])(?:(?:turn|switch|put)(?: [\\p{L}]+){0,4} on|enable|activate|bật|mở|kích hoạt)(?![\\p{L}])")
    private val TO_OFF = Regex("(?<![\\p{L}])(?:(?:turn|switch)(?: [\\p{L}]+){0,4} off|disable|deactivate|tắt|ngắt)(?![\\p{L}])")
    private val ASKING = Regex("^(?:is|are|check)(?![\\p{L}])|(?<![\\p{L}])(?:không|chưa)(?: (?:vậy|nhỉ|ta))?$")

    private val LIGHT_MODE = Regex("(?:turn on|switch on|switch to|enable|bật|chuyển sang) $MY(?:light (?:mode|theme)|(?:chế độ|giao diện|nền) sáng)")

    // Timers

    private val TIMER = Regex("(?:(?:đặt|cài|bật|set|start|create) )?(?:1 |a |the )?(?:hẹn giờ|đồng hồ đếm ngược|đếm ngược|timer|countdown)(?: trong| for| of)? (.+)")
    private val TIMER_LAST = Regex("(?:(?:set|start|create) )?(?:a )?(.+) (?:timer|countdown)")
    // "7 giờ" can be a clock time, so only "tiếng" counts as hours in Vietnamese.
    private val PART = Regex("(\\d{1,3}) (tiếng|hours?|phút|minutes?|giây|seconds?)(?: (rưỡi|and a half))?(?: and)?(?: |$)")

    private fun timer(s: String): Command? {
        val said = (TIMER.matchEntire(s) ?: TIMER_LAST.matchEntire(s))?.groupValues?.get(1) ?: return null
        return duration(said)?.let { Command.Timer(it) }
    }

    private fun duration(s: String): Int? {
        if (s == "nửa tiếng" || s == "half an hour" || s == "half 1 hour") return 1800
        var at = 0
        var total = 0
        var lastUnit = Int.MAX_VALUE
        while (at < s.length) {
            val m = PART.matchAt(s, at) ?: return null
            val unit = when (m.groupValues[2].first()) { 't', 'h' -> 3600; 'p', 'm' -> 60; else -> 1 }
            if (unit >= lastUnit) return null
            lastUnit = unit
            total += m.groupValues[1].toInt() * unit + if (m.groupValues[3].isNotEmpty()) unit / 2 else 0
            at = m.range.last + 1
        }
        return total.takeIf { it in 1..86_400 }
    }

    // Alarms

    private const val TIME = "(\\d{1,2})(?: (?:giờ|h|o clock))?(?: (?:(\\d{1,2})(?: phút)?|(rưỡi)))?" +
        "(?: (sáng|trưa|chiều|tối|đêm|am|pm|in the morning|in the afternoon|in the evening|at night|tonight))?" +
        "(?: (mai|ngày mai|tomorrow|tomorrow morning))?"
    private val ALARM = Regex("(?:(?:(?:đặt|cài|bật|set|create) )?(?:1 |an |the |my )?(?:đồng hồ báo thức|báo thức|alarm)" +
        "|đánh thức (?:tôi|mình)(?: dậy)?|gọi (?:tôi|mình) dậy|wake me up)(?: vào lúc| lúc| vào| at| for)? $TIME")
    private val ALARM_LAST = Regex("(?:(?:set|create) )?(?:an? )?$TIME alarm")

    private fun alarm(s: String): Command? {
        val (h, m, half, part, day) = (ALARM.matchEntire(s) ?: ALARM_LAST.matchEntire(s) ?: return null).destructured
        val minute = if (half.isNotEmpty()) 30 else m.ifEmpty { "0" }.toInt()
        val said = h.toInt()
        val hour = when (part.ifEmpty { if (day == "tomorrow morning") "am" else "" }) {
            "" -> said
            "sáng", "am", "in the morning" -> if (said > 12) return null else said % 12
            "trưa" -> if (said in 1..2) said + 12 else said.takeIf { it in 11..14 } ?: return null
            // Midnight, or a time after it, belongs to the next day; other night times are before it.
            "đêm", "at night" -> if (said in 6..11) said + 12 else if (said == 12) 0 else said
            // "12 giờ tối" could be midnight or a slip, so leave it to Gemma.
            "tối", "tonight", "in the evening" -> if (said == 12) return null else if (said < 12) said + 12 else said
            else -> if (said < 12) said + 12 else said
        }
        if (hour > 23 || minute > 59) return null
        return Command.Alarm(hour, minute, tomorrow = day.isNotEmpty())
    }

    // App names

    private val MAKER = Regex("(?i)^(?:google|samsung|microsoft) ")

    /** The one installed app the user can mean, or null when none or several fit. "Google Maps" also finds "Maps". */
    fun app(said: String, apps: Collection<String>): String? =
        named(said, apps) ?: said.replace(MAKER, "").takeIf { it != said }?.let { short -> apps.distinct().filter { key(it) == key(short) }.singleOrNull() }

    private fun named(said: String, apps: Collection<String>): String? {
        val key = key(said).ifEmpty { return null }
        val labels = apps.distinct()
        labels.filter { key(it) == key }.let { if (it.isNotEmpty()) return it.singleOrNull() }
        // "Chrome" for "Google Chrome".
        labels.filter { l -> words(l).let { w -> w.indices.any { i -> w.drop(i).joinToString("").startsWith(key) } } && key.length >= 4 }
            .let { if (it.isNotEmpty()) return it.singleOrNull() }
        val allowed = if (key.length >= 8) 2 else if (key.length >= 5) 1 else return null
        return labels.filter { distance(key(it), key) <= allowed }.singleOrNull()
    }

    private fun plain(s: String) = Normalizer.normalize(s.lowercase(), Normalizer.Form.NFD).replace(Regex("\\p{M}"), "").replace('đ', 'd')
    private fun words(s: String) = plain(s).split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }
    private fun key(s: String) = words(s).joinToString("")

    private fun distance(a: String, b: String): Int {
        var prev = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            val cur = IntArray(b.length + 1)
            cur[0] = i
            for (j in 1..b.length) cur[j] = min(min(cur[j - 1], prev[j]) + 1, prev[j - 1] + if (a[i - 1] == b[j - 1]) 0 else 1)
            prev = cur
        }
        return prev[b.length]
    }

    // Text clean-up

    private val POLITE_START = Regex("(?:hey|ok|okay|agent|ơi|please|can you|could you|hãy|làm ơn|giúp tôi|giúp mình|giúp|bạn) ")
    private val POLITE_END = Regex(" (?:please|for me|nhé|nha|đi|với|ạ|giúp tôi|giúp mình|cho tôi|cho mình)$")

    /** Lower case, no punctuation or polite words, and numbers as digits. */
    internal fun normalize(text: String): String {
        var s = Normalizer.normalize(text, Normalizer.Form.NFC).lowercase()
            .replace(Regex("(\\d{1,2})(?:[:h]|g(?=\\d))(\\d{2})"), "$1 h $2")
            .replace(Regex("(\\d)([ap])\\.?m\\b"), "$1 $2m")
            .replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()
            .replace(Regex("(?<= )([ap]) m(?= |$)"), "$1m")
        while (true) {
            val m = POLITE_START.matchAt(s, 0) ?: break
            s = s.substring(m.range.last + 1)
        }
        while (true) {
            val m = POLITE_END.find(s) ?: break
            s = s.substring(0, m.range.first)
        }
        return digits(s).replace(Regex("(^| )an? (?=(?:hour|minute|second)(?: |$))"), "$11 ")
    }

    private val UNITS = mapOf(
        "một" to 1, "mốt" to 1, "hai" to 2, "ba" to 3, "bốn" to 4, "tư" to 4, "năm" to 5, "lăm" to 5, "sáu" to 6, "bảy" to 7, "bẩy" to 7, "tám" to 8, "chín" to 9,
        "one" to 1, "two" to 2, "three" to 3, "four" to 4, "five" to 5, "six" to 6, "seven" to 7, "eight" to 8, "nine" to 9,
    )
    private val TENS = mapOf("mười" to 10, "twenty" to 20, "thirty" to 30, "forty" to 40, "fifty" to 50, "sixty" to 60, "ninety" to 90)
    private val TEENS = mapOf("ten" to 10, "eleven" to 11, "twelve" to 12, "thirteen" to 13, "fourteen" to 14, "fifteen" to 15,
        "sixteen" to 16, "seventeen" to 17, "eighteen" to 18, "nineteen" to 19)

    private fun digits(s: String): String {
        val out = mutableListOf<String>()
        var tens = false // the last word was a round ten that a unit can follow
        var unit = false // the last word was a unit that "mươi" can multiply
        for (w in s.split(" ")) {
            val u = UNITS[w]
            when {
                w == "mươi" && unit -> { out[out.lastIndex] = (out.last().toInt() * 10).toString(); tens = true; unit = false }
                u != null && tens -> { out[out.lastIndex] = (out.last().toInt() + u).toString(); tens = false; unit = false }
                u != null -> { out += u.toString(); tens = false; unit = true }
                w in TENS -> { out += TENS.getValue(w).toString(); tens = true; unit = false }
                w in TEENS -> { out += TEENS.getValue(w).toString(); tens = false; unit = false }
                else -> { out += w; tens = false; unit = false }
            }
        }
        return out.joinToString(" ")
    }
}
