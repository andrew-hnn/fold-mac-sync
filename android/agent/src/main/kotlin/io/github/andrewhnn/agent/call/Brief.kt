package io.github.andrewhnn.agent.call

import io.github.andrewhnn.agent.recall.Clue
import io.github.andrewhnn.agent.recall.Moment
import io.github.andrewhnn.agent.recall.Private
import io.github.andrewhnn.agent.recall.plain
import io.github.andrewhnn.agent.task.Event
import java.text.Normalizer
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

/** Who a number belongs to in the user's contacts. All empty when nobody has it, or when several people share it ([shared]). */
data class Person(val name: String = "", val company: String = "", val note: String = "", val emails: Set<String> = emptySet(), val shared: Boolean = false)

/** An earlier call with the same number. */
data class PastCall(val time: Long, val kind: Kind, val seconds: Long) { enum class Kind { IN, OUT, MISSED, OTHER } }

/** One thing worth knowing during a call, and [from] where Agent has it. */
data class Fact(val kind: Kind, val text: String, val from: String) { enum class Kind { NOTE, EVENT, PAGE, CALL } }

/**
 * A phone number, found however it is written. Numbers without a country code are Vietnamese ones here, so a foreign one with the same last
 * digits is another number.
 */
class Number private constructor(private val digits: String, private val kind: Kind) {
    /** [HOME]: a Vietnamese one, [digits] without the 0 or the 84. [HOTLINE]: 1900 and the like, which has no such thing. [ABROAD]: with its country code. */
    private enum class Kind { HOME, HOTLINE, ABROAD }

    private val america = kind == Kind.ABROAD && digits.length == 11 && digits[0] == '1'
    private val written = Regex("(?<![\\d.,])" + when {
        kind == Kind.HOME -> "\\(?(?:\\+?84$GAP(?:0$GAP)?|0)" + loose(digits)
        america -> "\\(?(?:\\+?1$GAP)?" + loose(digits.drop(1))
        else -> "\\(?\\+?" + loose(digits)
    } + "(?!\\d)")

    private fun loose(s: String) = s.toList().joinToString(GAP)

    /** Whether [line] has this number, however it is grouped. */
    fun on(line: String) = written.containsMatchIn(line)
    fun cut(line: String) = line.replace(written, " ")

    /** The ways it is usually written, as the words that the memory can search for. */
    fun words(): List<String> {
        fun String.cut(vararg sizes: Int): List<String> { var at = 0; return if (sizes.sum() != length) emptyList() else listOf(sizes.joinToString(" ") { n -> substring(at, at + n).also { at += n } }) }
        return when {
            kind == Kind.HOTLINE -> listOf(digits) + digits.cut(4, 4) + digits.cut(4, 2, 2) + digits.cut(4, 3, 3) + digits.cut(4, 2, 2, 2) + digits.cut(4, 6)
            kind == Kind.HOME -> "0$digits".let { listOf(it) + it.cut(4, 3, 3) + it.cut(3, 3, 4) + it.cut(3, 4, 3) + it.cut(4, 2, 2, 2) + it.cut(4, 6) + it.cut(3, 4, 4) + it.cut(4, 3, 4) + it.cut(3, 8) } +
                "84$digits" + (listOf(digits) + digits.cut(3, 3, 3) + digits.cut(2, 3, 4) + digits.cut(2, 3, 2, 2) + digits.cut(2, 4, 4) + digits.cut(3, 3, 4)).map { "84 $it" }
            america -> digits.drop(1).let { n -> (listOf(n) + n.cut(3, 3, 4)).flatMap { listOf(it, "1 $it") } + digits }
            else -> listOf(digits) + (1..3).flatMap { c -> digits.drop(c).let { n -> listOf(n) + n.cut(4, 6) + n.cut(4, 3, 3) + n.cut(3, 3, 3) + n.cut(2, 4, 4) + n.cut(4, 4) }.map { "${digits.take(c)} $it" } }
        }.distinct()
    }

    companion object {
        private const val GAP = "[ .()-]{0,2}"
        /** Null for a hidden number, and for short ones such as 113, which stand on many pages for other reasons. */
        fun of(said: String?): Number? {
            val digits = said?.filter { it in '0'..'9' }?.takeIf { it.length in 7..15 } ?: return null
            val code = said.trim().startsWith("+") || digits.startsWith("00")
            val all = if (digits.startsWith("00")) digits.drop(2) else digits
            return when {
                code && !all.startsWith("84") -> Number(all, Kind.ABROAD)
                code || all.startsWith("84") && all.length >= 11 -> Number(all.drop(2).removePrefix("0"), Kind.HOME)
                all.startsWith("0") -> Number(all.drop(1), Kind.HOME)
                else -> Number(all, Kind.HOTLINE)
            }
        }
    }
}

/** What Agent shows about the other side of a call. Plain code picks it, no model runs, and nothing of it leaves the phone. */
object Brief {
    const val MOST = 4
    /** The phone's own call list and contacts show the number too, and say nothing new. */
    private val PHONE = Regex("dialer|contacts|incallui|telecom|phone$|truecaller")
    /** Apps where a page with somebody's name at the top is a chat with them. */
    private val CHATS = Regex("zalo|messenger|facebook orca|telegram|whatsapp|viber|messaging|messages|instagram|signal|discord|teams|slack|skype|kakao|naver line|chat|dynamite")
    private val STATUS = Regex("^(?:seen|sent|delivered|received|read|online|active|typing|you|reply|like|hôm nay|hôm qua|today|yesterday|đã xem|đã gửi|đã nhận|vừa truy cập|truy cập|đang hoạt động|hoạt động|message|type a|aa$|nhập tin|tin nhắn|gửi tin)", RegexOption.IGNORE_CASE)

    /**
     * [events] are those to come, and whether one of the person's addresses is invited. [pages] are earlier pages that may be about them, the newest first.
     * An empty list means that no card comes: one that says nothing new on each call would only be in the way.
     */
    fun facts(person: Person, number: Number, events: List<Pair<Event, Boolean>>, calls: List<PastCall>, pages: List<Moment>, now: Long, zone: ZoneId = ZoneId.systemDefault()): List<Fact> {
        val time = LocalDateTime.ofInstant(Instant.ofEpochMilli(now), zone)
        val note = Private.clean(person.note.lines().map { it.trim() }.filter { it.isNotEmpty() }).joinToString(" · ")
        val notes = if (note.isEmpty()) emptyList() else listOf(Fact(Fact.Kind.NOTE, note.take(LONGEST), "Your note in Contacts"))
        val coming = events.filter { (e, guest) -> e.end > time && (guest || names(person.name, e.title)) }.sortedBy { it.first.start }.take(2).map { Fact(Fact.Kind.EVENT, it.first.line(), "Your calendar") }
        val seen = pages(person, number, pages, now, zone)
        val missed = missed(calls, now, zone)
        val facts = notes + coming + seen
        if (facts.isEmpty() && missed == null) return emptyList()
        val call = missed ?: calls.filter { it.seconds > 0 && it.kind != PastCall.Kind.MISSED }.maxByOrNull { it.time }?.let { "You last spoke ${ago(it.time, now, zone)}, for ${length(it.seconds)}" }
        return facts.take(if (call == null) MOST else MOST - 1) + listOfNotNull(call?.let { Fact(Fact.Kind.CALL, it, "Your call history") })
    }

    /**
     * Whether [title] names this person. With accents and capitals, as it is written. "Mai Anh" isn't Mai. A single name is often a word as well
     * ("Mai họp" is tomorrow, "miền Nam" is the south), so it only counts after one such as "gặp" or "with".
     */
    fun names(name: String, title: String): Boolean {
        val who = tidy(name)
        if (who.count(Char::isLetter) < 2) return false
        return Regex("${if (' ' in who) "" else WITH}(?<![\\p{L}\\p{N}])${Regex.escape(who)}(?![\\p{L}\\p{N}]| \\p{Lu})").containsMatchIn(tidy(title))
    }

    private const val WITH = "(?<![\\p{L}\\p{N}])(?i:với|gặp|gọi|đón|cùng|with|meet|meeting|see|call)(?-i) "
    private fun tidy(s: String) = Normalizer.normalize(s, Normalizer.Form.NFC).trim().replace(Regex("\\s+"), " ")

    private fun pages(person: Person, number: Number, pages: List<Moment>, now: Long, zone: ZoneId): List<Fact> {
        val who = plain(person.name)
        val found = mutableListOf<Fact>()
        val apps = mutableSetOf<String>()
        for (page in pages.filter { it.time <= now && !PHONE.containsMatchIn(it.app) }.sortedByDescending { it.time }) {
            val text = when {
                who.isNotEmpty() && tidy(page.title).equals(tidy(person.name), ignoreCase = true) && CHATS.containsMatchIn(plain("${page.app} ${page.label}")) -> chat(page, who)
                page.lines.any(number::on) -> beside(page, number)
                // A single name can be anybody's.
                ' ' in who && who.length >= 7 -> dated(page, person.name, now, zone)
                else -> null
            } ?: continue
            // One from each app: the newest says enough.
            if (apps.add(page.label)) found += Fact(Fact.Kind.PAGE, text.take(LONGEST), "${if (page.picture != null) "Your screenshot" else page.label}, ${ago(page.time, now, zone)}")
            if (found.size == 2) break
        }
        return found
    }

    /** The last thing said in a chat with them. */
    private fun chat(page: Moment, who: String) = page.lines.lastOrNull { l -> l.count(Char::isLetter) >= 5 && ' ' in l.trim() && plain(l) != who && !STATUS.containsMatchIn(l.trim()) }

    /** What stands with the number: a driver's name, a parcel, a shop. */
    private fun beside(page: Moment, number: Number): String? {
        fun says(s: String) = s.count(Char::isLetter) >= 4
        val at = page.lines.indexOfFirst(number::on)
        val own = number.cut(page.lines[at]).trim(' ', '|', ':', '-', ',', '.')
        // In a list, the line above can belong to somebody else.
        val near = if (page.lines.count { l -> ANY.containsMatchIn(l) } > 1) null else listOf(at - 1, at + 1, at - 2).mapNotNull(page.lines::getOrNull).firstOrNull { says(it) && !number.on(it) }
        val title = page.title.takeIf { says(it) && !number.on(it) && it != near }
        return listOfNotNull(title, own.takeIf(::says) ?: near).distinct().joinToString(" · ").ifEmpty { null }
    }

    /** A line with their full name that has a day to come beside it. */
    private fun dated(page: Moment, name: String, now: Long, zone: ZoneId): String? {
        fun day(t: Long): LocalDate = Instant.ofEpochMilli(t).atZone(zone).toLocalDate()
        for (i in page.lines.indices.filter { names(name, page.lines[it]) }) for (j in listOf(i, i + 1, i - 1)) {
            if (j !in page.lines.indices) continue
            val clue = Clue.at(page.lines, j).firstOrNull { it.kind == Clue.Kind.WHEN } ?: continue
            if (Clue.day(clue.text, day(page.time))?.isBefore(day(now)) != false) continue
            return if (i == j) page.lines[i] else "${page.lines[minOf(i, j)]} · ${page.lines[maxOf(i, j)]}"
        }
        return null
    }

    /** Calls of the last day that the user missed and hasn't answered since. */
    private fun missed(calls: List<PastCall>, now: Long, zone: ZoneId): String? {
        val since = calls.filter { it.seconds > 0 && it.kind != PastCall.Kind.MISSED }.maxOfOrNull { it.time } ?: 0
        val missed = calls.filter { it.kind == PastCall.Kind.MISSED && it.time > since && now - it.time in 0..DAY_MS }
        if (missed.isEmpty()) return null
        val last = ago(missed.maxOf { it.time }, now, zone)
        return if (missed.size == 1) "You missed a call from this number $last" else "You missed ${missed.size} calls from this number, the last $last"
    }

    private fun length(seconds: Long) = if (seconds < 60) "less than a minute" else (seconds / 60).let { if (it == 1L) "1 minute" else "$it minutes" }

    fun ago(time: Long, now: Long, zone: ZoneId): String {
        fun day(t: Long) = Instant.ofEpochMilli(t).atZone(zone).toLocalDate().toEpochDay()
        val minutes = (now - time).coerceAtLeast(0) / 60_000
        val days = day(now) - day(time)
        return when {
            minutes < 1 -> "just now"
            minutes < 60 -> if (minutes == 1L) "1 minute ago" else "$minutes minutes ago"
            days <= 0 || minutes < 360 -> (minutes / 60).let { if (it == 1L) "1 hour ago" else "$it hours ago" }
            days == 1L -> "yesterday"
            days < 60 -> "$days days ago"
            else -> "${days / 30} months ago"
        }
    }

    private val ANY = Regex("(?<!\\d)\\+?\\d(?:[ .()-]{0,2}\\d){7,13}(?!\\d)")
    private const val LONGEST = 200
    private const val DAY_MS = 86_400_000L
}

/**
 * Follows the phone's call state. Android reports each change once without the number and once with it, and after a second call rang during the
 * first one it doesn't say which of them goes on.
 */
class Calls {
    enum class State { IDLE, RINGING, TALKING }
    var talking = false
        private set
    private var second = false
    private var unsure = false
    /** The number that the card is about, or that the user closed it for. */
    private var about: String? = null

    /** [Show] a card about this number, [Close] it, or [Keep] things as they are. */
    sealed interface Do { data class Show(val number: String) : Do; data object Close : Do; data object Keep : Do }

    /** [onCall]: the phone's sound says that a call is going on, which helps when Agent was started only now. */
    fun on(state: State, number: String?, onCall: Boolean = false): Do = when (state) {
        State.IDLE -> { talking = false; second = false; unsure = false; about = null; Do.Close }
        State.RINGING -> {
            if (talking || onCall) { talking = true; second = true }
            // What stands there is about the first caller. The second one can hide the number.
            if (second && number.isNullOrEmpty()) { about = null; Do.Close } else show(number)
        }
        State.TALKING -> {
            talking = true
            if (second) { second = false; unsure = true; about = null; Do.Close } else if (unsure) Do.Keep else show(number)
        }
    }

    private fun show(number: String?): Do = if (number.isNullOrEmpty() || number == about) Do.Keep else { about = number; Do.Show(number) }
}
