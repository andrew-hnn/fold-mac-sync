package io.github.andrewhnn.agent.call

import io.github.andrewhnn.agent.recall.Moment
import io.github.andrewhnn.agent.recall.plain
import io.github.andrewhnn.agent.task.Event
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId

class BriefTest {
    private val zone = ZoneId.of("Asia/Ho_Chi_Minh")
    /** A Sunday. */
    private val today = LocalDateTime.of(2027, 1, 3, 12, 0)
    private val now = today.atZone(zone).toInstant().toEpochMilli()
    private val hour = 3_600_000L
    private val number = Number.of("+84912345678")!!
    private var id = 0L
    private fun page(app: String, title: String, vararg lines: String, ago: Long = hour) = Moment(++id, now - ago, app, app, title, lines.toList())
    private fun event(title: String, hours: Long) = Event(title, today.plusHours(hours), today.plusHours(hours + 1))
    private fun facts(person: Person = Person("Lê Thu Linh"), events: List<Pair<Event, Boolean>> = emptyList(), calls: List<PastCall> = emptyList(), pages: List<Moment> = emptyList()) =
        Brief.facts(person, number, events, calls, pages, now, zone)
    private fun call(kind: PastCall.Kind, hours: Long, seconds: Long = 0) = PastCall(now - hours * hour, kind, seconds)

    @Test fun findsTheNumberHoweverItIsWritten() {
        for (s in listOf("0912345678", "0912 345 678", "091 234 5678", "(+84) 912 345 678", "+84 91 234 56 78", "0912.345.678", "84-912-345-678", "SĐT: 0912345678, gọi trước")) {
            assertTrue(s, number.on(s))
            // The memory finds pages by plain words, so the ways it is usually written must be among those.
            if (s !in listOf("0912345678", "SĐT: 0912345678, gọi trước")) assertTrue(s, number.words().any { " $it " in " ${plain(s)} " })
        }
        assertFalse(number.on("0912345679"))
        assertFalse(number.on("09123456781"))
        assertFalse(number.on("1,912,345,678"))
        assertTrue(Number.of("0912 345 678")!!.on("+84 912 345 678"))
        assertTrue(Number.of("+14155550123")!!.let { n -> n.on("(415) 555-0123") && "415 555 0123" in n.words() })
        assertTrue(Number.of("19001234")!!.on("Tổng đài 1900 1234"))
    }

    @Test fun hiddenAndShortNumbersAreNobody() { for (s in listOf(null, "", "113", "Private number")) assertNull(Number.of(s)) }

    @Test fun nothingNewMeansNoCard() {
        assertTrue(facts().isEmpty())
        assertTrue(facts(calls = listOf(call(PastCall.Kind.IN, 3, 200))).isEmpty())
        assertTrue(facts(pages = listOf(page("com.google.android.dialer", "Recents", "0912 345 678", "Yesterday"))).isEmpty())
    }

    @Test fun missedCallsAreWorthACardUntilAnswered() {
        val missed = listOf(call(PastCall.Kind.MISSED, 1), call(PastCall.Kind.MISSED, 2))
        assertEquals("You missed 2 calls from this number, the last 1 hour ago", facts(calls = missed).single().text)
        assertTrue(facts(calls = listOf(call(PastCall.Kind.OUT, 0, 60)) + missed).isEmpty())
        assertTrue(facts(calls = listOf(call(PastCall.Kind.MISSED, 30))).isEmpty())
    }

    @Test fun notesLoseTheirSecrets() {
        val fact = facts(Person("Lê Thu Linh", note = "Likes tea\nPIN code: 4821\nBirthday in May")).single()
        assertEquals("Likes tea · Birthday in May", fact.text)
    }

    @Test fun eventsNeedTheNameAsItIsWritten() {
        val mai = Person("Mai")
        assertEquals(1, facts(mai, listOf(event("Gặp Mai ở quán", 3) to false)).size)
        assertTrue(facts(mai, listOf(event("Họp sáng mai", 3) to false)).isEmpty())
        for (t in listOf("Gặp Maika", "Mai họp phụ huynh", "Cà phê với Mai Anh")) assertTrue(t, facts(mai, listOf(event(t, 3) to false)).isEmpty())
        assertTrue(facts(Person("Nam"), listOf(event("Du lịch miền Nam", 3) to false)).isEmpty())
        assertEquals(1, facts(events = listOf(event("Sinh nhật Lê Thu Linh", 3) to false)).size)
        assertTrue(facts(mai, listOf(event("Gặp Mai", -5) to false)).isEmpty())
        // Invited by their address.
        assertEquals(1, facts(mai, listOf(event("Weekly", 3) to true)).size)
        assertEquals(1, facts(mai, listOf(event("Gặp Mai", 0) to false)).size)
        // Nobody's number isn't named in every title.
        assertTrue(facts(Person(), listOf(event("Anything", 3) to false)).isEmpty())
    }

    @Test fun showsTheLastWordsOfAChat() {
        val chat = page("Zalo", "Lê Thu Linh", "Lê Thu Linh", "Active 5 minutes ago", "See you at the school", "Mình tới muộn 10 phút nhé", "Đã xem")
        val fact = facts(pages = listOf(chat)).single()
        assertEquals("Mình tới muộn 10 phút nhé", fact.text)
        assertEquals("Zalo, 1 hour ago", fact.from)
    }

    @Test fun saysWhereAnUnknownNumberWasSeen() {
        val parcel = page("Shopee", "Đơn hàng đang giao", "Đơn hàng đang giao", "Tài xế Nguyễn Văn A", "0912 345 678", "Mua lại")
        val fact = facts(Person(), pages = listOf(parcel)).single()
        assertEquals("Đơn hàng đang giao · Tài xế Nguyễn Văn A", fact.text)
    }

    @Test fun anotherPersonsChatIsNotTheirs() {
        assertTrue(facts(Person("Lê Hà"), pages = listOf(page("Zalo", "Lê Hạ", "Lê Hạ", "Đừng nói với Hà nhé"))).isEmpty())
        assertTrue(facts(Person("An"), pages = listOf(page("Food", "An", "An", "Quán mới mở gần bạn"))).isEmpty())
    }

    @Test fun aListDoesNotGiveANeighboursName() {
        val list = page("Notes", "Phụ huynh lớp 5", "Phụ huynh lớp 5", "0911 111 111", "Nguyễn Văn A", "0912 345 678", "Trần Thị B")
        assertEquals("Phụ huynh lớp 5", facts(Person(), pages = listOf(list)).single().text)
    }

    @Test fun aForeignNumberIsAnotherOne() {
        val uk = Number.of("+447912345678")!!
        assertFalse(uk.on("Tài xế 0912 345 678"))
        assertTrue(uk.on("+44 7912 345 678"))
        assertTrue("44 7912 345 678" in uk.words())
        assertFalse("0912345678" in uk.words())
        for (s in listOf("+44 7912 345 678", "+81 912 345 678")) assertFalse(s, number.on(s))
        val hanoi = Number.of("02438251234")!!
        assertTrue(hanoi.on("(024) 3825 1234") && hanoi.on("+84 24 3825 1234") && "024 3825 1234" in hanoi.words())
        assertTrue("1900 1234" in Number.of("19001234")!!.words())
    }

    @Test fun aNameOnAPageNeedsADayToCome() {
        val mail = page("Gmail", "Interview", "Interview", "With Lê Thu Linh, Friday 7pm", ago = 24 * hour)
        assertEquals("With Lê Thu Linh, Friday 7pm", facts(pages = listOf(mail)).single().text)
        assertTrue(facts(pages = listOf(page("Gmail", "Interview", "With Lê Thu Linh, 1 Jan 7pm"))).isEmpty())
        assertTrue(facts(pages = listOf(page("News", "News", "Lê Thu Linh won a prize"))).isEmpty())
    }

    @Test fun theLastCallComesWithOtherFacts() {
        val all = facts(Person("Lê Thu Linh", note = "Likes tea"), calls = listOf(call(PastCall.Kind.IN, 72, 250)))
        assertEquals(listOf("Likes tea", "You last spoke 3 days ago, for 4 minutes"), all.map { it.text })
    }

    private val show = Calls.Do.Show("1")

    @Test fun oneCardForOneCall() {
        val c = Calls()
        // Android reports each change without the number first.
        assertEquals(Calls.Do.Keep, c.on(Calls.State.RINGING, null))
        assertEquals(show, c.on(Calls.State.RINGING, "1"))
        assertEquals(Calls.Do.Keep, c.on(Calls.State.TALKING, null))
        assertEquals(Calls.Do.Keep, c.on(Calls.State.TALKING, "1"))
        assertEquals(Calls.Do.Close, c.on(Calls.State.IDLE, "1"))
        assertEquals(show, c.on(Calls.State.TALKING, "1"))
    }

    @Test fun afterASecondCallNobodyKnowsWhoIsOn() {
        for (known in listOf(true, false)) {
            val c = Calls()
            if (known) c.on(Calls.State.TALKING, "1")
            // The second caller can hide the number, so the first one's card goes at once.
            assertEquals(Calls.Do.Close, c.on(Calls.State.RINGING, null, onCall = true))
            assertEquals(Calls.Do.Show("2"), c.on(Calls.State.RINGING, "2", onCall = true))
            assertEquals(Calls.Do.Close, c.on(Calls.State.TALKING, null))
            assertEquals(Calls.Do.Keep, c.on(Calls.State.TALKING, "2"))
            c.on(Calls.State.IDLE, null)
            assertEquals(show, c.on(Calls.State.RINGING, "1"))
        }
    }
}
