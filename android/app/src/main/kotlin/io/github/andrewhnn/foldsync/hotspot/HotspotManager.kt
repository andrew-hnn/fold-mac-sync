package io.github.andrewhnn.foldsync.hotspot

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Log
import androidx.core.content.ContextCompat
import io.github.andrewhnn.foldsync.notif.NotifBridge
import io.github.andrewhnn.foldsync.shizuku.IClipService
import io.github.andrewhnn.foldsync.shizuku.ShizukuClipboard

/**
 * Instant hotspot (docs/protocol.md, "Hotspot"): turns the Fold's Wi-Fi hotspot on only when the
 * Mac asks, and off again when the Mac asks, the BLE link is gone for 2 minutes, or no client has
 * been active for 10 minutes (60-minute cap when client activity can't be measured). The work runs
 * as shell in the Shizuku UserService; without Shizuku the Mac gets an error.
 *
 * The Fold turns AirDrop off while its hotspot runs, so this never turns it on by itself and only
 * auto-offs a hotspot the Mac asked for. A hotspot turned on on the phone is reported too, so the Mac always
 * shows the real state: on every change (soft AP broadcasts) and whenever the Mac subscribes. Logs never contain the SSID or passphrase.
 *
 * State lives on one HandlerThread; public methods may be called from any thread.
 */
class HotspotManager(private val context: Context, private val shizuku: ShizukuClipboard, private val sink: NotifBridge.Sink) {

    companion object {
        private const val TAG = "FoldSyncHotspot"
        /** WifiManager.WIFI_AP_STATE_* */
        private const val AP_ENABLING = ApState.ENABLING
        private const val AP_ENABLED = ApState.ENABLED
        private const val AP_FAILED = ApState.FAILED
        private const val POLL_MS = 30_000L
        /** Poll interval while an off reading waits out [ApOffDebounce]'s grace period. */
        private const val SUSPECT_POLL_MS = 3_000L
        private const val ENABLE_WAIT_MS = 15_000L
        /** WifiManager.WIFI_AP_STATE_CHANGED_ACTION and its state extra (hidden constants). */
        private const val ACTION_AP_STATE = "android.net.wifi.WIFI_AP_STATE_CHANGED"
        private const val EXTRA_AP_STATE = "wifi_state"
        /** Sent by Tethering as well; a second trigger should a release hold back the first. */
        private const val ACTION_TETHER_STATE = "android.net.conn.TETHER_STATE_CHANGED"
        /** After the last broadcast: the AP interface needs a moment to come up or go away. */
        private const val SETTLE_MS = 1_500L
    }

    private enum class Phase { IDLE, STARTING, ON, STOPPING }

    private val thread = HandlerThread("FoldSyncHotspot").apply { start() }
    private val handler = Handler(thread.looper)
    private val policy = AutoOffPolicy()
    private val offDebounce = ApOffDebounce()
    private val ieWatchdog = IeWatchdog()

    @Volatile private var phase = Phase.IDLE
    /** `off` arrived while starting: stop as soon as the start finishes. */
    private var offAfterStart = false
    private var linkUp = false
    private var lastRx = -1L
    /** Last state sent (or meant to be sent) to the Mac; re-sent when it subscribes again. */
    private var lastState: HotspotStatus? = null
    @Volatile private var stopped = false

    private val poll = Runnable { pollNow() }
    private val check = Runnable { checkPolicy() }
    private val ieCheck = Runnable { checkIe() }
    /** A vendor-element check/re-apply is running on the Shizuku thread. */
    private var ieBusy = false

    /** Last state broadcast, used when Shizuku can't be asked. */
    private var broadcastState = ApState.UNKNOWN
    private val settled = Runnable { refresh() }
    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            if (stopped) return
            if (i.action == ACTION_AP_STATE) broadcastState = i.getIntExtra(EXTRA_AP_STATE, ApState.UNKNOWN)
            if (phase == Phase.ON) {
                // Went off (or restarts): look now instead of at the next poll.
                if (i.action == ACTION_AP_STATE && !ApState.isOnOrComing(broadcastState)) {
                    handler.removeCallbacks(poll)
                    handler.post(poll)
                }
                return
            }
            handler.removeCallbacks(settled)
            handler.postDelayed(settled, SETTLE_MS)
        }
    }

    init {
        val filter = IntentFilter(ACTION_AP_STATE).apply { addAction(ACTION_TETHER_STATE) }
        ContextCompat.registerReceiver(context, receiver, filter, null, handler, ContextCompat.RECEIVER_NOT_EXPORTED)
    }

    // ---- inputs ----

    /** `hotspot` from the Mac. */
    fun onRequest(on: Boolean) {
        handler.post { if (!stopped) if (on) turnOn() else turnOff("mac") }
    }

    /** The BLE link to the Mac went up (subscribed) or down. */
    fun onLink(up: Boolean) {
        handler.post {
            if (stopped || linkUp == up) return@post
            linkUp = up
            val now = SystemClock.elapsedRealtime()
            policy.onLink(up, now)
            if (!up && phase == Phase.ON) {
                handler.removeCallbacks(check)
                handler.postDelayed(check, AutoOffPolicy.LINK_LOST_MS + 1_000)
            }
        }
    }

    /** The Mac subscribed: tell it the current state. */
    fun resendCurrent() {
        handler.post {
            if (stopped) return@post
            if (phase == Phase.ON) lastState?.let { send(it) } else refresh(force = true)
        }
    }

    // ---- a hotspot the Mac did not start ----

    /**
     * Reports the hotspot's real state while it isn't ours, if it differs from what the Mac knows or with
     * [force]. [error] goes along (a stop that failed).
     */
    private fun refresh(force: Boolean = false, error: String? = null) {
        if (stopped || phase != Phase.IDLE || !sink.macSubscribed) return
        shizuku.withService { svc ->
            val info = svc?.let { info(it) }
            handler.post {
                if (stopped || phase != Phase.IDLE) return@post
                val on = (info?.let { apState(it) } ?: broadcastState) == AP_ENABLED
                val now = if (on) phoneStatus(info, error = error) else HotspotStatus(on = false, error = error)
                val last = lastState
                if (force || last == null || last.on != now.on || last.ssid != now.ssid || error != null) report(now)
            }
        }
    }

    /** A hotspot turned on on the phone. Its passphrase goes to the Mac only when the Mac asked to join. */
    private fun phoneStatus(info: Bundle?, withPass: Boolean = false, error: String? = null) = HotspotStatus(
        on = true,
        ssid = info?.getString("ssid").orEmpty(),
        pass = if (withPass) info?.getString("pass").orEmpty() else "",
        error = error,
        byPhone = true,
    )

    /**
     * SyncService is going away: turn off a hotspot the Mac asked for, then quit. Main thread, before
     * ShizukuClipboard.stop() so the stop call is queued ahead of the unbind.
     */
    fun shutdown() {
        if (stopped) return
        stopped = true
        runCatching { context.unregisterReceiver(receiver) }
        if (phase == Phase.ON || phase == Phase.STARTING || phase == Phase.STOPPING) {
            Log.i(TAG, "service stopping: turning hotspot off")
            shizuku.withService { svc -> svc?.let { runCatching { it.hotspotStop() } } }
        }
        handler.post {
            handler.removeCallbacksAndMessages(null)
            thread.quitSafely()
        }
    }

    // ---- on / off ----

    private fun turnOn() {
        when (phase) {
            Phase.ON -> { lastState?.let { send(it) }; return }
            Phase.STARTING -> { offAfterStart = false; return }
            Phase.STOPPING -> Unit // the Mac changed its mind; start after the stop (io thread is FIFO)
            Phase.IDLE -> Unit
        }
        if (!ShizukuClipboard.usable()) {
            Log.i(TAG, "on: Shizuku not available")
            report(HotspotStatus(on = false, error = "Shizuku is not running on the phone"))
            return
        }
        phase = Phase.STARTING
        offAfterStart = false
        shizuku.setHold(true)
        shizuku.withService { svc ->
            if (svc == null) {
                handler.post { startFinished(null, "Shizuku service unavailable") }
                return@withService
            }
            val before = info(svc)
            if (before != null && apState(before) == AP_ENABLED) {
                // Already turned on on the phone: let the Mac join, but leave it the user's (no auto-off).
                handler.post {
                    if (stopped || phase != Phase.STARTING) return@post
                    phase = Phase.IDLE
                    shizuku.setHold(false)
                    Log.i(TAG, "on: already on, started on the phone")
                    report(phoneStatus(before, withPass = true))
                    if (offAfterStart) turnOff("mac")
                }
                return@withService
            }
            val result = try {
                svc.hotspotStart() ?: "error null result"
            } catch (t: Throwable) {
                "error ${t.javaClass.simpleName}"
            }
            // startTethering returns before the AP is up; wait for ENABLED (or a failure).
            val deadline = SystemClock.elapsedRealtime() + ENABLE_WAIT_MS
            var info = info(svc)
            while (info != null && apState(info) != AP_ENABLED && apState(info) != AP_FAILED &&
                (result.startsWith("ok") || apState(info) == AP_ENABLING) &&
                SystemClock.elapsedRealtime() < deadline
            ) {
                Thread.sleep(500)
                info = info(svc)
            }
            handler.post { startFinished(info, result) }
        }
    }

    private fun startFinished(info: Bundle?, result: String) {
        if (stopped) return
        // Outcome only: result strings never carry the passphrase.
        Log.i(TAG, "on: $result apState=${info?.let { apState(it) }} (${info?.getString("apSrc")})")
        if (info != null && apState(info) == AP_ENABLED) {
            phase = Phase.ON
            lastRx = info.getLong("rx", -1L)
            offDebounce.reset()
            ieWatchdog.reset()
            ieBusy = false
            handler.removeCallbacks(ieCheck)
            handler.postDelayed(ieCheck, IeWatchdog.CHECK_DELAY_MS)
            policy.onStarted(SystemClock.elapsedRealtime(), linkUp)
            report(statusOf(info))
            schedulePoll()
            if (offAfterStart) turnOff("mac")
        } else {
            phase = Phase.IDLE
            shizuku.setHold(false)
            val why = when {
                info == null -> result.substringBefore(" | ").removePrefix("error").trim()
                apState(info) == AP_FAILED -> "Hotspot failed to start"
                result.startsWith("error") -> result.substringBefore(" | ").removePrefix("error").trim()
                else -> "Hotspot did not come up"
            }
            report(HotspotStatus(on = false, error = why))
        }
    }

    private fun turnOff(reason: String) {
        when (phase) {
            Phase.STARTING -> { offAfterStart = true; return }
            Phase.STOPPING -> return
            // Not ours, or already off. The Mac shows the phone's own hotspot as on, so its switch turns that
            // off too; auto-off never gets here (it needs Phase.ON).
            Phase.IDLE -> if (!ShizukuClipboard.usable()) {
                refresh(force = true, error = "Shizuku is not running on the phone")
                return
            }
            Phase.ON -> Unit
        }
        phase = Phase.STOPPING
        handler.removeCallbacks(poll)
        handler.removeCallbacks(check)
        handler.removeCallbacks(ieCheck)
        shizuku.withService { svc ->
            val result = try {
                if (svc != null && info(svc)?.let { apState(it) } == ApState.DISABLED) {
                    "ok already off"
                } else {
                    svc?.hotspotStop() ?: "error Shizuku service unavailable"
                }
            } catch (t: Throwable) {
                "error ${t.javaClass.simpleName}"
            }
            handler.post { stopFinished(reason, result) }
        }
    }

    private fun stopFinished(reason: String, result: String) {
        if (stopped) return
        Log.i(TAG, "off ($reason): $result")
        if (phase != Phase.STOPPING) return
        phase = Phase.IDLE
        shizuku.setHold(false)
        val error = if (result.startsWith("ok")) null else result.substringBefore(" | ").removePrefix("error").trim()
        // A failed stop may have left it on: report what is really there.
        if (error == null) report(HotspotStatus(on = false)) else refresh(force = true, error = error)
    }

    // ---- while on ----

    private fun schedulePoll() {
        handler.removeCallbacks(poll)
        handler.postDelayed(poll, if (offDebounce.suspect) SUSPECT_POLL_MS else POLL_MS)
    }

    private fun pollNow() {
        if (stopped || phase != Phase.ON) return
        shizuku.withService { svc ->
            val info = svc?.let { info(it) }
            handler.post { onPoll(info) }
        }
    }

    private fun onPoll(info: Bundle?) {
        if (stopped || phase != Phase.ON) return
        val now = SystemClock.elapsedRealtime()
        if (info != null) {
            val state = apState(info)
            val wasSuspect = offDebounce.suspect
            if (offDebounce.onReading(state, now)) {
                // Turned off on the phone (or by the system), and stayed off through the grace period.
                Log.i(TAG, "hotspot went off outside FoldSync (apState=$state, ${info.getString("apSrc")})")
                phase = Phase.IDLE
                handler.removeCallbacks(ieCheck)
                shizuku.setHold(false)
                report(HotspotStatus(on = false))
                return
            }
            if (offDebounce.suspect != wasSuspect) {
                Log.i(TAG, "poll: apState=$state (${info.getString("apSrc")}) suspect=${offDebounce.suspect}")
            }
            if (!info.getBoolean("ie", true) && !ieWatchdog.exhausted && !ieBusy && !handler.hasCallbacks(ieCheck)) {
                // The AP restarted (One UI does ~30 s after start) and the config lost the element again.
                Log.i(TAG, "poll: apple ie missing from config, checking")
                handler.postDelayed(ieCheck, IeWatchdog.CHECK_DELAY_MS)
            }
            val rx = info.getLong("rx", -1L)
            val neigh = info.getInt("neigh", -1)
            val active: Boolean? = when {
                rx >= 0 && lastRx >= 0 -> rx > lastRx || neigh > 0
                neigh >= 0 -> neigh > 0
                else -> null
            }
            lastRx = rx
            policy.onClients(active, now)
            Log.d(TAG, "poll: active=$active neigh=$neigh")
        }
        if (!checkPolicy()) schedulePoll()
    }

    // ---- vendor element watchdog (One UI strips it from the config after tethering starts) ----

    private fun checkIe() {
        if (stopped || phase != Phase.ON || ieBusy) return
        ieBusy = true
        val mayReapply = !ieWatchdog.exhausted
        shizuku.withService { svc ->
            // First read without writing; the watchdog decides whether to re-apply.
            val read = callCheckIe(svc, false)
            handler.post { onIeRead(svc, read, mayReapply) }
        }
    }

    private fun onIeRead(svc: IClipService?, read: String, mayReapply: Boolean) {
        if (stopped || phase != Phase.ON) { ieBusy = false; return }
        val present = read.startsWith("present")
        Log.i(TAG, "ie check: $read (re-applies so far ${ieWatchdog.reapplies})")
        if (!read.startsWith("present") && !read.startsWith("missing")) { ieBusy = false; return }
        if (!mayReapply || ieWatchdog.onCheck(present) != IeWatchdog.Action.REAPPLY) {
            if (!present) Log.i(TAG, "ie check: element missing, no re-apply left this session")
            ieBusy = false
            return
        }
        Log.i(TAG, "ie check: re-applying (${ieWatchdog.reapplies}/${IeWatchdog.MAX_REAPPLIES})")
        shizuku.withService { s ->
            val result = callCheckIe(s ?: svc, true)
            handler.post {
                Log.i(TAG, "ie re-apply: $result")
                ieBusy = false
                // See whether it stuck (One UI may rewrite the config again).
                if (!stopped && phase == Phase.ON) {
                    handler.removeCallbacks(ieCheck)
                    handler.postDelayed(ieCheck, IeWatchdog.CHECK_DELAY_MS)
                }
            }
        }
    }

    private fun callCheckIe(svc: IClipService?, reapply: Boolean): String = try {
        svc?.hotspotCheckIe(reapply) ?: "error Shizuku service unavailable"
    } catch (t: Throwable) {
        "error ${t.javaClass.simpleName}"
    }

    /** Returns true if it turned the hotspot off. */
    private fun checkPolicy(): Boolean {
        if (stopped || phase != Phase.ON) return false
        val reason = policy.check(SystemClock.elapsedRealtime()) ?: return false
        Log.i(TAG, "auto-off: $reason")
        turnOff(reason.name.lowercase())
        return true
    }

    // ---- helpers ----

    private fun info(svc: IClipService): Bundle? = try {
        svc.hotspotInfo()
    } catch (t: Throwable) {
        Log.w(TAG, "hotspotInfo failed: ${t.javaClass.simpleName}")
        null
    }

    private fun apState(b: Bundle) = b.getInt("apState", -1)

    private fun statusOf(info: Bundle) = HotspotStatus(
        on = true,
        ssid = info.getString("ssid").orEmpty(),
        pass = info.getString("pass").orEmpty(),
    ).also { Log.i(TAG, "on: apple ie in config=${info.getBoolean("ie", false)}") }

    private fun report(s: HotspotStatus) {
        lastState = s
        send(s)
    }

    private fun send(s: HotspotStatus) {
        if (!sink.macSubscribed) {
            Log.i(TAG, "hotspot_state on=${s.on}: Mac not subscribed")
            return
        }
        val ok = sink.sendToMac(HotspotMessages.state(sink.deviceId, s))
        Log.i(TAG, "hotspot_state on=${s.on} error=${s.error != null} sent=$ok")
    }
}
