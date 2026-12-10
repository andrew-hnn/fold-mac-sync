package io.github.andrewhnn.foldsync.call

import io.github.andrewhnn.foldsync.call.CallMessages.Decision
import io.github.andrewhnn.foldsync.call.CallTracker.Companion.IDLE
import io.github.andrewhnn.foldsync.call.CallTracker.Companion.OFFHOOK
import io.github.andrewhnn.foldsync.call.CallTracker.Companion.RINGING
import io.github.andrewhnn.foldsync.notif.NotifFilter
import io.github.andrewhnn.foldsync.protocol.Message
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CallLogicTest {

    private fun tracker(): CallTracker {
        var n = 0
        return CallTracker { "c${++n}" }
    }

    @Test
    fun incoming_ringingActiveEnded() {
        val t = tracker()
        assertEquals(listOf(CallEvent("c1", CallState.RINGING, "", CallDir.IN)), t.onState(RINGING))
        assertEquals("c1", t.ringingId())
        // Number arrives later from the broadcast.
        assertEquals(CallEvent("c1", CallState.RINGING, "+15551234", CallDir.IN), t.onNumber("+15551234"))
        assertNull(t.onNumber("+15551234")) // already known
        assertEquals(listOf(CallEvent("c1", CallState.ACTIVE, "+15551234", CallDir.IN)), t.onState(OFFHOOK))
        assertNull(t.ringingId())
        assertEquals("c1", t.activeId())
        assertEquals(listOf(CallEvent("c1", CallState.ENDED, "+15551234", CallDir.IN)), t.onState(IDLE))
        assertFalse(t.hasCall)
        assertTrue(t.onState(IDLE).isEmpty())
    }

    @Test
    fun repeatedStatesAreIdempotent() {
        val t = tracker()
        t.onState(RINGING)
        assertTrue(t.onState(RINGING).isEmpty())
        assertEquals(listOf(CallEvent("c1", CallState.RINGING, "123", CallDir.IN)), t.onState(RINGING, "123"))
        t.onState(OFFHOOK)
        assertTrue(t.onState(OFFHOOK, "123").isEmpty())
    }

    @Test
    fun missedCall_ringingThenIdle() {
        val t = tracker()
        t.onState(RINGING, "1")
        assertEquals(listOf(CallEvent("c1", CallState.ENDED, "1", CallDir.IN)), t.onState(IDLE))
        // A new call gets a new id.
        assertEquals("c2", t.onState(RINGING).single().id)
    }

    @Test
    fun outgoing() {
        val t = tracker()
        assertEquals(listOf(CallEvent("c1", CallState.ACTIVE, "", CallDir.OUT)), t.onState(OFFHOOK))
        assertEquals(listOf(CallEvent("c1", CallState.ACTIVE, "999", CallDir.OUT)), t.onState(OFFHOOK, "999"))
        assertEquals(CallState.ENDED, t.onState(IDLE).single().state)
    }

    @Test
    fun callWaiting() {
        val t = tracker()
        t.onState(RINGING)
        t.onState(OFFHOOK)
        assertEquals(listOf(CallEvent("c2", CallState.RINGING, "", CallDir.IN)), t.onState(RINGING))
        assertEquals("c2", t.ringingId())
        assertEquals(CallEvent("c2", CallState.RINGING, "77", CallDir.IN), t.onNumber("77"))
        assertEquals(2, t.currentEvents().size)
        // Back to OFFHOOK: the waiting call is reported ended, the first stays active.
        assertEquals(listOf(CallEvent("c2", CallState.ENDED, "77", CallDir.IN)), t.onState(OFFHOOK))
        assertEquals("c1", t.activeId())
        assertEquals(listOf("c1"), t.onState(IDLE).map { it.id })
    }

    @Test
    fun idleWithWaiting_endsBoth() {
        val t = tracker()
        t.onState(OFFHOOK)
        t.onState(RINGING)
        assertEquals(setOf("c1", "c2"), t.onState(IDLE).map { it.id }.toSet())
    }

    @Test
    fun callMessageBody() {
        val e = CallEvent("c1", CallState.RINGING, "+15551234", CallDir.IN)
        val m = CallMessages.call("dev", e, "Alice", nowMs = 1000L)
        assertEquals(Message.T_CALL, m.t)
        assertEquals("dev", m.from)
        assertEquals(1000L, m.ts)
        val b = JSONObject(m.toJson()).getJSONObject("body")
        assertEquals("c1", b.getString("id"))
        assertEquals("ringing", b.getString("state"))
        assertEquals("+15551234", b.getString("number"))
        assertEquals("Alice", b.getString("name"))
        assertEquals("in", b.getString("dir"))
    }

    @Test
    fun callMessageBody_nullNameAndCaps() {
        val e = CallEvent("c1", CallState.ACTIVE, "1".repeat(100), CallDir.OUT)
        val b = JSONObject(CallMessages.call("dev", e, " ").toJson()).getJSONObject("body")
        assertTrue(b.has("name"))
        assertTrue(b.isNull("name"))
        assertEquals(CallMessages.NUMBER_MAX, b.getString("number").length)
        assertEquals("out", b.getString("dir"))
        assertTrue(JSONObject(CallMessages.call("dev", e, null).toJson()).getJSONObject("body").isNull("name"))
        assertEquals(
            CallMessages.NAME_MAX,
            CallMessages.body(e, "x".repeat(500)).getString("name").length,
        )
    }

    @Test
    fun parseAction() {
        assertEquals("c1" to "answer", CallMessages.parseAction(JSONObject("""{"id":"c1","action":"answer"}""")))
        assertEquals("c1" to "decline", CallMessages.parseAction(JSONObject("""{"id":"c1","action":"decline"}""")))
        assertEquals("c1" to "hangup", CallMessages.parseAction(JSONObject("""{"id":"c1","action":"hangup"}""")))
        assertNull(CallMessages.parseAction(JSONObject("""{"id":"","action":"answer"}""")))
        assertNull(CallMessages.parseAction(JSONObject("""{"id":"c1","action":"mute"}""")))
        assertNull(CallMessages.parseAction(JSONObject("""{"action":"answer"}""")))
    }

    @Test
    fun decide() {
        assertEquals(Decision.ACCEPT, CallMessages.decide("answer", "c1", "c1", null))
        assertEquals(Decision.END, CallMessages.decide("decline", "c1", "c1", null))
        assertEquals(Decision.END, CallMessages.decide("hangup", "c1", null, "c1"))
        assertEquals(Decision.END, CallMessages.decide("hangup", "c1", "c1", null))
        assertEquals(Decision.WRONG_STATE, CallMessages.decide("answer", "c1", null, "c1"))
        assertEquals(Decision.WRONG_STATE, CallMessages.decide("decline", "c1", null, "c1"))
        // endCall() would reject the waiting call instead of hanging up the active one.
        assertEquals(Decision.WRONG_STATE, CallMessages.decide("hangup", "c1", "c2", "c1"))
        assertEquals(Decision.STALE, CallMessages.decide("answer", "old", "c1", null))
        assertEquals(Decision.STALE, CallMessages.decide("hangup", "old", null, null))
    }

    @Test
    fun notifFilter_skipsCallCategoryOnlyWhileMirroring() {
        fun check(call: Boolean, mirroring: Boolean) = NotifFilter.check(
            "com.samsung.android.incallui", "io.github.andrewhnn.foldsync", false, false, false, 4,
            "Alice", "Incoming call", true, true, callCategory = call, callMirroring = mirroring,
        )
        assertEquals(NotifFilter.Result.CALL, check(call = true, mirroring = true))
        assertEquals(NotifFilter.Result.MIRROR, check(call = true, mirroring = false))
        assertEquals(NotifFilter.Result.MIRROR, check(call = false, mirroring = true))
        assertFalse(NotifFilter.isUserVisibleApp(NotifFilter.Result.CALL))
    }

    @Test
    fun coalescer_ringingWaitsForNumber() {
        val c = CallCoalescer(300)
        val t = tracker()
        // Callback: ringing without a number is held.
        assertTrue(t.onState(RINGING).flatMap { c.submit(it, 1000) }.isEmpty())
        assertEquals(1300L, c.nextDue)
        // Broadcast 86 ms later brings the number: one ringing message with it.
        val withNumber = c.submit(t.onNumber("+15551234")!!, 1086)
        assertEquals(listOf(CallEvent("c1", CallState.RINGING, "+15551234", CallDir.IN)), withNumber)
        assertNull(c.nextDue)
        assertTrue(c.flush(2000).isEmpty())
        // A repeated ringing (same number) is not re-sent.
        assertTrue(c.submit(CallEvent("c1", CallState.RINGING, "+15551234", CallDir.IN), 1200).isEmpty())
        assertEquals(CallState.ACTIVE, t.onState(OFFHOOK).flatMap { c.submit(it, 5000) }.single().state)
        assertTrue(c.submit(CallEvent("c1", CallState.ACTIVE, "+15551234", CallDir.IN), 5001).isEmpty())
        assertEquals(CallState.ENDED, t.onState(IDLE).flatMap { c.submit(it, 9000) }.single().state)
    }

    @Test
    fun coalescer_noNumberSentAfterWindow() {
        val c = CallCoalescer(300)
        val ringing = CallEvent("c1", CallState.RINGING, "", CallDir.IN)
        assertTrue(c.submit(ringing, 0).isEmpty())
        assertTrue(c.submit(ringing, 100).isEmpty()) // duplicate callback: still one pending
        assertTrue(c.flush(299).isEmpty())
        assertEquals(listOf(ringing), c.flush(300))
        assertNull(c.nextDue)
        assertTrue(c.submit(ringing, 400).isEmpty())
        // A number arriving later is still worth a re-send.
        val late = CallEvent("c1", CallState.RINGING, "77", CallDir.IN)
        assertEquals(listOf(late), c.submit(late, 2000))
    }

    @Test
    fun coalescer_endedWithinWindowSendsBoth() {
        val c = CallCoalescer(300)
        val ringing = CallEvent("c1", CallState.RINGING, "", CallDir.IN)
        c.submit(ringing, 0)
        val ended = CallEvent("c1", CallState.ENDED, "", CallDir.IN)
        assertEquals(listOf(ringing, ended), c.submit(ended, 50))
        assertNull(c.nextDue)
    }

    @Test
    fun coalescer_outgoingAndResend() {
        val c = CallCoalescer(300)
        val active = CallEvent("c1", CallState.ACTIVE, "", CallDir.OUT)
        assertEquals(listOf(active), c.submit(active, 0))
        assertTrue(c.submit(active, 10).isEmpty())
        // Mac resubscribed: the forced re-send counts as sent.
        val ringing2 = CallEvent("c2", CallState.RINGING, "", CallDir.IN)
        c.submit(ringing2, 20)
        c.markSent(listOf(active, ringing2))
        assertNull(c.nextDue)
        assertTrue(c.submit(ringing2, 30).isEmpty())
    }
}
