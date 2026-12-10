package io.github.andrewhnn.foldsync.call

import android.Manifest
import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.provider.ContactsContract
import android.telecom.TelecomManager
import android.telephony.TelephonyCallback
import android.telephony.TelephonyManager
import android.util.Log
import io.github.andrewhnn.foldsync.notif.NotifBridge
import java.util.concurrent.Executor

/**
 * Mirrors phone calls to the Mac and runs the Mac's answer/decline/hangup (docs/protocol.md, "Calls (v3)").
 *
 * Silent by design: no runtime permission prompts. Permissions are granted with `adb shell pm grant`;
 * without READ_PHONE_STATE the feature is just inactive (shown in settings). READ_CALL_LOG adds the number,
 * READ_CONTACTS the name, ANSWER_PHONE_CALLS the actions. Logs never contain numbers or names.
 *
 * All state lives on one HandlerThread (callback, phone-state broadcast and actions run there).
 */
class CallMirror(
    private val context: Context,
    private val sink: NotifBridge.Sink,
    /** Called (on the call thread) when the phone goes back to idle (no call left); must not block. Ends call audio. */
    private val onIdle: (() -> Unit)? = null,
) {

    companion object {
        private const val TAG = "FoldSyncCall"

        /** True while the call-state callback is registered; NotifListener then skips the dialer's call notification. */
        @Volatile var active = false
            private set

        data class Permissions(val phoneState: Boolean, val callLog: Boolean, val answer: Boolean, val contacts: Boolean)

        fun permissions(context: Context): Permissions {
            fun has(p: String) = context.checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED
            return Permissions(
                phoneState = has(Manifest.permission.READ_PHONE_STATE),
                callLog = has(Manifest.permission.READ_CALL_LOG),
                answer = has(Manifest.permission.ANSWER_PHONE_CALLS),
                contacts = has(Manifest.permission.READ_CONTACTS),
            )
        }
    }

    private val thread = HandlerThread("FoldSyncCalls").apply { start() }
    private val handler = Handler(thread.looper)
    private val executor = Executor { handler.post(it) }
    private val tracker = CallTracker()
    private val coalescer = CallCoalescer()
    private val flush = Runnable { onFlush() }
    private val telephony = context.getSystemService(TelephonyManager::class.java)
    private val telecom = context.getSystemService(TelecomManager::class.java)

    private var callback: TelephonyCallback? = null
    private var receiver: BroadcastReceiver? = null
    /** Contact names by number for the calls in progress ("" = no match). */
    private val names = HashMap<String, String>()
    private var stopped = false

    /** Id of the active (answered / dialing) call, or null. Read from any thread (call audio offers). */
    @Volatile var activeCallId: String? = null
        private set

    private fun has(p: String) = context.checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED

    private inner class Callback : TelephonyCallback(), TelephonyCallback.CallStateListener {
        override fun onCallStateChanged(state: Int) {
            emit(tracker.onState(state, null))
        }
    }

    /** Registers the call-state callback if READ_PHONE_STATE is granted and it isn't yet. Any thread; idempotent. */
    fun ensureStarted() {
        handler.post { startOnThread() }
    }

    private fun startOnThread() {
        if (stopped || callback != null) return
        if (!has(Manifest.permission.READ_PHONE_STATE)) {
            Log.i(TAG, "inactive: READ_PHONE_STATE not granted")
            return
        }
        val cb = Callback()
        try {
            telephony.registerTelephonyCallback(executor, cb)
        } catch (e: SecurityException) {
            Log.w(TAG, "registerTelephonyCallback denied")
            return
        } catch (e: Exception) {
            Log.w(TAG, "registerTelephonyCallback failed: ${e.javaClass.simpleName}")
            return
        }
        callback = cb
        active = true
        // The phone-state broadcast carries the number (with READ_CALL_LOG); the callback does not.
        val r = object : BroadcastReceiver() {
            override fun onReceive(c: Context?, intent: Intent?) {
                if (intent?.action == TelephonyManager.ACTION_PHONE_STATE_CHANGED) onPhoneStateBroadcast(intent)
            }
        }
        try {
            val filter = IntentFilter(TelephonyManager.ACTION_PHONE_STATE_CHANGED)
            if (Build.VERSION.SDK_INT >= 33) {
                context.registerReceiver(r, filter, null, handler, Context.RECEIVER_EXPORTED)
            } else {
                context.registerReceiver(r, filter, null, handler)
            }
            receiver = r
        } catch (e: Exception) {
            Log.w(TAG, "phone-state receiver failed: ${e.javaClass.simpleName}")
        }
        val p = permissions(context)
        Log.i(TAG, "active (number=${p.callLog}, name=${p.contacts}, actions=${p.answer})")
    }

    /** Stops listening and the worker thread. Any thread. */
    fun stop() {
        handler.post {
            stopped = true
            callback?.let { runCatching { telephony.unregisterTelephonyCallback(it) } }
            callback = null
            receiver?.let { runCatching { context.unregisterReceiver(it) } }
            receiver = null
            active = false
            activeCallId = null
            names.clear()
            coalescer.clear()
            handler.removeCallbacks(flush)
            thread.quitSafely()
        }
    }

    /** The Mac (re)subscribed: send the state of calls in progress. Any thread. */
    fun resendCurrent() {
        handler.post {
            if (stopped) return@post
            val events = tracker.currentEvents()
            coalescer.markSent(events)
            handler.removeCallbacks(flush)
            send(events)
        }
    }

    @Suppress("DEPRECATION") // EXTRA_INCOMING_NUMBER: still the way to get the number (needs READ_CALL_LOG)
    private fun onPhoneStateBroadcast(intent: Intent) {
        if (stopped) return
        val number = intent.getStringExtra(TelephonyManager.EXTRA_INCOMING_NUMBER)
        if (number.isNullOrEmpty()) return
        if (tracker.hasCall) {
            tracker.onNumber(number)?.let { emit(listOf(it)) }
            return
        }
        // The broadcast can beat the callback. Only start a call from it if the phone is in that state now,
        // so a late broadcast can't create a call that already ended.
        val state = when (intent.getStringExtra(TelephonyManager.EXTRA_STATE)) {
            TelephonyManager.EXTRA_STATE_RINGING -> CallTracker.RINGING
            TelephonyManager.EXTRA_STATE_OFFHOOK -> CallTracker.OFFHOOK
            else -> return
        }
        val now = try {
            telephony.callState
        } catch (e: SecurityException) {
            return
        }
        if (now == state) emit(tracker.onState(state, number))
    }

    /** Tracker output: coalesced so a ringing call without a number waits briefly for it (CallCoalescer). */
    private fun emit(events: List<CallEvent>) {
        activeCallId = tracker.activeId()
        if (!tracker.hasCall && events.any { it.state == CallState.ENDED }) {
            try {
                onIdle?.invoke()
            } catch (t: Throwable) {
                Log.w(TAG, "onIdle failed: ${t.javaClass.simpleName}")
            }
        }
        val now = SystemClock.elapsedRealtime()
        val out = ArrayList<CallEvent>()
        for (e in events) {
            val sendNow = coalescer.submit(e, now)
            if (sendNow.isEmpty()) Log.i(TAG, "call ${e.state} dir=${e.dir} number=${e.number.isNotEmpty()}: held/duplicate")
            out += sendNow
        }
        send(out)
        scheduleFlush(now)
    }

    private fun onFlush() {
        if (stopped) return
        val now = SystemClock.elapsedRealtime()
        val due = coalescer.flush(now)
        if (due.isNotEmpty()) Log.i(TAG, "coalesce window passed without a number")
        send(due)
        scheduleFlush(now)
    }

    private fun scheduleFlush(now: Long) {
        handler.removeCallbacks(flush)
        coalescer.nextDue?.let { handler.postDelayed(flush, (it - now).coerceAtLeast(0L)) }
    }

    private fun send(events: List<CallEvent>) {
        for (e in events) {
            if (!sink.macSubscribed) {
                Log.i(TAG, "call ${e.state} dir=${e.dir}: Mac not subscribed")
            } else {
                val ok = sink.sendToMac(CallMessages.call(sink.deviceId, e, lookupName(e.number)))
                Log.i(TAG, "call ${e.state} dir=${e.dir} number=${e.number.isNotEmpty()} sent=$ok")
            }
        }
        if (!tracker.hasCall) {
            names.clear()
            if (coalescer.nextDue == null) coalescer.clear()
        }
    }

    private fun lookupName(number: String): String? {
        if (number.isEmpty() || !has(Manifest.permission.READ_CONTACTS)) return null
        names[number]?.let { return it.ifEmpty { null } }
        val uri = Uri.withAppendedPath(ContactsContract.PhoneLookup.CONTENT_FILTER_URI, Uri.encode(number))
        val name = try {
            context.contentResolver.query(uri, arrayOf(ContactsContract.PhoneLookup.DISPLAY_NAME), null, null, null)
                ?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
        } catch (e: Exception) {
            Log.w(TAG, "contact lookup failed: ${e.javaClass.simpleName}")
            null
        }
        names[number] = name.orEmpty()
        return name
    }

    /** `call_action` from the Mac. Any thread. Logs the outcome only. */
    fun onAction(id: String, action: String) {
        handler.post { runAction(id, action) }
    }

    @SuppressLint("MissingPermission") // checked below
    @Suppress("DEPRECATION") // acceptRingingCall/endCall: deprecated in API 29 but still work with ANSWER_PHONE_CALLS
    private fun runAction(id: String, action: String) {
        if (stopped) return
        val decision = CallMessages.decide(action, id, tracker.ringingId(), tracker.activeId())
        if (decision == CallMessages.Decision.STALE || decision == CallMessages.Decision.WRONG_STATE) {
            Log.i(TAG, "call_action $action: ignored ($decision)")
            return
        }
        if (!has(Manifest.permission.ANSWER_PHONE_CALLS)) {
            Log.i(TAG, "call_action $action: ANSWER_PHONE_CALLS not granted")
            return
        }
        try {
            when (decision) {
                CallMessages.Decision.ACCEPT -> telecom.acceptRingingCall()
                CallMessages.Decision.END -> {
                    val ok = telecom.endCall()
                    Log.i(TAG, "call_action $action: endCall=$ok")
                    return
                }
                else -> Unit
            }
            Log.i(TAG, "call_action $action: done")
        } catch (e: SecurityException) {
            Log.w(TAG, "call_action $action: denied")
        } catch (e: Exception) {
            Log.w(TAG, "call_action $action: failed: ${e.javaClass.simpleName}")
        }
    }
}
