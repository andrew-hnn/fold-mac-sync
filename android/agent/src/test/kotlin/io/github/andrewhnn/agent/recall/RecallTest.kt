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
