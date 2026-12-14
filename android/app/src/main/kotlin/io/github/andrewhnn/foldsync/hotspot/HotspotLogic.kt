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

/**
 * What the Fold reports in `hotspot_state`. [pass] is only sent while [on]. [byPhone]: it was turned on on the
 * phone, not by the Mac, so the Mac only shows it (and [pass] is left out unless the Mac asked for the hotspot).
 */
data class HotspotStatus(
    val on: Boolean,
    val ssid: String = "",
    val pass: String = "",
    val error: String? = null,
    val byPhone: Boolean = false,
)

object HotspotMessages {
    const val ERROR_MAX = 200

    fun stateBody(s: HotspotStatus): JSONObject {
        val o = JSONObject()
            .put("on", s.on)
            .put("ssid", if (s.on) s.ssid else "")
            .put("error", s.error?.take(ERROR_MAX) ?: JSONObject.NULL)
        if (s.on) o.put("pass", s.pass).put("by", if (s.byPhone) "phone" else "mac")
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

/**
 * Soft AP state from several sources, because one alone proved unreliable on the Fold (One UI 9):
 * IWifiManager.getWifiApEnabledState, a Samsung/legacy isWifiApEnabled, and the AP interface (swlan0) being up.
 * Values are WifiManager.WIFI_AP_STATE_* (10 disabling, 11 disabled, 12 enabling, 13 enabled, 14 failed).
 */
object ApState {
    const val UNKNOWN = -1
    const val DISABLING = 10
    const val DISABLED = 11
    const val ENABLING = 12
    const val ENABLED = 13
    const val FAILED = 14

    /** Any positive source wins: an AP that is up with a client is on, whatever one API says. */
    fun derive(enabledState: Int?, isApEnabled: Boolean?, ifaceUp: Boolean): Int = when {
        enabledState == ENABLED || isApEnabled == true || ifaceUp -> ENABLED
        enabledState != null && enabledState >= 0 -> enabledState
        isApEnabled == false -> DISABLED
        else -> UNKNOWN
    }

    fun isOnOrComing(state: Int) = state == ENABLED || state == ENABLING
}

/**
 * Decides that a hotspot FoldSync turned on has really gone off. The AP restarts by itself (One UI rewrites
 * the config and restarts it ~30 s after start; our vendor-element re-apply can restart it too), so a
 * single non-enabled reading is not enough: it has to stay off for [graceMs]. Unknown readings don't count.
 */
class ApOffDebounce(private val graceMs: Long = GRACE_MS) {
    companion object {
        const val GRACE_MS = 10_000L
    }

    private var offSince: Long? = null

    /** Returns true when the AP has been off for [graceMs]. */
    fun onReading(state: Int, now: Long): Boolean {
        if (state == ApState.UNKNOWN || ApState.isOnOrComing(state)) {
            offSince = null
            return false
        }
        val since = offSince ?: now.also { offSince = it }
        return now - since >= graceMs
    }

    /** True while an off reading is waiting out the grace period (poll faster then). */
    val suspect: Boolean get() = offSince != null

    fun reset() {
        offSince = null
    }
}

/**
 * Keeps the Apple vendor element in the soft AP config for one hotspot session. One UI drops it from the
 * config ~0.5 s after tethering starts. Checks [CHECK_DELAY_MS] after the AP is up; if missing, re-applies it
 * (at most [MAX_REAPPLIES] times per session, so it can't loop) and checks again after [CHECK_DELAY_MS].
 */
class IeWatchdog(private val maxReapplies: Int = MAX_REAPPLIES) {
    companion object {
        const val CHECK_DELAY_MS = 5_000L
        const val MAX_REAPPLIES = 2
    }

    enum class Action { NONE, REAPPLY }

    var reapplies = 0
        private set

    /** The live config was read: [present] = Apple element there. */
    fun onCheck(present: Boolean): Action {
        if (present || reapplies >= maxReapplies) return Action.NONE
        reapplies++
        return Action.REAPPLY
    }

    /** A re-apply was attempted and the next check is due: true if more re-applies may follow. */
    val exhausted: Boolean get() = reapplies >= maxReapplies

    fun reset() {
        reapplies = 0
    }
}

/**
 * Picks extra vendor-element setters on SoftApConfiguration.Builder (beyond setVendorElements) that may be
 * fed our elements. Only a one-parameter List<ScanResult.InformationElement> setter qualifies: on SDK 37
 * setVendorData(List<OuiKeyedData>) also matches "vendor" + List, and handing it InformationElements makes
 * the config unparcelable (BadParcelableException in setSoftApConfiguration). A raw List (no generic
 * signature) is rejected too, since its element type can't be checked.
 */
object VendorIeSetters {
    const val PRIMARY = "setVendorElements"
    const val IE_TYPE = "android.net.wifi.ScanResult\$InformationElement"
    private val LIST_TYPES = setOf("java.util.List", "java.util.Collection", "java.lang.Iterable")

    /** [rawParams]: parameter class names; [elementType]: the single parameter's generic type argument, if any. */
    class Candidate(val name: String, val rawParams: List<String>, val elementType: String?)

    fun isExtraIeSetter(c: Candidate): Boolean =
        c.name != PRIMARY && c.name.contains("vendor", ignoreCase = true) &&
            c.rawParams.size == 1 && c.rawParams[0] in LIST_TYPES &&
            c.elementType?.replace('/', '.') == IE_TYPE
}

/**
 * TetheringManager.TETHER_ERROR_* codes (the IIntResultListener result of startTethering/stopTethering).
 * Names are also read from the runtime class where it has them; this table is the fallback.
 * 18 (SOFT_AP_CALLBACK_PENDING, hidden, "never used outside Tethering.java") leaks to the caller on One UI 9 /
 * SDK 37: the Wi-Fi start was accepted and its real outcome comes from the soft AP callback, so the AP is starting.
 */
object TetherResult {
    const val NO_ERROR = 0
    const val SOFT_AP_CALLBACK_PENDING = 18
    const val DUPLICATE_REQUEST = 19

    private val NAMES = mapOf(
        0 to "NO_ERROR",
        1 to "UNKNOWN_IFACE",
        2 to "SERVICE_UNAVAIL",
        3 to "UNSUPPORTED",
        4 to "UNAVAIL_IFACE",
        5 to "INTERNAL_ERROR",
        6 to "TETHER_IFACE_ERROR",
        7 to "UNTETHER_IFACE_ERROR",
        8 to "ENABLE_FORWARDING_ERROR",
        9 to "DISABLE_FORWARDING_ERROR",
        10 to "IFACE_CFG_ERROR",
        11 to "PROVISIONING_FAILED",
        12 to "DHCPSERVER_ERROR",
        13 to "ENTITLEMENT_UNKNOWN",
        14 to "NO_CHANGE_TETHERING_PERMISSION",
        15 to "NO_ACCESS_TETHERING_PERMISSION",
        16 to "UNKNOWN_TYPE",
        17 to "BLUETOOTH_SERVICE_PENDING",
        18 to "SOFT_AP_CALLBACK_PENDING",
        19 to "DUPLICATE_REQUEST",
    )

    /** [runtime]: code -> name read from TetheringManager on the device (wins over the table). */
    fun name(code: Int, runtime: Map<Int, String> = emptyMap()): String = runtime[code] ?: NAMES[code] ?: "UNKNOWN($code)"

    /** startTethering accepted: the AP is up or coming (pending soft AP callback, or a request already in flight). */
    fun startAccepted(code: Int): Boolean =
        code == NO_ERROR || code == SOFT_AP_CALLBACK_PENDING || code == DUPLICATE_REQUEST
}
