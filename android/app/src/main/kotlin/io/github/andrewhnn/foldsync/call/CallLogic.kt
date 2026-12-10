package io.github.andrewhnn.foldsync.call

import io.github.andrewhnn.foldsync.protocol.Message
import org.json.JSONObject
import java.util.UUID

/**
 * Pure call-mirroring logic (no Android types) so it runs in JVM unit tests.
 * Spec: docs/protocol.md, "Calls (v3)".
 */
object CallState {
    const val RINGING = "ringing"
    const val ACTIVE = "active"
    const val ENDED = "ended"
}

object CallDir {
    const val IN = "in"
    const val OUT = "out"
}

object CallAction {
    const val ANSWER = "answer"
    const val DECLINE = "decline"
    const val HANGUP = "hangup"

    val ALL = setOf(ANSWER, DECLINE, HANGUP)
}

/** One `call` message to send. [number] is "" when unknown (no READ_CALL_LOG or hidden caller ID). */
data class CallEvent(val id: String, val state: String, val number: String, val dir: String)

/**
 * Turns TelephonyManager call-state changes into `call` events. Tracks one call at a time; a call waiting
 * (RINGING while a call is active) is mirrored as its own ringing call and reported ended when the phone
 * leaves RINGING (we can't tell whether it was taken). Not thread-safe; feed it from one thread.
 */
class CallTracker(private val newId: () -> String = { UUID.randomUUID().toString() }) {
    companion object {
        /** android.telephony.TelephonyManager.CALL_STATE_* (copied so tests need no android.jar). */
        const val IDLE = 0
        const val RINGING = 1
        const val OFFHOOK = 2
    }

    private class Call(val id: String, var state: String, var number: String, val dir: String) {
        fun event() = CallEvent(id, state, number, dir)
    }

    private var current: Call? = null
    /** Ringing second call while [current] is active (call waiting). */
    private var waiting: Call? = null

    /** The phone's call state changed. [number] may be null/empty (not known yet). */
    fun onState(state: Int, number: String? = null): List<CallEvent> {
        val num = number.orEmpty()
        val out = ArrayList<CallEvent>(2)
        when (state) {
            RINGING -> {
                val c = current
                if (c != null && c.state == CallState.ACTIVE) {
                    // Call waiting.
                    if (waiting == null) {
                        waiting = Call(newId(), CallState.RINGING, num, CallDir.IN).also { out += it.event() }
                    } else if (num.isNotEmpty()) {
                        onNumber(num)?.let { out += it }
                    }
                } else if (c == null) {
                    current = Call(newId(), CallState.RINGING, num, CallDir.IN).also { out += it.event() }
                } else if (num.isNotEmpty() && c.number.isEmpty()) {
                    c.number = num
                    out += c.event()
                }
            }
            OFFHOOK -> {
                waiting?.let { w ->
                    w.state = CallState.ENDED
                    out += w.event()
                    waiting = null
                }
                val c = current
                if (c == null) {
                    // IDLE -> OFFHOOK: outgoing call (dialing counts as active; no "alerting" state here).
                    current = Call(newId(), CallState.ACTIVE, num, CallDir.OUT).also { out += it.event() }
                } else if (c.state == CallState.RINGING) {
                    c.state = CallState.ACTIVE
                    if (num.isNotEmpty() && c.number.isEmpty()) c.number = num
                    out += c.event()
                } else if (num.isNotEmpty() && c.number.isEmpty()) {
                    c.number = num
                    out += c.event()
                }
            }
            IDLE -> {
                waiting?.let { w -> w.state = CallState.ENDED; out += w.event() }
                waiting = null
                current?.let { c -> c.state = CallState.ENDED; out += c.event() }
                current = null
            }
        }
        return out
    }

    /**
     * A number arrived separately (phone-state broadcast). Fills the ringing call-waiting entry first,
     * else the current call, if its number is still unknown. Returns the updated event to re-send, or null.
     */
    fun onNumber(number: String?): CallEvent? {
        if (number.isNullOrEmpty()) return null
        val target = waiting ?: current ?: return null
        if (target.number.isNotEmpty()) return null
        target.number = number
        return target.event()
    }

    /** Id and state of the call an action should apply to: the ringing one first. */
    fun ringingId(): String? = waiting?.id ?: current?.takeIf { it.state == CallState.RINGING }?.id
    fun activeId(): String? = current?.takeIf { it.state == CallState.ACTIVE }?.id
    fun isKnown(id: String): Boolean = id == current?.id || id == waiting?.id

    /** True while any call is tracked. */
    val hasCall: Boolean get() = current != null || waiting != null

    /** Current state of every tracked call, to re-send after the Mac (re)subscribes mid-call. */
    fun currentEvents(): List<CallEvent> = listOfNotNull(current?.event(), waiting?.event())
}

/**
 * Sits between [CallTracker] and the Mac. On the Fold the call-state callback reports RINGING first
 * without a number and the phone-state broadcast brings the number ~100 ms later, so a new ringing call
 * without a number is held for [windowMs]: if the number arrives in time the Mac gets one ringing message
 * carrying it. An event identical (state + number) to the last one sent for the same call is dropped.
 * Times are any monotonic ms. Not thread-safe; feed it from one thread.
 */
class CallCoalescer(private val windowMs: Long = WINDOW_MS) {
    companion object {
        const val WINDOW_MS = 300L
    }

    private val lastSent = HashMap<String, CallEvent>()
    private val pending = LinkedHashMap<String, Pair<CallEvent, Long>>()

    /** Events to send now for [e]. If [nextDue] is non-null afterwards, call [flush] at that time. */
    fun submit(e: CallEvent, now: Long): List<CallEvent> {
        val out = ArrayList<CallEvent>(2)
        val held = pending[e.id]
        if (held != null) {
            if (e.state == CallState.RINGING && e.number.isEmpty()) {
                return out // still nothing new; keep the original deadline
            }
            pending.remove(e.id)
            if (e.state == CallState.ENDED) {
                // Rang and stopped within the window: the Mac still learns about the (missed) call.
                out += held.first
                lastSent[e.id] = held.first
            }
        } else if (e.state == CallState.RINGING && e.number.isEmpty() && e.id !in lastSent) {
            pending[e.id] = e to now + windowMs
            return out
        }
        if (lastSent[e.id] == e) return out
        out += e
        if (e.state == CallState.ENDED) lastSent.remove(e.id) else lastSent[e.id] = e
        return out
    }

    /** Held events whose window has passed (sent without a number). */
    fun flush(now: Long): List<CallEvent> {
        val due = pending.entries.filter { it.value.second <= now }
        for (d in due) {
            pending.remove(d.key)
            lastSent[d.key] = d.value.first
        }
        return due.map { it.value.first }
    }

    /** Earliest time a held event is due, or null if nothing is held. */
    val nextDue: Long? get() = pending.values.minOfOrNull { it.second }

    /** The Mac (re)subscribed and gets [events] regardless of what was sent before: remember them as sent. */
    fun markSent(events: List<CallEvent>) {
        for (e in events) {
            pending.remove(e.id)
            if (e.state == CallState.ENDED) lastSent.remove(e.id) else lastSent[e.id] = e
        }
    }

    /** No call in progress: forget everything. */
    fun clear() {
        lastSent.clear()
        pending.clear()
    }
}

object CallMessages {
    /** Caps so a body stays small. */
    const val NUMBER_MAX = 64
    const val NAME_MAX = 128

    fun body(e: CallEvent, name: String?): JSONObject = JSONObject()
        .put("id", e.id)
        .put("state", e.state)
        .put("number", e.number.take(NUMBER_MAX))
        .put("name", name?.takeIf { it.isNotBlank() }?.take(NAME_MAX) ?: JSONObject.NULL)
        .put("dir", e.dir)

    fun call(from: String, e: CallEvent, name: String?, nowMs: Long = System.currentTimeMillis()) =
        Message.new(Message.T_CALL, from, body(e, name), nowMs)

    /** (id, action) of a `call_action` body, or null if the id is empty or the action unknown. */
    fun parseAction(body: JSONObject): Pair<String, String>? {
        val id = body.optString("id")
        val action = body.optString("action")
        if (id.isEmpty() || action !in CallAction.ALL) return null
        return id to action
    }

    /** What to do for a `call_action`, given the tracker state. Pure so it is tested. */
    enum class Decision { ACCEPT, END, STALE, WRONG_STATE }

    fun decide(action: String, id: String, ringingId: String?, activeId: String?): Decision = when (action) {
        CallAction.ANSWER -> when (id) {
            ringingId -> Decision.ACCEPT
            activeId -> Decision.WRONG_STATE
            else -> Decision.STALE
        }
        CallAction.DECLINE -> when (id) {
            ringingId -> Decision.END
            activeId -> Decision.WRONG_STATE
            else -> Decision.STALE
        }
        CallAction.HANGUP -> when (id) {
            // endCall() rejects a ringing call first, so with a call waiting it would not hang up this one.
            activeId -> if (ringingId == null) Decision.END else Decision.WRONG_STATE
            // Hanging up a ringing call is a decline; allow it.
            ringingId -> Decision.END
            else -> Decision.STALE
        }
        else -> Decision.STALE
    }
}
