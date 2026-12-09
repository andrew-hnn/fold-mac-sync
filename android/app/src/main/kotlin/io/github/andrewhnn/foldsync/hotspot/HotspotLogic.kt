package io.github.andrewhnn.foldsync.hotspot

import io.github.andrewhnn.foldsync.protocol.Message
import org.json.JSONObject

/**
 * Pure instant-hotspot logic (no Android types) so it runs in JVM unit tests.
 * Spec: docs/protocol.md, "Hotspot".
 */

/** One beacon information element (ScanResult.InformationElement without the Android type). */
class Ie(val id: Int, val idExt: Int, val bytes: ByteArray) {
    override fun equals(other: Any?): Boolean =
        other is Ie && other.id == id && other.idExt == idExt && other.bytes.contentEquals(bytes)

    override fun hashCode(): Int = (id * 31 + idExt) * 31 + bytes.contentHashCode()

    override fun toString(): String = "Ie($id/$idExt, ${bytes.joinToString("") { "%02X".format(it) }})"
}

object AppleIe {
    /** Vendor Specific element id. */
    const val EID_VSA = 221

    /** Apple OUI 00:17:F2, type 06 + data 01 01 03 01 00 00: macOS lists the network under "Personal Hotspot". */
    private val PAYLOAD = byteArrayOf(0x00, 0x17, 0xF2.toByte(), 0x06, 0x01, 0x01, 0x03, 0x01, 0x00, 0x00)

    fun payload(): ByteArray = PAYLOAD.copyOf()

    val element: Ie get() = Ie(EID_VSA, 0, payload())

    fun isPresent(elements: List<Ie>): Boolean = elements.any { it == element }

    /**
     * [elements] with the Apple element added, or null if it is already there (no write needed).
     * Other vendor elements are kept in order. Another Apple-OUI type-06 element with different
     * data (e.g. from an older build) is replaced, so the beacon never carries two.
     */
    fun merge(elements: List<Ie>): List<Ie>? {
        if (isPresent(elements)) return null
        val kept = elements.filterNot { isAppleHotspot(it) }
        return kept + element
    }

    /** Apple OUI + type 06 (any data). */
    fun isAppleHotspot(ie: Ie): Boolean =
        ie.id == EID_VSA && ie.bytes.size >= 4 &&
            ie.bytes[0] == PAYLOAD[0] && ie.bytes[1] == PAYLOAD[1] && ie.bytes[2] == PAYLOAD[2] && ie.bytes[3] == PAYLOAD[3]
}

/** What the Fold reports in `hotspot_state`. [pass] is only sent while [on]. */
data class HotspotStatus(val on: Boolean, val ssid: String = "", val pass: String = "", val error: String? = null)

object HotspotMessages {
    const val ERROR_MAX = 200

    fun stateBody(s: HotspotStatus): JSONObject {
        val o = JSONObject()
            .put("on", s.on)
            .put("ssid", if (s.on) s.ssid else "")
            .put("error", s.error?.take(ERROR_MAX) ?: JSONObject.NULL)
        if (s.on) o.put("pass", s.pass)
        return o
    }

    fun state(from: String, s: HotspotStatus, nowMs: Long = System.currentTimeMillis()) =
        Message.new(Message.T_HOTSPOT_STATE, from, stateBody(s), nowMs)

    /** `on` of a Mac -> Fold `hotspot` body, or null if it is missing or not a boolean. */
    fun parseRequest(body: JSONObject): Boolean? = when (val v = body.opt("on")) {
        is Boolean -> v
        else -> null
    }
}

/**
 * Auto-off rules for a hotspot the Mac turned on. Times are elapsedRealtime ms. Never turns anything on.
 *  - BLE link to the Mac lost for [LINK_LOST_MS].
 *  - No client for [IDLE_MS] (when client activity can be measured).
 *  - [CAP_MS] since start when client activity can't be measured at all.
 */
class AutoOffPolicy {
    companion object {
        const val LINK_LOST_MS = 2 * 60 * 1000L
        const val IDLE_MS = 10 * 60 * 1000L
        const val CAP_MS = 60 * 60 * 1000L
    }

    enum class Reason { LINK_LOST, IDLE, CAP }

    private var startedAt = 0L
    private var lastClientAt = 0L
    private var linkLostAt: Long? = null
    /** True once any measurement of clients succeeded since start. */
    private var measurable = false

    fun onStarted(now: Long, linkUp: Boolean) {
        startedAt = now
        lastClientAt = now
        linkLostAt = if (linkUp) null else now
        measurable = false
    }

    fun onLink(up: Boolean, now: Long) {
        linkLostAt = if (up) null else (linkLostAt ?: now)
    }

    /** [active] = a client was seen (traffic or a reachable neighbour); null = can't tell. */
    fun onClients(active: Boolean?, now: Long) {
        if (active == null) return
        measurable = true
        if (active) lastClientAt = now
    }

    fun check(now: Long): Reason? {
        linkLostAt?.let { if (now - it >= LINK_LOST_MS) return Reason.LINK_LOST }
        if (measurable) {
            if (now - lastClientAt >= IDLE_MS) return Reason.IDLE
        } else if (now - startedAt >= CAP_MS) {
            return Reason.CAP
        }
        return null
    }
}

/** Parsing helpers for the shell-side client probe (`ip neigh`, interface names). */
object ApProbe {
    private val ACTIVE_STATES = setOf("REACHABLE", "DELAY", "PROBE")

    /** Soft AP interface names seen on Samsung (swlan0), Pixel (wlan1/ap0) and AOSP. Not the station wlan0. */
    private val AP_IFACE = Regex("^(swlan\\d+|ap\\d+|ap_br_\\w+|softap\\d+|wlan[1-9]\\d*)$")

    fun isApIface(name: String): Boolean = AP_IFACE.matches(name)

    /**
     * Neighbours on the AP interface that are reachable now (REACHABLE/DELAY/PROBE). STALE entries
     * can linger indefinitely after a client leaves, so they don't count.
     */
    fun activeNeighbours(ipNeighOutput: String): Int = ipNeighOutput.lineSequence().count { line ->
        val tokens = line.trim().split(Regex("\\s+"))
        "lladdr" in tokens && tokens.last() in ACTIVE_STATES
    }
}
