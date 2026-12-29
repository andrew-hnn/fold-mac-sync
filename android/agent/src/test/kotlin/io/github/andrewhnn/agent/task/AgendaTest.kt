package io.github.andrewhnn.agent.task

import java.time.LocalDate
import java.time.LocalDateTime
import org.junit.Assert.assertEquals
import org.junit.Test

class AgendaTest {
    // A Friday.
    private val now = LocalDateTime.of(2026, 12, 25, 13, 0)
    private fun event(title: String, day: Int, hour: Int, place: String = "") = LocalDateTime.of(2026, 12, day, hour, 0).let { Event(title, it, it.plusHours(1), place = place) }
    private val never = Ask { _, _, _ -> error("no question needed") }
    private fun days(goal: String) = Agenda.days(goal, now.toLocalDate()).let { listOf(it.first, it.last).map { d -> d.toString().drop(5) } }

    @Test fun knowsAQuestionForTheCalendar() {
        for (goal in listOf("What's on my calendar today?", "Lịch hôm nay của tôi có gì", "When is my next meeting?", "When is my dentist appointment", "Am I free tomorrow?", "Mai tôi rảnh không")) assertEquals(goal, true, Agenda.asks(goal))
        for (goal in listOf("Add a meeting tomorrow at 3", "Tạo lịch họp ngày mai", "Tìm tour du lịch Đà Lạt", "Take me to my next meeting by bike", "What's the weather today?", "lịch sử đơn hàng", "lịch nghỉ Tết 2027", "Order a phở")) assertEquals(goal, false, Agenda.asks(goal))
        for (place in listOf("my next meeting", "my 3pm meeting", "the dentist appointment", "cuộc họp chiều nay")) assertEquals(place, true, Agenda.event(place))
        for (place in listOf("Some Mall", "school", "the airport")) assertEquals(place, false, Agenda.event(place))
    }

    @Test fun findsTheDays() {
        assertEquals(listOf("12-25", "12-25"), days("What's on my calendar today?"))
        assertEquals(listOf("12-26", "12-26"), days("lịch ngày mai"))
        assertEquals(listOf("12-27", "12-27"), days("the day after tomorrow"))
        assertEquals(listOf("12-28", "12-28"), days("lịch thứ hai"))
        assertEquals(listOf("12-25", "12-27"), days("lịch tuần này"))
        assertEquals(listOf("12-28", "01-03"), days("my meetings next week"))
        assertEquals(listOf("12-26", "12-27"), days("cuối tuần có lịch gì"))
        assertEquals(LocalDate.of(2027, 1, 3), Agenda.days("lịch 3/1", now.toLocalDate()).first)
    }

    @Test fun findsDaysThatHaveBeen() {
        for (goal in listOf("which classes were there last Friday", "thứ sáu tuần trước", "thứ sáu vừa rồi có gì", "what did I have on Friday")) assertEquals(goal, listOf("12-18", "12-18"), days(goal))
        assertEquals(listOf("12-21", "12-21"), days("last Monday"))
        assertEquals(listOf("12-23", "12-23"), days("what was on my calendar on Wednesday"))
        assertEquals(listOf("11-01", "11-30"), days("classes last month"))
        // What is still to come stays there.
        assertEquals(listOf("12-28", "12-28"), days("what do I have on Monday"))
        assertEquals(listOf("12-30", "12-30"), days("wednesday next week"))
    }

    @Test fun listsADayWithoutAModel() {
        val events = listOf(event("Lunch", 25, 11), event("Review", 25, 15, "Room 4"))
        fun answer(goal: String, all: List<Event>, ask: Ask = never) = Agenda.answer(goal, all, Agenda.days(goal, now.toLocalDate()), now, ask)
        assertEquals("Answer: Fri 25 Dec, 11:00 to 12:00: Lunch\nFri 25 Dec, 15:00 to 16:00: Review, at Room 4", answer("What's on my calendar today?", events))
        assertEquals("Answer: Fri 25 Dec, 15:00 to 16:00: Review, at Room 4", answer("When is my next meeting?", events))
        assertEquals("Answer: Nothing in your calendar, Sat 26 Dec.", answer("Lịch ngày mai có gì", emptyList()))
        val birthday = LocalDateTime.of(2026, 12, 26, 0, 0).let { Event("Trip", it, it.plusDays(2), allDay = true) }
        assertEquals("Answer: Sat 26 Dec to Sun 27 Dec, all day: Trip", answer("lịch ngày mai", listOf(birthday)))
        // One event by its name takes the model, and code writes the answer from the event itself.
        assertEquals("Answer: Fri 25 Dec, 15:00 to 16:00: Review, at Room 4", answer("When is my review meeting?", events) { _, situation, _ -> assertEquals(true, "[1]" in situation && "Lunch" !in situation); """{"ids": [1]}""" })
        assertEquals(true, answer("When is my dentist appointment?", events) { _, _, _ -> """{"ids": []}""" }.startsWith("Answer: I found nothing about that"))
    }

    @Test fun findsThePlaceOfAnEvent() {
        val events = listOf(event("Call", 25, 14, "https://example.com/call"), event("Review", 25, 16, "1 Some Street\nFloor 2"))
        assertEquals(null, Agenda.place("my next meeting", events, now, never))
        assertEquals("1 Some Street", Agenda.place("my review meeting", events, now) { _, _, _ -> """{"ids": [2]}""" })
        assertEquals(null, Agenda.place("my dentist appointment", events, now) { _, _, _ -> """{"ids": []}""" })
    }
}
