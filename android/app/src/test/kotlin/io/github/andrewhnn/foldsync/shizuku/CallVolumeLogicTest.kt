package io.github.andrewhnn.foldsync.shizuku

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CallVolumeLogicTest {

    /** Fake voice-call stream: [floor] is the lowest index the plain path accepts, [privFloor] the privileged one. */
    private class Fake(
        var idx: Int = 5,
        var muted: Boolean = false,
        val min: Int = 1,
        val floor: Int = 1,
        val privFloor: Int = 0,
        val muteWorks: Boolean = true,
        var inCall: Boolean = true,
        val deviceVolume: Boolean = true,
    ) : CallVolumeOps {
        val calls = ArrayList<String>()
        val deviceIdx = HashMap<Pair<Int, String>, Int>()

        override fun index(): Int? = if (muted) 0 else idx
        override fun minIndex(): Int = min
        override fun isMuted(): Boolean = muted
        override fun inCall(): Boolean = inCall
        override fun routedDevice(): Pair<Int, String>? = 1 to ""
        override fun setIndexAttempts(index: Int) = listOf(
            VolumeAttempt("plain") { calls += "plain $index"; idx = maxOf(index, floor); muted = false },
            VolumeAttempt("priv") { calls += "priv $index"; idx = maxOf(index, privFloor); muted = false },
        )
        override fun muteAttempts() = listOf(VolumeAttempt("adjust") { calls += "mute"; if (muteWorks) muted = true })
        override fun unmuteAttempts() = listOf(VolumeAttempt("adjust") { calls += "unmute"; muted = false })
        override fun setDeviceIndex(type: Int, address: String, index: Int): Boolean {
            if (!deviceVolume) return false
            calls += "device $index"
            deviceIdx[type to address] = index
            return true
        }
        override fun deviceIndex(type: Int, address: String): Int? = deviceIdx[type to address]
    }

    private class Store { var s: SavedCallVolume? = null; val history = ArrayList<SavedCallVolume?>() }

    private fun silence(f: Fake, st: Store) =
        CallVolumeLogic.silence(f, st.s) { st.s = it; st.history += it }

    @Test
    fun encodeDecodeRoundTrip() {
        val s = SavedCallVolume(7, false, 1, "addr", "zero:plain")
        assertEquals(s, SavedCallVolume.decode(s.encode()))
        assertNull(SavedCallVolume.decode(""))
        assertNull(SavedCallVolume.decode("v=2\nindex=3\nmuted=false\n"))
        assertNull(SavedCallVolume.decode("v=1\nindex=x\nmuted=false\n"))
        assertNull(SavedCallVolume.decode("v=1\nindex=3\n"))
        assertEquals(SavedCallVolume(3, true), SavedCallVolume.decode("v=1\nindex=3\nmuted=true\n"))
    }

    @Test
    fun zeroViaPrivilegedPath_thenRestore() {
        val f = Fake(idx = 5)
        val st = Store()
        val (saved, r) = silence(f, st)
        assertTrue(r.ok)
        assertEquals("zero:priv", r.method)
        assertEquals(0, f.idx)
        // Persisted before any change, then with the method.
        assertEquals("pending", st.history.first()!!.applied)
        assertEquals(5, saved!!.index)
        assertEquals(saved, st.s)

        val rr = CallVolumeLogic.restore(f, saved)
        assertTrue(rr.ok)
        assertEquals(5, f.idx)
        assertFalse(f.muted)
    }

    @Test
    fun muteWhenZeroNotReachable() {
        val f = Fake(idx = 4, floor = 1, privFloor = 1)
        val st = Store()
        val (saved, r) = silence(f, st)
        assertEquals("mute:adjust", r.method)
        assertTrue(f.muted)
        CallVolumeLogic.restore(f, saved!!)
        assertFalse(f.muted)
        assertEquals(4, f.idx)
    }

    @Test
    fun minWhenNothingElseWorks() {
        val f = Fake(idx = 4, floor = 1, privFloor = 1, muteWorks = false)
        val (saved, r) = silence(f, Store())
        assertEquals("min:plain", r.method)
        assertEquals(1, f.idx)
        CallVolumeLogic.restore(f, saved!!)
        assertEquals(4, f.idx)
    }

    @Test
    fun secondSessionKeepsTheOriginalSavedState() {
        val f = Fake(idx = 6)
        val st = Store()
        silence(f, st)
        assertEquals(0, f.idx)
        // Replaced session for the same call: the live index is 0 now, the saved one must stay 6.
        val (saved, _) = silence(f, st)
        assertEquals(6, saved!!.index)
        CallVolumeLogic.restore(f, saved)
        assertEquals(6, f.idx)
    }

    @Test
    fun restoreAfterCallUsesDeviceVolume() {
        val f = Fake(idx = 5)
        val (saved, _) = silence(f, Store())
        f.inCall = false
        val r = CallVolumeLogic.restore(f, saved!!)
        assertTrue(r.ok)
        assertEquals("device", r.method)
        assertEquals(5, f.deviceIdx[1 to ""])
    }

    @Test
    fun restoreAfterCallFallsBackToStreamVolume() {
        val f = Fake(idx = 5, deviceVolume = false)
        val (saved, _) = silence(f, Store())
        f.inCall = false
        val r = CallVolumeLogic.restore(f, saved!!)
        assertTrue(r.ok)
        assertEquals(5, f.idx)
    }

    @Test
    fun originallyMutedStaysMuted() {
        val f = Fake(idx = 3, muted = true)
        val (saved, _) = silence(f, Store())
        assertTrue(saved!!.muted)
        CallVolumeLogic.restore(f, saved)
        assertTrue(f.muted)
    }

    @Test
    fun unknownIndexChangesNothing() {
        val f = object : CallVolumeOps by Fake() {
            override fun index(): Int? = null
        }
        val st = Store()
        val (saved, r) = CallVolumeLogic.silence(f, null) { st.s = it }
        assertNull(saved)
        assertFalse(r.ok)
        assertNull(st.s)
    }

    @Test
    fun throwingAttemptsAreSkipped() {
        val base = Fake(idx = 5)
        val f = object : CallVolumeOps by base {
            override fun setIndexAttempts(index: Int) =
                listOf(VolumeAttempt("boom") { throw SecurityException("no") }) + base.setIndexAttempts(index)
        }
        val (_, r) = CallVolumeLogic.silence(f, null) {}
        assertEquals("zero:priv", r.method)
    }
}
