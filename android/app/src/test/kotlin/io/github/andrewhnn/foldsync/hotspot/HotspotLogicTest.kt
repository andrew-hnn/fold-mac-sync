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
    fun stateBody_saysWhoTurnedItOn() {
        assertEquals("mac", HotspotMessages.stateBody(HotspotStatus(on = true)).getString("by"))
        assertEquals("phone", HotspotMessages.stateBody(HotspotStatus(on = true, byPhone = true)).getString("by"))
        assertFalse(HotspotMessages.stateBody(HotspotStatus(on = false, byPhone = true)).has("by"))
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

    @Test
    fun apState_derive() {
        // The Fold: AP up on swlan0 with a client while the state API said otherwise.
        assertEquals(ApState.ENABLED, ApState.derive(ApState.DISABLED, null, ifaceUp = true))
        assertEquals(ApState.ENABLED, ApState.derive(null, null, ifaceUp = true))
        assertEquals(ApState.ENABLED, ApState.derive(ApState.ENABLED, null, ifaceUp = false))
        assertEquals(ApState.ENABLED, ApState.derive(ApState.DISABLED, true, ifaceUp = false))
        assertEquals(ApState.ENABLING, ApState.derive(ApState.ENABLING, null, ifaceUp = false))
        assertEquals(ApState.DISABLED, ApState.derive(ApState.DISABLED, false, ifaceUp = false))
        assertEquals(ApState.DISABLED, ApState.derive(null, false, ifaceUp = false))
        assertEquals(ApState.UNKNOWN, ApState.derive(null, null, ifaceUp = false))
        assertEquals(ApState.UNKNOWN, ApState.derive(-1, null, ifaceUp = false))
    }

    @Test
    fun apOffDebounce_ridesOutRestarts() {
        val d = ApOffDebounce(graceMs = 20_000)
        assertFalse(d.onReading(ApState.ENABLED, 0))
        assertFalse(d.suspect)
        // AP restart: disabling, disabled, enabling, enabled within the grace period.
        assertFalse(d.onReading(ApState.DISABLING, 30_000))
        assertTrue(d.suspect)
        assertFalse(d.onReading(ApState.DISABLED, 33_000))
        assertFalse(d.onReading(ApState.ENABLING, 36_000))
        assertFalse(d.suspect)
        assertFalse(d.onReading(ApState.ENABLED, 39_000))
        // Really off: reported once it stayed off for the grace period.
        assertFalse(d.onReading(ApState.DISABLED, 60_000))
        assertFalse(d.onReading(ApState.UNKNOWN, 70_000)) // unknown resets, doesn't count as off
        assertFalse(d.onReading(ApState.DISABLED, 71_000))
        assertFalse(d.onReading(ApState.DISABLED, 90_999))
        assertTrue(d.onReading(ApState.DISABLED, 91_000))
        d.reset()
        assertFalse(d.suspect)
    }

    @Test
    fun ieWatchdog_atMostTwoReapplies() {
        val w = IeWatchdog()
        assertEquals(IeWatchdog.Action.NONE, w.onCheck(present = true))
        assertEquals(IeWatchdog.Action.REAPPLY, w.onCheck(present = false))
        assertFalse(w.exhausted)
        assertEquals(IeWatchdog.Action.NONE, w.onCheck(present = true)) // stuck
        assertEquals(IeWatchdog.Action.REAPPLY, w.onCheck(present = false)) // stripped again after a restart
        assertTrue(w.exhausted)
        assertEquals(IeWatchdog.Action.NONE, w.onCheck(present = false))
        assertEquals(2, w.reapplies)
        w.reset()
        assertEquals(IeWatchdog.Action.REAPPLY, w.onCheck(present = false))
    }

    @Test
    fun vendorIeSetters_onlyInformationElementLists() {
        val ie = VendorIeSetters.IE_TYPE
        fun c(name: String, params: List<String>, el: String?) = VendorIeSetters.Candidate(name, params, el)
        // The SDK 37 trap: setVendorData(List<OuiKeyedData>).
        assertFalse(VendorIeSetters.isExtraIeSetter(c("setVendorData", listOf("java.util.List"), "android.net.wifi.OuiKeyedData")))
        // The primary setter is called separately.
        assertFalse(VendorIeSetters.isExtraIeSetter(c("setVendorElements", listOf("java.util.List"), ie)))
        // Raw List: element type unknown.
        assertFalse(VendorIeSetters.isExtraIeSetter(c("semSetVendorElements", listOf("java.util.List"), null)))
        // Wrong shape.
        assertFalse(VendorIeSetters.isExtraIeSetter(c("semSetVendorElements", listOf("java.util.List", "int"), ie)))
        assertFalse(VendorIeSetters.isExtraIeSetter(c("setVendorSpecific", listOf("byte[]"), null)))
        assertFalse(VendorIeSetters.isExtraIeSetter(c("setChannels", listOf("java.util.List"), ie)))
        // A Samsung List<InformationElement> setter qualifies.
        assertTrue(VendorIeSetters.isExtraIeSetter(c("semSetVendorElements", listOf("java.util.List"), ie)))
        assertTrue(VendorIeSetters.isExtraIeSetter(c("setVendorIes", listOf("java.util.Collection"), "android/net/wifi/ScanResult\$InformationElement")))
    }

    @Test
    fun tetherResult_namesAndAcceptance() {
        assertEquals("NO_ERROR", TetherResult.name(0))
        assertEquals("SOFT_AP_CALLBACK_PENDING", TetherResult.name(18))
        assertEquals("DUPLICATE_REQUEST", TetherResult.name(19))
        assertEquals("UNKNOWN(99)", TetherResult.name(99))
        assertEquals("VENDOR_X", TetherResult.name(18, mapOf(18 to "VENDOR_X")))
        assertTrue(TetherResult.startAccepted(0))
        assertTrue(TetherResult.startAccepted(18))
        assertTrue(TetherResult.startAccepted(19))
        assertFalse(TetherResult.startAccepted(14))
        assertFalse(TetherResult.startAccepted(5))
        assertFalse(TetherResult.startAccepted(-1))
    }
}
