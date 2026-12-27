package io.github.andrewhnn.agent.glance

import io.github.andrewhnn.agent.task.Event
import java.text.Normalizer
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * What the lock screen says about the user's next event. The words stay true when nobody updates them, because the always-on display can
 * keep an old picture for hours. So it says when something starts, not in how many minutes, and names the day instead of "tomorrow".
 */
data class Glance(val what: String, val time: String, val event: Event?, /** When it has to be written again. */ val until: LocalDateTime) {
    companion object {
        /** Someone who is a little late still wants to see where to go. */
        private const val LATE = 10L

        /** [events] are those of today and tomorrow. Without [names], it only says what kind of event it is, because anyone can read a lock screen. */
        fun of(events: List<Event>, now: LocalDateTime, names: Boolean, short: Boolean): Glance {
            val next = events.filter { !it.allDay && gone(it) > now }.minByOrNull { it.start }
            // Tomorrow, one more day comes into view.
            val midnight = now.toLocalDate().plusDays(1).atStartOfDay()
            if (next == null) return Glance(if (short) "Free" else "Nothing planned", "until ${WEEKDAY.format(now.plusDays(2))}", null, midnight)
            val what = if (names) next.title.ifBlank { "Event" } else kind(next.title)
            val time = (if (next.start.toLocalDate() == now.toLocalDate()) "" else WEEKDAY.format(next.start) + " ") + TIME.format(next.start)
            val place = next.place.lineSequence().first().trim().takeIf { names && !short && it.isNotEmpty() && "://" !in it }
            return Glance(what, listOfNotNull(time, place).joinToString(" · "), next, minOf(gone(next), midnight))
        }

        private fun gone(e: Event) = minOf(e.start.plusMinutes(LATE), maxOf(e.end, e.start.plusMinutes(1)))

        fun kind(title: String): String = Normalizer.normalize(title, Normalizer.Form.NFC).lowercase().let {
            when {
                CLASS.containsMatchIn(it) -> "Class"
                MEETING.containsMatchIn(it) -> "Meeting"
                else -> "Event"
            }
        }

        private fun words(any: String) = Regex("(?<![\\p{L}\\p{N}])(?:$any)(?![\\p{L}\\p{N}])")
        private val CLASS = words("class|classes|lesson|lecture|tutorial|seminar|lớp|buổi học|tiết học|môn|học|dạy")
        private val MEETING = words("meeting|call|sync|interview|1:1|họp|cuộc gọi|phỏng vấn|gặp")
        private val WEEKDAY = DateTimeFormatter.ofPattern("EEE", Locale.ENGLISH)
        private val TIME = DateTimeFormatter.ofPattern("HH:mm")
    }
}
