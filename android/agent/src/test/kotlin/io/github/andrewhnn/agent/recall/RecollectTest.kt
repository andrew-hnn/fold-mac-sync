package io.github.andrewhnn.agent.recall

import io.github.andrewhnn.agent.task.Ask
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

class RecollectTest {
    private val now = LocalDateTime.of(2026, 12, 25, 15, 0) // A Friday.
    private val zone = ZoneId.of("Asia/Ho_Chi_Minh")
    private var id = 0L
    private fun page(label: String, daysAgo: Long, vararg lines: String) =
        Moment(++id, now.minusDays(daysAgo).atZone(zone).toInstant().toEpochMilli(), "app.$label", label, lines.first(), lines.toList())

    private val never = Ask { _, _, _ -> error("No model is needed") }
    private val searches = mutableListOf<Search>()
    private fun answer(goal: String, ask: Ask, vararg pages: Moment) = Recollect.answer(goal, now, zone, ask, { s ->
        searches += s
        pages.filter { m -> val on = plain("${m.label} ${m.title} ${m.lines.joinToString(" ")}").split(' '); s.words.all { w -> on.any { it.startsWith(w) } } }.sortedByDescending { it.time }
    })

    @Test fun knowsWhatWasSeen() {
        for (s in listOf("what was the address I saw yesterday?", "what did I read this morning", "which article was I reading about sleep", "find the screenshot with the wifi name", "where I read about the new visa rules",
            "what was the price on my screen earlier", "mình vừa đọc bài gì về cà phê", "hôm qua mình xem cái áo giá bao nhiêu", "địa chỉ trên màn hình lúc nãy là gì", "ảnh chụp màn hình có mã đặt chỗ", "what did I look at in Chrome yesterday"))
            assertTrue(s, Recollect.asks(s, now.toLocalDate()))
    }

    @Test fun findsThemAlsoWithAdviceInside() =
        assertTrue(Recollect.asks("what was the name of the clinic I saw yesterday that said I should call before 5?", now.toLocalDate()))

    @Test fun leavesOtherQuestionsAlone() {
        for (s in listOf("I read that coffee is bad for you, is it true?", "why is there a green line on my screen", "cho mình xem thời tiết hôm qua", "mình thấy mệt, nên ăn gì", "take a screenshot", "how do I take a screenshot",
            "what is the best screen for reading", "cho tôi xem lịch ngày mai", "what's on my calendar tomorrow", "book a bike to school", "what do I teach today", "độ sáng màn hình", "I see, thanks", "why did the clinic close", "what should I read tomorrow"))
            assertFalse(s, Recollect.asks(s, now.toLocalDate()))
    }

    @Test fun saysWhereItStood() {
        val page = page("Chrome", 1, "Cafe Linh", "Open until 22:00", "12 Tràng Tiền, Hà Nội")
        var situation = ""
        val text = answer("what was the address of cafe linh I saw yesterday?", { _, s, _ -> situation = s; """{"ids": [3], "answer": "12 Tràng Tiền, Hà Nội"}""" }, page, page("Maps", 5, "Cafe Linh", "Old address"))
        assertEquals("Answer: 12 Tràng Tiền, Hà Nội\n(Chrome, Thu 24 Dec, 15:00)", text)
        assertEquals(listOf("cafe", "linh"), searches.first().words)
        assertTrue(situation, "L3: Chrome, Thu 24 Dec, 15:00 | 12 Tràng Tiền, Hà Nội" in situation)
        assertFalse("another day", "Maps" in situation)
    }

    @Test fun listsAWholeDayWithoutAModel() {
        val text = answer("what did I read yesterday?", never, page("Chrome", 1, "Sleep and coffee"), page("News", 1, "Storm warning"), page("Chrome", 0, "Today’s page"))
        assertEquals("Answer: Sleep and coffee (Chrome, Thu 24 Dec, 15:00)\nStorm warning (News, Thu 24 Dec, 15:00)", text)
    }

    @Test fun looksThroughTheDayWhenTheWordsAreMissing() {
        val text = answer("what was the restaurant I saw yesterday", { _, _, _ -> """{"ids": [1], "answer": ""}""" }, page("Grab", 1, "Phở Thìn", "4.8 stars"))
        assertEquals("Answer: Phở Thìn (Grab, Thu 24 Dec, 15:00)", text)
        assertEquals(listOf(listOf("restaurant"), emptyList()), searches.map { it.words })
    }

    @Test fun saysWhenThereIsNothing() {
        assertTrue(answer("what was the wifi name I saw", never).startsWith("Answer: I found nothing"))
        assertTrue(answer("the wifi I saw", { _, _, _ -> """{"ids": []}""" }, page("Zalo", 2, "Wifi of the cafe")).startsWith("Answer: I found nothing"))
    }

    @Test fun takesTheLinesAroundTheWords() {
        val lines = (1..100).map { "Row $it" }.toTypedArray().also { it[70] = "Booking Đà Nẵng"; it[72] = "XKQWPZ" }
        var situation = ""
        answer("the booking I saw", { _, s, _ -> situation = s; """{"ids": []}""" }, page("Mail", 3, *lines))
        assertTrue("XKQWPZ" in situation)
        assertFalse("Row 1\n" in situation)
    }

    @Test fun searchesTheRightDays() {
        answer("what did I read last week", never)
        assertEquals(Search(emptyList(), 11, 4), searches.last())
        answer("what did I read yesterday", never)
        assertEquals(Search(emptyList(), 1, 1), searches.last())
    }
}
