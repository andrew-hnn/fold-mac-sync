package io.github.andrewhnn.foldsync.notif

import io.github.andrewhnn.foldsync.notif.NotifFilter.Result
import io.github.andrewhnn.foldsync.protocol.Message
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

class NotifLogicTest {

    private fun check(
        pkg: String = "com.whatsapp",
        ongoing: Boolean = false,
        fgs: Boolean = false,
        summary: Boolean = false,
        importance: Int = 3, // IMPORTANCE_DEFAULT
        title: String? = "Alice",
        text: String? = "hi",
        master: Boolean = true,
        app: Boolean = true,
    ) = NotifFilter.check(pkg, "io.github.andrewhnn.foldsync", ongoing, fgs, summary, importance, title, text, master, app)

    @Test
    fun filter_mirrorsNormal() {
        assertEquals(Result.MIRROR, check())
        assertEquals(Result.MIRROR, check(importance = 4)) // HIGH
        assertEquals(Result.MIRROR, check(importance = NotifFilter.IMPORTANCE_UNSPECIFIED))
        assertEquals(Result.MIRROR, check(title = null))
        assertEquals(Result.MIRROR, check(text = ""))
    }

    @Test
    fun filter_skipsPerSpec() {
        assertEquals(Result.OWN_APP, check(pkg = "io.github.andrewhnn.foldsync"))
        assertEquals(Result.ONGOING, check(ongoing = true))
        assertEquals(Result.ONGOING, check(fgs = true))
        assertEquals(Result.GROUP_SUMMARY, check(summary = true))
        assertEquals(Result.LOW_IMPORTANCE, check(importance = NotifFilter.IMPORTANCE_LOW))
        assertEquals(Result.LOW_IMPORTANCE, check(importance = NotifFilter.IMPORTANCE_MIN))
        assertEquals(Result.LOW_IMPORTANCE, check(importance = NotifFilter.IMPORTANCE_NONE))
        assertEquals(Result.EMPTY, check(title = null, text = null))
        assertEquals(Result.EMPTY, check(title = " ", text = ""))
        assertEquals(Result.MASTER_OFF, check(master = false))
        assertEquals(Result.APP_OFF, check(app = false))
    }

    @Test
    fun filter_userVisibleApps() {
        assertTrue(NotifFilter.isUserVisibleApp(Result.MIRROR))
        assertTrue(NotifFilter.isUserVisibleApp(Result.APP_OFF))
        assertTrue(NotifFilter.isUserVisibleApp(Result.MASTER_OFF))
        assertFalse(NotifFilter.isUserVisibleApp(Result.ONGOING))
        assertFalse(NotifFilter.isUserVisibleApp(Result.OWN_APP))
    }

    @Test
    fun pickText_prefersLastMessageThenBigText() {
        assertEquals("Bob: see you", NotifMessages.pickText("2 new messages", "big", "Bob", "see you"))
        assertEquals("see you", NotifMessages.pickText("t", null, null, "see you"))
        assertEquals("long body", NotifMessages.pickText("short", "long body", null, null))
        assertEquals("short", NotifMessages.pickText("short", " ", null, ""))
        assertEquals("", NotifMessages.pickText(null, null, null, null))
    }

    @Test
    fun notifMessage_body() {
        val c = NotifContent("0|com.whatsapp|1|null|10123", "com.whatsapp", "WhatsApp", "Alice", "Alice: hi",
            sub = "2 new", conv = true, postedAt = 1765300000000)
        val icon = NotifMessages.encodeIcon(byteArrayOf(1, 2, 3))
        val m = NotifMessages.notif("fold-id", c, icon, nowMs = 42)
        val p = Message.parse(m.toBytes())!!
        assertEquals("notif", p.t)
        assertEquals("fold-id", p.from)
        assertEquals(42L, p.ts)
        val b = p.body
        assertEquals("0|com.whatsapp|1|null|10123", b.getString("key"))
        assertEquals("com.whatsapp", b.getString("pkg"))
        assertEquals("WhatsApp", b.getString("app"))
        assertEquals("Alice", b.getString("title"))
        assertEquals("Alice: hi", b.getString("text"))
        assertEquals(1765300000000L, b.getLong("postedAt"))
        assertEquals("2 new", b.getString("sub"))
        assertTrue(b.getBoolean("conv"))
        assertEquals("AQID", b.getString("icon"))
    }

    @Test
    fun notifMessage_omitsOptionalFieldsAndTruncates() {
        val c = NotifContent("k", "p", "App", "t".repeat(1000), "x".repeat(10_000), sub = " ", conv = false, postedAt = 1)
        val b = NotifMessages.body(c, null)
        assertFalse(b.has("sub"))
        assertFalse(b.has("conv"))
        assertFalse(b.has("icon"))
        assertEquals(NotifMessages.TITLE_MAX, b.getString("title").length)
        assertEquals(NotifMessages.TEXT_MAX, b.getString("text").length)
    }

    @Test
    fun dismissMessage() {
        val p = Message.parse(NotifMessages.dismiss("fold-id", "k1").toBytes())!!
        assertEquals("notif_dismiss", p.t)
        assertEquals("k1", p.body.getString("key"))
    }

    @Test
    fun encodeIcon_capsSize() {
        val ok = ByteArray(NotifMessages.ICON_MAX_BYTES) { 7 }
        assertEquals(Base64.getEncoder().encodeToString(ok), NotifMessages.encodeIcon(ok))
        assertNull(NotifMessages.encodeIcon(ByteArray(NotifMessages.ICON_MAX_BYTES + 1)))
        assertNull(NotifMessages.encodeIcon(ByteArray(0)))
        assertNull(NotifMessages.encodeIcon(null))
    }

    @Test
    fun throttle_dropsIdenticalRepostWithinOneSecond() {
        val t = NotifThrottle()
        assertFalse(t.shouldDrop("k", "a", "b", 1_000))
        assertTrue(t.shouldDrop("k", "a", "b", 1_999))
        assertFalse(t.shouldDrop("k", "a", "changed", 1_999)) // content changed: sent
        assertFalse(t.shouldDrop("k", "a", "changed", 3_000)) // window passed
        assertFalse(t.shouldDrop("other", "a", "changed", 3_000)) // different key
        t.forget("k")
        assertFalse(t.shouldDrop("k", "a", "changed", 3_001))
    }

    @Test
    fun boundedKeySet_evictsOldest() {
        val s = BoundedKeySet(3)
        listOf("a", "b", "c").forEach(s::add)
        s.add("a") // refresh a
        s.add("d") // evicts b
        assertFalse("b" in s)
        assertTrue("a" in s && "c" in s && "d" in s)
        assertEquals(3, s.size)
        assertTrue(s.remove("a"))
        assertFalse(s.remove("a"))
    }
}
