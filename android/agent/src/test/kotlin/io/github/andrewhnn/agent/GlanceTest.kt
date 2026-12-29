package io.github.andrewhnn.agent

import io.github.andrewhnn.agent.glance.Glance
import io.github.andrewhnn.agent.task.Event
import java.time.LocalDateTime
import org.junit.Assert.assertEquals
import org.junit.Test

class GlanceTest {
    // The 28th is a Monday.
    private fun at(day: Int, hour: Int, minute: Int = 0) = LocalDateTime.of(2026, 12, day, hour, minute)
    private fun event(title: String, start: LocalDateTime, place: String = "") = Event(title, start, start.plusHours(2), place = place)
    private val lesson = event("Lớp IELTS 7", at(28, 14, 30), "Room 4")
    private val call = event("Call with An", at(29, 9), "https://meet.example/x")
    private fun say(now: LocalDateTime, vararg events: Event, names: Boolean = false, short: Boolean = false) = Glance.of(events.toList(), now, names, short).let { "${it.what} | ${it.time}" }

    @Test fun saysTheKindUnlessNamesAreOn() {
        assertEquals("Class | 14:30", say(at(28, 8), call, lesson))
        assertEquals("Lớp IELTS 7 | 14:30 · Room 4", say(at(28, 8), lesson, names = true))
        assertEquals("Lớp IELTS 7 | 14:30", say(at(28, 8), lesson, names = true, short = true))
    }

    @Test fun neverShowsALink() {
        assertEquals("Call with An | Tue 09:00", say(at(28, 20), call, names = true))
        for (link in listOf("zoom.us/j/123?pwd=abc", "meet.google.com/abc-defg-hij", "Online, www.example.com")) assertEquals("Review | 14:30", say(at(28, 8), event("Review", at(28, 14, 30), link), names = true))
        assertEquals("Review | 14:30", say(at(28, 8), event("Review https://meet.example/x", at(28, 14, 30)), names = true))
        assertEquals("Event | 14:30", say(at(28, 8), event("zoom.us/j/123", at(28, 14, 30)), names = true))
        // A room is not a link.
        assertEquals("Review | 14:30 · B.204/1", say(at(28, 8), event("Review", at(28, 14, 30), "B.204/1"), names = true))
    }

    @Test fun knowsTheKind() {
        for (title in listOf("Lớp IELTS 7", "Học Toán", "Hoc Toan", "Dạy lớp 5A", "Physics lecture", "1:1 lesson")) assertEquals(title, "Class", Glance.kind(title))
        for (title in listOf("Họp phụ huynh lớp 5A", "Họp lớp", "Phỏng vấn Google", "Call with An", "Team meeting", "1:1 An")) assertEquals(title, "Meeting", Glance.kind(title))
        for (title in listOf("Dentist", "", "Khám ở BV Đại học Y", "Hội thảo khoa học", "Nộp học phí", "Sinh nhật bạn học")) assertEquals(title, "Event", Glance.kind(title))
    }

    @Test fun goesOnTenMinutesAfterTheStart() {
        val later = event("Lunch", at(28, 17))
        assertEquals("Class | 14:30", say(at(28, 14, 39), lesson, later))
        assertEquals("Event | 17:00", say(at(28, 14, 40), lesson, later))
        assertEquals(at(28, 14, 40), Glance.of(listOf(lesson, call), at(28, 8), false, false).until)
        // An event without a length still ends.
        val moment = Event("Bus", at(28, 9), at(28, 9))
        assertEquals("Event | 09:00", say(at(28, 9), moment))
        assertEquals("Nothing planned | next 7 days", say(at(28, 9, 1), moment))
    }

    @Test fun isNotFreeDuringAnEvent() {
        val exam = Event("Exam", at(28, 13), at(28, 16))
        assertEquals("Event | until 16:00", say(at(28, 13, 15), exam))
        assertEquals("Event | until 16:00", say(at(28, 13, 15), exam, call))
        assertEquals(at(28, 16), Glance.of(listOf(exam, call), at(28, 13, 15), false, false).until)
        assertEquals("Meeting | Tue 09:00", say(at(28, 16), exam, call))
        // One that goes on for days doesn't hide the next event.
        val trip = Event("Conference", at(28, 9), at(30, 17))
        assertEquals("Meeting | Tue 09:00", say(at(28, 13), trip, call))
        assertEquals("Event | until Wed 17:00", say(at(29, 13), trip))
    }

    @Test fun looksAWeekAhead() {
        assertEquals("Meeting | 09:00", say(at(29, 0), call))
        assertEquals(at(29, 0), Glance.of(listOf(call), at(28, 20), false, false).until)
        assertEquals("Class | Thu 08:00", say(at(28, 18), event("Class", at(31, 8))))
        assertEquals("Nothing planned | next 7 days", say(at(28, 8)))
        assertEquals("Free | 7 days", say(at(28, 8), short = true))
    }

    @Test fun showsAWholeDayWhenNothingHasATime() {
        val due = Event("Hạn nộp đồ án", at(28, 0), at(29, 0), allDay = true)
        assertEquals("Event | Mon, all day", say(at(28, 8), due))
        assertEquals("Meeting | Tue 09:00", say(at(28, 8), due, call))
        assertEquals("Nothing planned | next 7 days", say(at(29, 0), due))
        // The second day of a trip.
        assertEquals("Trip | Tue, all day", say(at(29, 8), Event("Trip", at(28, 0), at(30, 0), allDay = true), names = true))
    }

    @Test fun leavesOutWhatWasCancelled() {
        for (title in listOf("Canceled: Lecture", "Cancelled: Lecture", "[Canceled] Lecture", "Đã hủy: Lớp Toán", "Đã huỷ: Lớp Toán")) assertEquals(title, "Meeting | Tue 09:00", say(at(28, 8), event(title, at(28, 14)), call))
    }
}
