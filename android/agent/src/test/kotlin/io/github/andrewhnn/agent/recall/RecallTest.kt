package io.github.andrewhnn.agent.recall

import io.github.andrewhnn.agent.task.Node
import io.github.andrewhnn.agent.task.Screen
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RecallTest {
    private var id = 0L
    private fun page(app: String, vararg lines: String, time: Long = 0, picture: String? = null) = Moment(++id, time, app, app, lines.first(), lines.toList(), picture)

    private class Pages(val all: List<Moment>) : Earlier {
        override fun with(words: String, most: Int) = all.filter { m -> " $words " in " ${plain(m.lines.joinToString(" "))} " }.sortedByDescending { it.time }.take(most)
        override fun count(words: String) = with(words, 999).size
    }
    private fun cue(now: Moment, vararg before: Moment) = Cues.find(now, Pages(before.toList() + now))

    private fun clues(line: String) = Clue.of(line).map { it.kind to it.text }

    @Test fun findsDetails() {
        assertEquals(listOf(Clue.Kind.CODE to "XKQWPZ"), clues("Booking reference: XKQWPZ"))
        assertEquals(listOf(Clue.Kind.CODE to "ABC123"), clues("Mã đặt chỗ là ABC123"))
        assertEquals(listOf(Clue.Kind.CODE to "SPXVN0412345"), clues("Đơn SPXVN0412345 đang giao"))
        assertEquals(listOf(Clue.Kind.PHONE to "0912 345 678"), clues("Gọi 0912 345 678 khi tới"))
        assertEquals(listOf(Clue.Kind.PHONE to "+84 912 345 678"), clues("+84 912 345 678"))
        assertEquals(Clue.Kind.WHEN, Clue.of("Khám răng lúc 14:30 thứ sáu").single().kind)
        assertEquals(Clue.Kind.WHEN, Clue.of("Dinner on Friday at 7pm").single().kind)
        assertEquals(Clue.Kind.LINK, Clue.of("Vé: https://example.com/t/AB12345.").single().kind)
    }

    @Test fun ordinaryLinesHaveNone() {
        for (line in listOf("Order number of items", "Tổng cộng 1.250.000đ", "Hải An | ok nhé | 14:02", "Linh | see you | 12 Dec", "Yesterday, 10:32", "Booking confirmed", "đặt mã giảm giá", "1,234,567 views"))
            assertEquals(line, emptyList<Any>(), clues(line))
    }

    @Test fun aNameLeadsToTheCode() {
        val mail = page("mail", "Your trip", "Vietnam Airlines", "Booking reference: XKQWPZ", "Thank you")
        val found = cue(page("phone", "Vietnam Airlines", "Calling"), mail)
        assertEquals("XKQWPZ", found?.clue?.text)
        assertEquals("Vietnam Airlines", found?.key)
    }

    @Test fun aNumberLeadsToTheAppointment() {
        val chat = page("chat", "Nha khoa", "Gọi 0912 345 678", "Hẹn 14:30 thứ sáu")
        assertEquals("Hẹn 14:30 thứ sáu", cue(page("phone", "0912345678 0912 345 678", "Đang gọi"), chat)?.line)
    }

    @Test fun staysQuiet() {
        val mail = page("mail", "Vietnam Airlines", "Booking reference: XKQWPZ")
        assertNull("the same app", cue(page("mail", "Vietnam Airlines", "Inbox"), mail))
        assertNull("shown already", cue(page("web", "Vietnam Airlines", "XKQWPZ"), mail))
        assertNull("nothing shared", cue(page("web", "Weather Today", "31 degrees"), mail))
        val far = page("mail", "Vietnam Airlines", "a", "b", "c", "d", "e", "Booking reference: XKQWPZ")
        assertNull("another part of the page", cue(page("web", "Vietnam Airlines"), far))
        assertNull("not allowed", Cues.find(page("web", "Vietnam Airlines"), Pages(listOf(mail))) { _, _ -> false })
        val many = (1..20).map { page("app$it", "New Message", "Code: ABC12$it") }
        assertNull("a name that is everywhere", cue(page("web", "New Message"), *many.toTypedArray()))
    }

    @Test fun usesScreenshots() {
        val shot = page("Gmail", "Vietnam Airlines", "Booking reference: XKQWPZ", picture = "content://1").copy(app = "")
        assertNotNull(cue(page("web", "Vietnam Airlines"), shot))
    }

    @Test fun leavesPrivateAppsOut() {
        for ((app, name) in listOf("com.VCB" to "VCB Digibank", "com.mservice.momotransfer" to "MoMo", "com.x8bit.bitwarden" to "Bitwarden", "com.google.android.apps.authenticator2" to "Authenticator",
            "com.sec.android.app.launcher" to "One UI Home", "com.android.systemui" to "System UI", "io.github.andrewhnn.agent" to "Agent", "vn.com.techcombank.bb.app" to "Techcombank"))
            assertTrue(name, Private.app(app, name))
        for ((app, name) in listOf("com.grabtaxi.passenger" to "Grab", "com.google.android.gm" to "Gmail", "com.facebook.orca" to "Messenger", "com.zing.zalo" to "Zalo", "com.android.chrome" to "Chrome"))
            assertFalse(name, Private.app(app, name))
    }

    @Test fun leavesSecretsOut() {
        val kept = Private.clean(listOf("4111 1111 1111 1111", "Your OTP is 123456", "Mật khẩu: abc", "123456 is your Google verification code", "Mã xác nhận 9999", "Đơn hàng 1234567890123", "Hẹn 14:30"))
        assertEquals(listOf("Đơn hàng 1234567890123", "Hẹn 14:30"), kept)
    }

    private fun screen(vararg nodes: Node) = Screen.of(Node("app", right = 1000, bottom = 2000, children = nodes.toList()))
    private fun text(t: String, at: Int, field: Boolean = false, secret: Boolean = false) = Node("app", t, "", 0, at, 1000, at + 80, field = field, tappable = field, secret = secret)

    @Test fun readsAPage() {
        val m = Moment.of(screen(text("Chuyến đi Đà Nẵng", 0), text("Khởi hành 08:30 ngày mai", 300), text("a message being typed", 900, field = true)), "App", 5)!!
        assertEquals("Chuyến đi Đà Nẵng", m.title)
        assertFalse(m.lines.any { "typed" in it })
        assertNull(Moment.of(screen(text("Hi", 0)), "App", 5))
    }

    @Test fun privatePages() {
        assertTrue(Private.page(screen(text("Sign in", 0), text("", 200, field = true, secret = true))))
        assertTrue(Private.page(screen(text("You’ve gone Incognito", 0))))
        assertTrue(Private.page(screen(text("Thẻ ẩn danh: tab ẩn danh", 0))))
        assertFalse(Private.page(screen(text("Vietnam Airlines", 0))))
    }

    @Test fun scrollingStaysOnePage() {
        val a = page("mail", "Inbox", "one", "two", "three", time = 0)
        val b = page("mail", "two", "three", "four", time = 60_000)
        assertTrue(b.continues(a))
        assertEquals(listOf("Inbox", "one", "two", "three", "four"), b.after(a).lines)
        assertFalse(b.copy(time = 3_600_000).continues(a))
        assertFalse(page("mail", "other", "words", "only", time = 60_000).continues(a))
    }

    @Test fun aLoadingPageIsNoPageOfItsOwn() {
        val bar = page("viewer", "Navigate up | Your trip", time = 0)
        val full = Moment(0, 5_000, "viewer", "viewer", "Your trip to Da Nang", listOf("Navigate up | Your trip", "Your trip to Da Nang", "Sample Lotus Airways", "Two seats"))
        assertTrue(full.continues(bar))
        assertEquals("Your trip to Da Nang", full.after(bar).title)
        assertEquals(full.lines, full.after(bar).lines)
        val other = page("viewer", "Navigate up | Your trip", "Something else", time = 0)
        assertFalse("another page under the same bar", full.continues(other))
        assertFalse("long after", full.copy(time = 120_000).continues(bar))
        val match = page("web", "Live: Hanoi vs Hue | 12:04", time = 0)
        val later = page("web", "Live: Hanoi vs Hue | 12:09", "a", "b", "c", "d", time = 5_000)
        assertTrue("its clock went on", later.continues(match))
        assertEquals(later.lines, later.after(match).lines)
        val news = Moment(0, 5_000, "web", "web", "Storm hits Hue", listOf("Daily News", "Storm hits Hue") + (1..28).map { "line $it" })
        val wait = page("web", "Daily News", "Loading, please wait…", time = 0)
        assertTrue("it said that it was loading", news.continues(wait))
        assertEquals(news.lines to "Storm hits Hue", news.after(wait).let { it.lines to it.title })
        assertFalse(news.completes(page("other", "Daily News", time = 0)))
        val note = page("notes", "Groceries for Saturday", "Milk, eggs, bread", time = 0)
        val list = page("notes", *(listOf("All notes", "Groceries for Saturday", "Milk, eggs, bread") + (1..20).map { "note $it" }).toTypedArray(), time = 5_000)
        assertFalse("a short page of its own", list.continues(note))
        val recipe = page("web", "Pho recipe", "Beef", "Noodles", time = 0)
        assertEquals("a banner over it", "Pho recipe", page("web", "3 new comments", "Pho recipe", "Beef", "Noodles", time = 5_000).after(recipe).title)
    }

    private fun window(flags: String, visible: Boolean = true, type: String = "BASE_APPLICATION", display: Int = 0) =
        "  Window #1 Window{1a2b u0 com.app/com.app.Main}:\n    mDisplayId=$display rootTaskId=5\n    mAttrs={(0,0)(fillxfill) ty=$type fmt=TRANSPARENT\n      fl=$flags\n      pfl=NO_MOVE_ANIMATION}\n    isOnScreen=$visible\n    isVisible=$visible\n"

    @Test fun protectedWindows() {
        val head = "WINDOW MANAGER WINDOWS (dumpsys window windows)\n"
        assertFalse(Protected.on(head + window("LAYOUT_IN_SCREEN HARDWARE_ACCELERATED")))
        assertTrue(Protected.on(head + window("LAYOUT_IN_SCREEN SECURE HARDWARE_ACCELERATED")))
        assertTrue(Protected.on(head + window("LAYOUT_IN_SCREEN") + window("SECURE", type = "APPLICATION")))
        assertFalse(Protected.on(head + window("LAYOUT_IN_SCREEN") + window("SECURE", visible = false)))
        assertFalse(Protected.on(head + window("LAYOUT_IN_SCREEN") + window("SECURE", display = 7)))
        assertFalse(Protected.on(head + window("#81810100")))
        assertTrue(Protected.on(head + window("#81812100")))
        // As the Fold prints them, with other private flags on the next line.
        assertFalse(Protected.on(head + window("81810180")))
        assertTrue(Protected.on(head + window("81812180")))
        assertFalse(Protected.on(head + window("81810180").replace("pfl=NO_MOVE_ANIMATION", "pfl=2000")))
        assertFalse(Protected.on(head + window("40028", type = "NAVIGATION_BAR") + window("81840308", type = "2226") + window("81810180")))
        // Secure Folder and a work profile, but not the second copy of a chat app.
        for ((user, on) in listOf("150" to true, "10" to true, "95" to false)) assertEquals(user, on, Protected.on(head + window("81810180").replace(" u0 ", " u$user ")))
        // Not readable counts as protected.
        assertTrue(Protected.on(head + window("")))
        assertTrue(Protected.on(head + window("flags unknown")))
        assertTrue(Protected.on(""))
        assertTrue(Protected.on(head))
    }

    @Test fun leavesMorePrivateAppsOut() {
        for ((app, name) in listOf("com.beeasy.toppay" to "ShopeePay", "com.bplus.vtpay" to "Viettel Money", "vn.com.paysmart" to "SmartPay", "vn.com.ocb.awe" to "OCB OMNI", "proton.android.pass" to "Proton Pass",
            "com.authy.authy" to "Authy", "com.beemdevelopment.aegis" to "Aegis", "com.callpod.android_apps.keeper" to "Keeper", "" to "VCB Digibank"))
            assertTrue(name, Private.app(app, name))
        for ((app, name) in listOf("com.shopee.vn" to "Shopee", "com.android.vending" to "Google Play Store", "com.google.android.apps.maps" to "Maps", "com.samsung.android.calendar" to "Calendar"))
            assertFalse(name, Private.app(app, name))
    }

    @Test fun loginCodesInEverydayWords() {
        for (line in listOf("Your Uber code is 4829", "Mã của bạn là 482913", "Mã đăng nhập Zalo: 482913", "Your confirmation code is 482913", "Mã 482913 dùng để đăng nhập", "Ma xac nhan cua ban la 482 913", "482913 is your Uber code"))
            assertEquals(line, emptyList<String>(), Private.clean(listOf(line)))
        val kept = listOf("Mã đơn hàng 1234567", "Your booking code is VN8KQ2", "VN8KQ2 is your booking code", "Nhưng mà 2000 người đã tới", "Mã đặt chỗ của bạn là XKQWRT", "Area code 90210", "Gọi 0912 345 678")
        assertEquals(kept, Private.clean(kept))
        // On two lines, as text from a picture is.
        assertEquals(listOf("Xin chào"), Private.clean(listOf("Mã xác thực", "482913", "Xin chào")))
        assertEquals(listOf("Sign in now"), Private.clean(listOf("Password", "hunter22", "Sign in now")))
        assertEquals(listOf("Your code", "Enter it here"), Private.clean(listOf("482913", "Your code", "Enter it here")))
        assertEquals(listOf("NGUYEN VAN A"), Private.clean(listOf("4111 1111 1111 1111", "NGUYEN VAN A", "09/28", "123")))
    }

    @Test fun sitesOfBanks() {
        val sites = Private.Sites()
        assertFalse(sites.private(screen(text("en.wikipedia.org/wiki/Bank", 0, field = true))))
        assertTrue(sites.private(screen(text("vcbdigibank.vietcombank.com.vn/login", 0, field = true))))
        assertTrue("scrolled, without the address", sites.private(screen(text("Số dư 1.000.000", 900))))
        assertFalse(sites.private(screen(text("vnexpress.net", 0, field = true))))
        assertTrue("an address at the top", sites.private(screen(text("www.paypal.com", 0), text("Balance", 900))))
        assertFalse("a mail about one", sites.private(screen(text("Your trip", 0), text("vietcombank.com.vn", 900))))
        assertTrue(Private.picture(listOf("10:15", "vietcombank.com.vn", "Số dư")))
        assertFalse(Private.picture(listOf("10:15", "Vietnam Airlines")))
    }

    @Test fun codesAreCodes() {
        for (line in listOf("Mã đặt chỗ của bạn là XKQWRT", "Mã đặt chỗ (PNR): XKQWRT", java.text.Normalizer.normalize("Mã đặt chỗ: XKQWRT", java.text.Normalizer.Form.NFD)))
            assertEquals(line, listOf(Clue.Kind.CODE to "XKQWRT"), clues(line))
        assertEquals(listOf(Clue(Clue.Kind.CODE, "XKQWRT")), Clue.at(listOf("Mã đặt chỗ", "XKQWRT"), 1))
        for (line in listOf("ORDER HISTORY", "ORDER DETAILS", "REFUNDED", "Nhập mã GIAMGIA50")) assertEquals(line, emptyList<Any>(), clues(line))
    }

    @Test fun appointmentsThatAreOver() {
        val seen = java.time.LocalDate.of(2026, 12, 24)  // a Thursday
        fun day(words: String) = Clue.day(words, seen)?.toString()
        assertEquals("2026-12-25", day("tomorrow 3pm"))
        assertEquals("2026-12-25", day("14:30 thứ sáu"))
        assertEquals("2026-11-15", day("15/11 lúc 14:00"))
        assertEquals("2027-01-03", day("3 Jan 9am"))
        assertEquals("2027-01-03", day("9:00 3 tháng 1"))
        assertEquals("2025-11-15", day("14:00 15/11/2025"))
        val dayMs = 86_400_000L
        val chat = page("chat", "Nha khoa Minh Tâm", "Hẹn 14:30 ngày mai", time = 100 * dayMs)
        assertNotNull(cue(page("web", "Nha khoa Minh Tâm", time = 101 * dayMs), chat))
        assertNull(cue(page("web", "Nha khoa Minh Tâm", time = 110 * dayMs), chat))
    }

    @Test fun aPlaceNeedsTheNumberBesideIt() {
        assertNull(cue(page("web", "Hồ Chí Minh"), page("shop", "Hồ Chí Minh", "Mở cửa", "Miễn phí", "Gọi 0912 345 678")))
        assertNotNull(cue(page("web", "Hồ Chí Minh"), page("shop", "Hồ Chí Minh", "Gọi 0912 345 678")))
    }

    @Test fun longPagesAndCountdowns() {
        val a = page("mail", "Vé của bạn", "Còn 04:59", "Mã đặt chỗ: XKQWRT")
        assertEquals(listOf("Vé của bạn", "Mã đặt chỗ: XKQWRT", "Còn 04:58"), page("mail", "Vé của bạn", "Còn 04:58").after(a).lines)
        var m = page("web", *(1..200).map { "line a$it" }.toTypedArray())
        for (n in 2..6) m = page("web", *(1..200).map { "line ${'a' + n}$it" }.toTypedArray()).after(m)
        assertEquals(Moment.MOST_KEPT, m.lines.size)
        assertEquals("line a1", m.lines.first())
        assertEquals("line g200", m.lines.last())
    }

    @Test fun findsWhatIsOnTheScreen() {
        var asked = 0
        fun parts(count: Int, shown: IntRange, blank: Set<Int> = emptySet()): List<Int>? {
            asked = 0
            return Nearby.parts(count) { i -> asked++; if (i in blank) null else if (i < shown.first) -1 else if (i > shown.last) 1 else 0 }
        }
        for (shown in listOf(0..25, 2000..2030, 4980..4999)) {
            assertTrue("$shown", parts(5000, shown)!!.containsAll(shown.toList()))
            assertTrue("$shown asked $asked", asked < 80)
        }
        assertTrue(parts(5000, 2000..2030)!!.containsAll(listOf(0, 4999)))
        assertTrue(parts(5000, 2000..2030, setOf(2499, 2500, 2010))!!.containsAll((2000..2009) + (2011..2030)))
        assertNull("nothing says where it is", parts(5000, 2000..2030, (0..4999).toSet()))
        assertNull("few", parts(20, 3..5))
        assertEquals("a gap", 20, parts(5000, 3000..2999)!!.count { it < 10 || it > 4989 })
    }

    @Test fun waitsForAFlickToEnd() {
        val flick = Nearby.Looks()
        assertEquals("still moving", 10, generateSequence { flick.again(false) }.takeWhile { it }.count())
        assertEquals("standing", 2, generateSequence { flick.again(true) }.takeWhile { it }.count())
        assertTrue(flick.again(true)); flick.found()
        assertEquals("from the start again", 2, generateSequence { flick.again(true) }.takeWhile { it }.count())
    }

    @Test fun lastWeek() {
        val monday = java.time.LocalDate.of(2026, 12, 28)
        assertEquals(Search(listOf("ve"), 7, 1), Search.of("vé tuần trước", monday))
        assertEquals(Search(listOf("ticket"), 10, 4), Search.of("ticket last week", monday.plusDays(3)))
        assertEquals(Search(listOf("ve"), 0, 0), Search.of("vé tuần này", monday))
    }

    @Test fun secureFolder() {
        val chat = window("81810180")
        assertFalse(Protected.on("x\n" + chat.replace(" u0 ", " u95 ")))
        assertTrue(Protected.on("x\n" + chat.replace(" u0 ", " u150 ")))
        assertTrue(Protected.on("x\n" + chat.replace(" u0 ", " ")))
    }

    @Test fun searches() {
        assertEquals(Search(listOf("ma", "dat", "cho"), 1, 1), Search.of("mã đặt chỗ hôm qua ở đâu"))
        assertEquals(Search(listOf("wifi", "cafe")), Search.of("what is the wifi of the cafe"))
        assertEquals(Search(emptyList(), 0, 0), Search.of("hôm nay"))
        assertEquals("Booking reference: XKQWPZ", Search.of("booking ref").line(page("mail", "Your booking", "Booking reference: XKQWPZ")))
    }

    @Test fun namesOfScreenshots() {
        assertEquals("Chrome", Moment.app("Screenshot_20261225_101500_Chrome.jpg"))
        assertEquals("Screenshot", Moment.app("Screenshot 2026.png"))
    }
}
