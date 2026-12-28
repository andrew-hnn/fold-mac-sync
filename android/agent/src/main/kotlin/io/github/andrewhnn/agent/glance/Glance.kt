package io.github.andrewhnn.agent.glance

import io.github.andrewhnn.agent.task.Event
import java.text.Normalizer
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * What the lock screen says about the user's next event. The always-on display can keep an old picture for a while, so the words say when
 * something starts, not in how many minutes, and name the day instead of "tomorrow".
 */
data class Glance(val what: String, val time: String, val event: Event?, /** When it has to be written again. */ val until: LocalDateTime) {
    companion object {
        /** How many days it looks at, with today. No more than a week, so that the name of a day means only one. */
        const val DAYS = 7L
        /** Someone who is a little late still wants to see where to go. */
        private const val LATE = 10L

        /** [events] are those of the next [DAYS] days. Without [names], it only says what kind of event it is, because anyone can read a lock screen. */
        fun of(events: List<Event>, now: LocalDateTime, names: Boolean, short: Boolean): Glance {
            val today = now.toLocalDate()
            // Another day comes into view, and today's events need no day.
            val midnight = today.plusDays(1).atStartOfDay()
            val open = events.filter { !CANCELLED.containsMatchIn(norm(it.title)) }
            val timed = open.filter { !it.allDay }
            val next = timed.filter { gone(it) > now }.minByOrNull { it.start }
            val running = timed.filter { it.start <= now && it.end > now }.minByOrNull { it.end }

            fun what(e: Event) = if (names) e.title.replace(LINK, " ").trim().ifEmpty { kind(e.title) } else kind(e.title)
            fun at(time: LocalDateTime) = (if (time.toLocalDate() == today) "" else DAY.format(time) + " ") + TIME.format(time)
            fun starts(e: Event): Glance {
                val place = e.place.lineSequence().first().trim().takeIf { names && !short && it.isNotEmpty() && !LINK.containsMatchIn(it) }
                return Glance(what(e), listOfNotNull(at(e.start), place).joinToString(" · "), e, minOf(gone(e), midnight))
            }
            fun runs(e: Event) = Glance(what(e), "until ${at(e.end)}", e, minOf(e.end, midnight))

            // Someone who sits in an exam isn't free, whatever tomorrow brings.
            if (next != null && next.start.toLocalDate() <= today) return starts(next)
            if (running != null && running.end <= midnight) return runs(running)
            if (next != null) return starts(next)
            if (running != null) return runs(running)
            open.filter { it.allDay && it.end.toLocalDate() > today }.minByOrNull { it.start }?.let {
                return Glance(what(it), "${DAY.format(maxOf(it.start.toLocalDate(), today))}, all day", it, midnight)
            }
            return if (short) Glance("Free", "$DAYS days", null, midnight) else Glance("Nothing planned", "next $DAYS days", null, midnight)
        }

        private fun gone(e: Event) = minOf(e.start.plusMinutes(LATE), maxOf(e.end, e.start.plusMinutes(1)))

        fun kind(title: String): String = norm(title).replace(NO_CLASS, " ").let {
            when {
                MEETING.containsMatchIn(it) -> "Meeting"
                CLASS.containsMatchIn(it) -> "Class"
                CALL.containsMatchIn(it) -> "Meeting"
                else -> "Event"
            }
        }

        private fun norm(s: String) = Normalizer.normalize(s, Normalizer.Form.NFC).lowercase()
        private fun words(any: String) = Regex("(?<![\\p{L}\\p{N}])(?:$any)(?![\\p{L}\\p{N}])")
        /** "Họp lớp" is a meeting, and a "1:1 lesson" is a class. */
        private val MEETING = words("meeting|interview|họp|phỏng vấn")
        private val CLASS = words("class|classes|lesson|lecture|tutorial|seminar|lớp|học|tiết|môn|dạy|lop|hoc")
        private val CALL = words("call|sync|1:1|cuộc gọi|gặp")
        /** A university, a fee or a classmate is not a class. */
        private val NO_CLASS = words("(?:đại|dai|khoa|bạn|ban|trường|truong) (?:học|hoc)|(?:học|hoc) (?:phí|phi|bổng|bong)")
        private val CANCELLED = Regex("^\\W*(?:cancell?ed|đã h[uủ][yỷ]|đã hoãn)\\s*[:\\])-]")
        /** Whoever reads a link to a call could join it. Links often come without "https". */
        private val LINK = Regex("(?i)(?:\\w+://|www\\.)\\S*|(?<!\\S)[\\w-]+(?:\\.[\\w-]+)*\\.[a-z]{2,}/\\S*")
        private val DAY = DateTimeFormatter.ofPattern("EEE", Locale.ENGLISH)
        private val TIME = DateTimeFormatter.ofPattern("HH:mm")
    }
}
