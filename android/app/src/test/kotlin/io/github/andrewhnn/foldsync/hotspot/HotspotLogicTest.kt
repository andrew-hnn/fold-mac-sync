package io.github.andrewhnn.foldsync.hotspot

import io.github.andrewhnn.foldsync.protocol.Message
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HotspotLogicTest {

    private fun hex(s: String) = s.chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    @Test
    fun appleIe_bytes() {
        val ie = AppleIe.element
        assertEquals(221, ie.id)
        assertEquals(0, ie.idExt)
        assertArrayEquals(hex("0017F206010103010000"), ie.bytes)
        // As it appears in the beacon: DD (id) 0A (length) + payload.
        val beacon = byteArrayOf(ie.id.toByte(), ie.bytes.size.toByte()) + ie.bytes
        assertArrayEquals(hex("DD0A0017F206010103010000"), beacon)
        // payload() hands out copies.
        AppleIe.payload()[0] = 9
        assertArrayEquals(hex("0017F206010103010000"), AppleIe.payload())
    }

    @Test
    fun merge_addsWhenMissing() {
        assertEquals(listOf(AppleIe.element), AppleIe.merge(emptyList()))
        val other = Ie(221, 0, hex("0050F204104A0001"))
        assertEquals(listOf(other, AppleIe.element), AppleIe.merge(listOf(other)))
    }

    @Test
    fun merge_noopWhenPresent() {
        val other = Ie(221, 0, hex("001122"))
        assertNull(AppleIe.merge(listOf(other, Ie(221, 0, hex("0017F206010103010000")))))
        assertTrue(AppleIe.isPresent(listOf(AppleIe.element)))
    }

    @Test
    fun merge_replacesOtherAppleType6() {
        val stale = Ie(221, 0, hex("0017F2060101"))
        val appleOtherType = Ie(221, 0, hex("0017F20A01"))
        val merged = AppleIe.merge(listOf(stale, appleOtherType))!!
        assertEquals(listOf(appleOtherType, AppleIe.element), merged)
        assertFalse(AppleIe.isAppleHotspot(appleOtherType))
        assertTrue(AppleIe.isAppleHotspot(stale))
        // Same payload under a different element id is not ours.
        assertFalse(AppleIe.isPresent(listOf(Ie(10, 0, AppleIe.payload()))))
    }

    @Test
    fun stateBody_on_includesPass() {
        val msg = HotspotMessages.state("fold", HotspotStatus(on = true, ssid = "Fold", pass = "secret123"), 5L)
        assertEquals(Message.T_HOTSPOT_STATE, msg.t)
        assertEquals("hotspot_state", msg.t)
        assertEquals(5L, msg.ts)
        val parsed = Message.parse(msg.toBytes())!!
        assertTrue(parsed.body.getBoolean("on"))
        assertEquals("Fold", parsed.body.getString("ssid"))
        assertEquals("secret123", parsed.body.getString("pass"))
        assertTrue(parsed.body.isNull("error"))
    }

    @Test
    fun stateBody_off_omitsPass() {
        val b = HotspotMessages.stateBody(HotspotStatus(on = false, ssid = "Fold", pass = "secret123", error = "x".repeat(500)))
        assertFalse(b.getBoolean("on"))
        assertFalse(b.has("pass"))
        assertEquals("", b.getString("ssid"))
        assertEquals(HotspotMessages.ERROR_MAX, b.getString("error").length)
        assertFalse(b.toString().contains("secret"))
    }

    @Test
    fun parseRequest() {
        assertEquals(true, HotspotMessages.parseRequest(JSONObject("""{"on":true}""")))
        assertEquals(false, HotspotMessages.parseRequest(JSONObject("""{"on":false}""")))
        assertNull(HotspotMessages.parseRequest(JSONObject("""{"on":"true"}""")))
        assertNull(HotspotMessages.parseRequest(JSONObject("{}")))
        assertEquals("hotspot", Message.T_HOTSPOT)
    }

    @Test
    fun autoOff_linkLost() {
        val p = AutoOffPolicy()
        p.onStarted(0, linkUp = true)
        p.onClients(true, 0)
        p.onLink(false, 1_000)
        assertNull(p.check(1_000 + AutoOffPolicy.LINK_LOST_MS - 1))
        assertEquals(AutoOffPolicy.Reason.LINK_LOST, p.check(1_000 + AutoOffPolicy.LINK_LOST_MS))
        // Link back in time resets it.
        val q = AutoOffPolicy()
        q.onStarted(0, linkUp = true)
        q.onLink(false, 0)
        q.onLink(true, 60_000)
        q.onClients(true, 60_000)
        assertNull(q.check(AutoOffPolicy.LINK_LOST_MS + 5_000))
        // A repeated "down" keeps the first loss time.
        val r = AutoOffPolicy()
        r.onStarted(0, linkUp = true)
        r.onLink(false, 0)
        r.onLink(false, 100_000)
        assertEquals(AutoOffPolicy.Reason.LINK_LOST, r.check(AutoOffPolicy.LINK_LOST_MS))
    }

    @Test
    fun autoOff_idle() {
        val p = AutoOffPolicy()
        p.onStarted(0, linkUp = true)
        p.onClients(false, 30_000)
        assertNull(p.check(AutoOffPolicy.IDLE_MS - 1))
        assertEquals(AutoOffPolicy.Reason.IDLE, p.check(AutoOffPolicy.IDLE_MS))
        p.onClients(true, AutoOffPolicy.IDLE_MS)
        assertNull(p.check(AutoOffPolicy.IDLE_MS + 60_000))
        assertEquals(AutoOffPolicy.Reason.IDLE, p.check(2 * AutoOffPolicy.IDLE_MS))
    }

    @Test
    fun autoOff_capWhenUnmeasurable() {
        val p = AutoOffPolicy()
        p.onStarted(0, linkUp = true)
        p.onClients(null, 30_000)
        assertNull(p.check(AutoOffPolicy.IDLE_MS + 1))
        assertEquals(AutoOffPolicy.Reason.CAP, p.check(AutoOffPolicy.CAP_MS))
    }

    @Test
    fun probe_ifaceAndNeighbours() {
        assertTrue(ApProbe.isApIface("swlan0"))
        assertTrue(ApProbe.isApIface("wlan1"))
        assertTrue(ApProbe.isApIface("ap0"))
        assertFalse(ApProbe.isApIface("wlan0"))
        assertFalse(ApProbe.isApIface("rmnet_data0"))
        val out = """
            192.168.43.12 lladdr aa:bb:cc:dd:ee:01 REACHABLE
            192.168.43.13 lladdr aa:bb:cc:dd:ee:02 STALE
            192.168.43.14 lladdr aa:bb:cc:dd:ee:03 router DELAY
            192.168.43.15  FAILED
            fe80::1 lladdr aa:bb:cc:dd:ee:04 PROBE
        """.trimIndent()
        assertEquals(3, ApProbe.activeNeighbours(out))
        assertEquals(0, ApProbe.activeNeighbours(""))
    }
}
