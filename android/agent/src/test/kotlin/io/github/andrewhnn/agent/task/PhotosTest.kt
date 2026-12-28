package io.github.andrewhnn.agent.task

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class PhotosTest {
    /** A Friday. */
    private val today = LocalDate.of(2026, 12, 25)

    @Test fun findsThePastDaysInARequest() {
        for ((said, days) in listOf(
            "photos from December 10" to "2026-12-10 2026-12-10", "mails of 10/12" to "2026-12-10 2026-12-10", "ảnh ngày 10 tháng 12 năm 2024" to "2024-12-10 2024-12-10",
            "Tuesday, 10 December 2024" to "2024-12-10 2024-12-10", "2025-03-04" to "2025-03-04 2025-03-04", "10.12.25" to "2025-12-10 2025-12-10",
            // Later than today, so it was last year.
            "on 30/12" to "2025-12-30 2025-12-30", "on dec 30th" to "2025-12-30 2025-12-30", "29 february" to "2024-02-29 2024-02-29",
            "last Tuesday" to "2026-12-22 2026-12-22", "on Friday" to "2026-12-18 2026-12-18", "thứ ba tuần trước" to "2026-12-15 2026-12-15", "thứ ba" to "2026-12-22 2026-12-22", "ba tuần trước" to "2026-11-30 2026-12-06",
            "yesterday" to "2026-12-24 2026-12-24", "tối qua" to "2026-12-24 2026-12-24", "hôm kia" to "2026-12-23 2026-12-23", "3 days ago" to "2026-12-22 2026-12-22", "cách đây 3 ngày" to "2026-12-22 2026-12-22",
            "last week" to "2026-12-14 2026-12-20", "tuần này" to "2026-12-21 2026-12-25", "last weekend" to "2026-12-19 2026-12-20",
            "last month" to "2026-11-01 2026-11-30", "in June" to "2026-06-01 2026-06-30", "tháng 6 năm 2023" to "2023-06-01 2023-06-30", "June 2023" to "2023-06-01 2023-06-30", "năm ngoái" to "2025-01-01 2025-12-31", "in 2023" to "2023-01-01 2023-12-31",
            "from December 10 to December 12" to "2026-12-10 2026-12-12", "December 10-12" to "2026-12-10 2026-12-12", "từ 10/12 đến 15/12" to "2026-12-10 2026-12-15", "từ ngày 10 đến 12 tháng 12" to "2026-12-10 2026-12-12",
            "from 28 December to 3 January" to "2025-12-28 2026-01-03", "from Friday to Tuesday" to "2026-12-18 2026-12-22",
        )) assertEquals(said, days, Past.of(said, today)?.let { "${it.first} ${it.last}" })
        for (said in listOf("photos of my cat", "45/3", "photos that may help", "10/12/2027", "march with me")) assertEquals(said, null, Past.of(said, today)?.first)
    }

    @Test fun writesTheSearch() {
        for ((said, query) in listOf(
            "Show me photos of me on December 10" to "me December 10, 2026", "find my photos from last Tuesday" to "December 22, 2026", "tìm ảnh có mình ngày 10/12" to "me December 10, 2026",
            "ảnh của tôi ở Đà Lạt tháng 6" to "đà lạt June 2026", "photos of me with Minh in Hanoi last year" to "me minh hanoi 2025", "my screenshots from yesterday" to "screenshots December 24, 2026",
            "photos of me on google photos this month" to "me December 2026", "ảnh em gái hôm qua" to "em gái December 24, 2026", "photos from Tuesday, December 22" to "December 22, 2026",
            "my photos from last week" to "December 14, 2026 to December 20, 2026", "what photos did I take on 24/12?" to "December 24, 2026",
        )) assertEquals(said, query, Photos(said, today).query)
    }

    @Test fun knowsWhichRequestsAreAboutTheUsersPhotos() {
        for (said in listOf("photos of me on December 10", "ảnh của mình hôm qua", "photos from yesterday", "pictures with me in them", "show my photos of Da Lat", "cat pictures in Google Photos", "ảnh chụp cách đây 2 ngày"))
            assertTrue(said, Photos.asks(said))
        for (said in listOf("send a photo of me to Minh", "take a photo", "delete my photos from yesterday", "photos of the Eiffel Tower", "how do I back up my photos", "open Photos", "gửi ảnh hôm qua cho mẹ", "set my wallpaper", "my meeting yesterday", "my photos on Instagram"))
            assertTrue(said, !Photos.asks(said))
    }

    private fun node(vararg lines: String, tab: String = "") = Node("photos", right = 1000, bottom = 2000, children =
        lines.mapIndexed { i, t -> Node("photos", t.removePrefix("field:"), "", 0, i * 100, 1000, i * 100 + 100, tappable = true, field = t.startsWith("field:")) } +
            if (tab.isEmpty()) emptyList() else listOf(Node("photos", tab, "", 0, 1850, 300, 1950, tappable = true)))

    /** Each touch leads to the next page. */
    private class Fake(private vararg val pages: Node) : Hands {
        var at = 0
        val done = mutableListOf<String>()
        override fun screen() = pages[at].json().toString()
        private fun next(what: String) { done += what; if (at < pages.lastIndex) at++ }
        override fun tap(x: Int, y: Int) = next("tap $y")
        override fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, ms: Int) = next("swipe")
        override fun type(x: Int, y: Int, text: String, enter: Boolean): Boolean { next("type $text $enter"); return true }
        override fun key(code: Int) = next("key $code")
        override val hidden = true
        override fun alive() = true
    }

    private fun search(hands: Fake) = runBlocking { Photos("photos of me on December 10", today, settleMs = 600).search(hands, "photos") {} }

    @Test fun searchesAndStaysOnTheResults() {
        val hands = Fake(node("Turn on backup", "Not now", tab = "Search"), node("Photo taken on 24 Dec", tab = "Ask"), node("field:Search your photos or ask a question"), node("field:me", "Photo taken on 10 Dec"))
        val end = search(hands)
        assertTrue(end.text, end.found && "photos of you from December 10, 2026" in end.text)
        assertEquals(listOf("tap 150", "tap 1900", "type me December 10, 2026 true"), hands.done)
    }

    @Test fun saysWhenThereIsNothing() {
        val end = search(Fake(node("Photo", tab = "Search"), node("field:Search your photos"), node("field:me", "No results")))
        assertEquals("Answer: Google Photos found no photos of you from December 10, 2026.", end.text)
        assertTrue(!end.found)
        // Google Photos then shows photos of other days below it.
        val other = Fake(node("Photo", tab = "Search"), node("field:Search your photos"), node("field:Search or follow up", "Your photo library doesn't have any photos of you from December 10, 2026", "Photo taken on 2 Mar"))
        assertTrue(!search(other).found)
    }

    @Test fun countsDaysBackFromToday() {
        for (said in listOf("mails from the last 7 days", "thư trong 7 ngày qua", "mails from the past week", "photos from the past seven days"))
            assertEquals(said, today.minusDays(7) to today, Past.of(said, today)?.let { it.first to it.last })
    }

    @Test fun knowsHowGooglePhotosSaysNo() {
        for (no in listOf("Thư viện ảnh của bạn không có bất kỳ ảnh nào", "Không có bức ảnh nào", "There aren't any photos of you", "I wasn't able to find photos from that day", "There are no photos from December 10"))
            assertTrue(no, !search(Fake(node("Photo", tab = "Search"), node("field:Search your photos"), node("field:me", no, "Photo taken on Dec 10, 2026, 3:04 PM"))).found)
    }

    @Test fun readsTheDaysOfThePhotos() {
        fun first(taken: String) = search(Fake(node("Photo", tab = "Search"), node("field:Search your photos"), node("field:Search or follow up", taken))).text
        for (taken in listOf("Photo taken on Dec 10, 2026, 3:04:05 PM", "Photo taken on 10 Dec 2026, 15:04", "Ảnh chụp vào 10 thg 12, 2026")) assertTrue(taken, "Open it to see them." in first(taken) && "other days" !in first(taken))
        assertEquals("Answer: Google Photos probably has no photos of you from December 10, 2026. The first photos it shows are from other days.", first("Photo taken on Mar 2, 2019, 3:04 PM"))
    }

    @Test fun leavesOtherFieldsAndButtonsAlone() {
        val hands = Fake(node("field:Add a comment", "Delete", "Share"))
        assertTrue(search(hands).text.startsWith("I need you: "))
        assertEquals(listOf("key 4", "key 4"), hands.done)
    }
}
