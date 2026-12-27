package io.github.andrewhnn.agent

import io.github.andrewhnn.agent.glance.Glance
import io.github.andrewhnn.agent.task.Event
import java.time.LocalDateTime
import org.junit.Assert.assertEquals
import org.junit.Test

class GlanceTest {
    // A Monday.
    private fun at(day: Int, hour: Int, minute: Int = 0) = LocalDateTime.of(2026, 12, day, hour, minute)
    private fun event(title: String, start: LocalDateTime, place: String = "") = Event(title, start, start.plusHours(2), place = place)
    private val class1 = event("Lớp IELTS 7", at(28, 14, 30), "Room 4")
    private val call = event("Call with An", at(29, 9), "https://meet.example/x")
    private fun say(now: LocalDateTime, names: Boolean = false, short: Boolean = false, events: List<Event> = listOf(call, class1)) = Glance.of(events, now, names, short).let { "${it.what} | ${it.time}" }

    @Test fun saysTheKindUnlessNamesAreOn() {
        assertEquals("Class | 14:30", say(at(28, 8)))
        assertEquals("Lớp IELTS 7 | 14:30 · Room 4", say(at(28, 8), names = true))
        assertEquals("Lớp IELTS 7 | 14:30", say(at(28, 8), names = true, short = true))
        assertEquals("Event | 14:30", say(at(28, 8), events = listOf(event("Dentist", at(28, 14, 30)))))
        // A link is not a place.
        assertEquals("Call with An | Tue 09:00", say(at(28, 20), names = true))
    }

    @Test fun goesOnTenMinutesAfterTheStart() {
        assertEquals("Class | 14:30", say(at(28, 14, 39)))
        assertEquals("Meeting | Tue 09:00", say(at(28, 14, 40)))
        assertEquals(at(28, 14, 40), Glance.of(listOf(class1, call), at(28, 8), false, false).until)
        // At midnight "Tue" goes away.
        assertEquals(at(29, 0), Glance.of(listOf(call), at(28, 20), false, false).until)
        assertEquals("Meeting | 09:00", say(at(29, 0)))
    }

    @Test fun saysSoWhenNothingComes() {
        val birthday = Event("Birthday", at(28, 0), at(29, 0), allDay = true)
        assertEquals("Nothing planned | until Wed", say(at(28, 8), events = listOf(birthday)))
        assertEquals("Free | until Wed", say(at(28, 8), short = true, events = emptyList()))
        // An event without a length still ends.
        val moment = Event("Bus", at(28, 9), at(28, 9))
        assertEquals("Event | 09:00", say(at(28, 9), events = listOf(moment)))
        assertEquals("Nothing planned | until Wed", say(at(28, 9, 1), events = listOf(moment)))
    }
}
