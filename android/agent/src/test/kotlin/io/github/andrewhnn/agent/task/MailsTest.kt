package io.github.andrewhnn.agent.task

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class MailsTest {
    /** A Friday. */
    private val today = LocalDate.of(2026, 12, 25)

    @Test fun knowsWhichRequestsAreAboutTheUsersMails() {
        for (said in listOf("mails from last Tuesday", "what did the school send me last Tuesday?", "tìm thư của trường hôm qua", "email nào trường gửi hôm 10/12", "find my emails about the exam", "did I get any mail yesterday"))
            assertTrue(said, Mails.asks(said))
        for (said in listOf("send an email to Minh", "email Minh about yesterday", "delete my emails from yesterday", "gửi thư cho Minh", "open Gmail", "my meeting yesterday", "how do I search my mails", "thư viện hôm qua", "photos from yesterday"))
            assertTrue(said, !Mails.asks(said))
    }

    @Test fun takesWhatTheMailsAreAbout() {
        for ((said, about) in listOf("what did the school send me last Tuesday?" to "school", "mails from yesterday" to "", "tìm thư của trường hôm qua" to "trường", "find my emails about the exam" to "exam"))
            assertEquals(said, about, Mails(said, today).about)
    }

    @Test fun readsTheDaysOfAList() {
        for ((said, day) in listOf("14:05" to "2026-12-25", "2:05 PM" to "2026-12-25", "Dec 22" to "2026-12-22", "22 Dec" to "2026-12-22", "22 thg 12" to "2026-12-22", "22/12/2025" to "2025-12-22", "12/22/25" to "2025-12-22", "Dec 30" to "2025-12-30"))
            assertEquals(said, day, Mails.day(said, today).toString())
        for (said in listOf("Room 12", "Exam on Dec 22", "3 new", "45/90")) assertEquals(said, null, Mails.day(said, today))
    }

    private fun page(vararg lines: String) = Node("gmail", right = 1000, bottom = 2000, children =
        lines.mapIndexed { i, t -> Node("gmail", t.removePrefix("field:"), "", 0, i * 150, 1000, i * 150 + 150, tappable = true, field = t.startsWith("field:"), entry = !t.startsWith("field:")) })

    private class Fake(private val pages: List<Node>) : Hands {
        var at = 0
        val done = mutableListOf<String>()
        override fun screen() = pages[at].json().toString()
        private fun next(what: String) { done += what; if (at < pages.lastIndex) at++ }
        override fun tap(x: Int, y: Int) = next("tap $y")
        override fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, ms: Int) = next("swipe")
        override fun type(x: Int, y: Int, text: String, enter: Boolean): Boolean { next("type $text"); return true }
        override fun key(code: Int) = next("key $code")
        override val hidden = true
        override fun alive() = true
    }

    private val inbox = page("Search in mail", "Unread, Shop, Sale until Dec 30, Buy now, 14:05", "Minh, Lunch, Are you free, Dec 22")
    private val field = page("field:Search in mail", "Recent searches")
    private fun find(goal: String, hands: Fake, ask: Ask = Ask { _, _, _ -> error("No model is needed") }) = runBlocking { Mails(goal, today, 600).find(hands, "gmail", {}) { ask } }

    @Test fun findsTheMailsOfADay() {
        val hands = Fake(listOf(inbox, field, page("field:after", "Minh, Lunch, Are you free, Dec 22", "Bank, Your bill, Dear customer, Dec 22")))
        assertEquals("Answer: Tue 22 Dec: Minh, Lunch, Are you free\nTue 22 Dec: Bank, Your bill, Dear customer", find("mails from last Tuesday", hands))
        assertEquals(listOf("tap 75", "type after:2026/12/22 before:2026/12/23"), hands.done.take(2))
        assertTrue(hands.done.none { it.startsWith("tap") && it != "tap 75" })
    }

    @Test fun goesThroughTheInboxWhenTheSearchIgnoresTheDays() {
        val hands = Fake(listOf(inbox, field, page("field:after", "Shop, Before Christmas, Buy, Dec 1"), inbox, page("Minh, Lunch, Are you free, Dec 22", "University, Exam dates, Room 12, Dec 22", "Old, Thing, Text, Dec 20", "Old, Thing 2, Text, Dec 20")))
        val asked = mutableListOf<String>()
        val said = find("what did the school send me last Tuesday?", hands) { _, situation, _ -> asked += situation; "{\"ids\": [2]}" }
        assertEquals("Answer: Tue 22 Dec: University, Exam dates, Room 12", said)
        assertTrue(asked.single(), "Old, Thing" !in asked[0] && "Shop" !in asked[0])
        assertEquals(listOf("key 4", "swipe"), hands.done.drop(2))
    }

    /** As Gmail on the Fold writes its rows. */
    @Test fun readsTheDayBehindAWord() {
        val hands = Fake(listOf(page("Search in emails", "Unread, Contact photo, Minh, Lunch on Dec 30, Are you free, at 15:44", "Profile image Bank, Your bill, Meet me at noon on 25 Dec", "Shop, Sale, Buy, at 09:10", "Old, Thing, Text, on 24 Dec", "Old, Thing 2, Text, on 24 Dec")))
        assertEquals("Answer: Fri 25 Dec: Minh, Lunch on Dec 30, Are you free\nFri 25 Dec: Bank, Your bill, Meet me at noon\nFri 25 Dec: Shop, Sale, Buy", find("mails from 25/12", hands))
        // The last days are in the inbox already, so there is no search. It is only pulled down for the newest ones.
        assertEquals(listOf("swipe"), hands.done)
    }

    @Test fun goesBackWhenTheListRolledTooFar() {
        val hands = Fake(listOf(page("Shop, New, Text, at 09:10", "Shop, One, Text, on 24 Dec"), page("Shop, Three, Text, on 23 Dec", "Shop, Four, Text, on 23 Dec"), page("Shop, One, Text, on 24 Dec", "Shop, Two, Text, on 24 Dec", "Shop, Three, Text, on 23 Dec")))
        assertEquals("Answer: Thu 24 Dec: Shop, One, Text\nThu 24 Dec: Shop, Two, Text", find("mails from 24/12", hands))
        assertEquals(listOf("swipe", "swipe"), hands.done)
    }

    private fun read(vararg lines: String) = Mails.mails(Screen.of(page(*lines)), today).map { "${it.day} ${it.text}" }

    @Test fun readsWhatRowsCanLookLike() {
        assertEquals(listOf("2026-12-25 Minh, Lunch, Hi"), read("Minh, Lunch, Hi, at 3:44\u202FPM"))
        assertEquals(listOf("2025-12-25 Minh, Lunch, Hi", "2025-12-25 An, Ăn trưa, Chào"), read("Minh, Lunch, Hi, on Dec 25, 2025", "An, Ăn trưa, Chào, 25 thg 12, 2025"))
        assertEquals(listOf("2026-12-24 Minh, Lunch, Hi"), read("Sponsored, Shop, Winter sale, ends on 31 Dec", "Minh, Lunch, Hi, on 24 Dec"))
        assertEquals(listOf("2026-12-25 Minh, 👍"), read("Minh, 👍, at 15:44"))
        assertEquals(listOf("2026-12-25 Minh, Profile picture updated, Important"), read("Unread, Contact photo, Minh, Profile picture updated, Important, at 15:44, Starred"))
        assertEquals(2, read("Grab, Receipt, Thanks, on 24 Dec", "Grab, Receipt, Thanks, on 24 Dec").size)
        assertEquals("2025-12-03", Mails.day("12/3/25", today, monthFirst = true).toString())
        assertEquals("2025-03-12", Mails.day("12/3/25", today, monthFirst = false).toString())
    }

    @Test fun keepsNames() {
        for ((said, about) in listOf("mails from An" to "an", "email của An hôm qua" to "an", "find an email about the exam" to "exam", "mails from An in November" to "an")) assertEquals(said, about, Mails(said, today).about)
    }

    @Test fun dropsTheMailsOfOtherDaysThatFollow() {
        val hands = Fake(listOf(inbox, field, page("field:after", "Minh, Lunch, Hi, at 09:10"), page("Old, Thing, Text, Dec 1"), page("Minh, Lunch, Hi, at 09:10", "Old, Thing, Text, Dec 1", "Older, Thing, Text, Dec 1")))
        assertEquals("Answer: Fri 25 Dec: Minh, Lunch, Hi", find("mails from the last 7 days", hands))
    }

    @Test fun saysWhenAGapStaysOpen() {
        val hands = Fake(listOf(page("Shop, One, Text, at 09:10"), page("Shop, One, Text, at 09:10"), page("Shop, Four, Text, on 23 Dec")))
        assertTrue("some can be missing" in find("mails from 25/12", hands))
    }

    @Test fun showsAllWhenGemmaSaysNothing() {
        val said = find("what did the school send me on 24/12", Fake(listOf(page("Shop, New, Text, at 09:10", "University, Exam, Room 12, on 24 Dec", "Old, Thing, Text, on 20 Dec", "Old, Thing 2, Text, on 20 Dec")))) { _, _, _ -> "no idea" }
        assertEquals("Answer: Thu 24 Dec: University, Exam, Room 12\nI couldn't tell which of them are about “school”, so these are all.", said)
    }

    @Test fun doesNotTakeAListItCannotReadForNoMails() {
        assertTrue(find("find my mails about invoice", Fake(listOf(inbox, field, page("field:invoice", "Shop, Invoice, Dear customer", "Bank, Invoice, Hello")))).startsWith("I need you: I can't read"))
        assertEquals("Answer: I found no mails about “invoice” in Gmail.", find("find my mails about invoice", Fake(listOf(inbox, field, page("field:invoice", "No results")))))
        assertEquals("Answer: Tue 22 Dec: Shop, Invoice, No results yet", find("find my mails about invoice", Fake(listOf(inbox, field, page("field:invoice", "Shop, Invoice, No results yet, on 22 Dec")))))
    }

    @Test fun saysHowFarItGot() {
        val hands = Fake(listOf(inbox, field, page("field:after", "No results"), inbox))
        assertEquals("Answer: I found no mails from 10 December 2026 in Gmail.\nI didn't get further back than 10 December 2026, so there can be more.", find("mails from 10/12", hands))
    }
}
