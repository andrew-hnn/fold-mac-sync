package io.github.andrewhnn.foldsync.pods

import io.github.andrewhnn.foldsync.pods.BatteryPlan.Entry
import io.github.andrewhnn.foldsync.pods.BatteryPlan.Of
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BatteryPlanTest {
    private var left = emptySet<String>()
    private fun plan() = BatteryPlan(left) { left = it }
    private fun BatteryPlan.write(entry: Entry?) {
        assertEquals(entry, next())
        if (entry != null) {
            starting(entry)
            done(entry)
        }
    }

    private val at80 = Entry("A", 80, false)
    private val gone = Entry("A", -1, false)

    @Test fun writesOnceAndRemovesOnce() {
        val p = plan()
        p.write(null)
        p.show(at80)
        p.write(at80)
        p.write(null)
        p.clear()
        p.write(gone)
        p.write(null)
        assertEquals(emptySet<String>(), left)
    }

    @Test fun aNewProcessRemovesTheOldValue() {
        plan().apply { show(at80) }.write(at80)
        plan().write(gone)
    }

    @Test fun aDeathDuringTheWriteCounts() {
        plan().apply { show(at80) }.starting(at80)
        plan().write(gone)
    }

    @Test fun aSecondSessionWithoutShizukuLeavesNothing() {
        val p = plan()
        p.show(at80)
        p.write(at80)
        p.clear()
        p.write(gone)
        p.show(at80) // Shizuku is away, so no write
        p.clear()
        assertNull(p.next())
    }

    @Test fun aDisconnectDuringTheWriteRemovesIt() {
        val p = plan()
        p.show(at80)
        p.starting(at80)
        p.clear()
        p.done(at80)
        p.write(gone)
    }

    @Test fun aFailedRemovalIsStillDue() {
        val p = plan()
        p.show(at80)
        p.write(at80)
        p.clear()
        p.starting(gone) // refused, for example with Bluetooth off
        p.write(gone)
    }

    @Test fun anotherPairFirstRemovesTheOld() {
        val p = plan()
        p.show(at80)
        p.write(at80)
        val other = Entry("B", 50, true)
        p.show(other)
        p.write(gone)
        p.write(other)
        p.write(null)
    }

    @Test fun theSameValueIsWrittenAgainAfterARemoval() {
        val p = plan()
        p.show(at80)
        p.write(at80)
        p.clear()
        p.write(gone)
        p.show(at80)
        p.write(at80)
    }

    private val watch = Entry("W", 60, false)
    private val watchGone = Entry("W", -1, false)

    private fun both() = plan().apply {
        show(at80)
        write(at80)
        show(watch, Of.WATCH)
        write(watch)
    }

    @Test fun twoDevicesAtOnce() {
        val p = both()
        p.write(null)
        assertEquals(setOf("A", "W"), left)
        val lower = Entry("W", 59, false)
        p.show(lower, Of.WATCH)
        p.write(lower)
        p.write(null)
    }

    @Test fun oneLeavesAndTheOtherStays() {
        val p = both()
        p.clear(Of.WATCH)
        p.write(watchGone)
        p.write(null)
        assertEquals(setOf("A"), left)
        p.show(watch, Of.WATCH)
        p.write(watch)
        p.clear()
        p.write(gone)
        p.write(null)
        assertEquals(setOf("W"), left)
    }

    @Test fun aDeathWithBothRemovesBoth() {
        both()
        val p = plan()
        p.starting(p.next()!!)
        p.done(p.next()!!)
        p.starting(p.next()!!)
        p.done(p.next()!!)
        p.write(null)
        assertEquals(emptySet<String>(), left)
    }

    @Test fun aDeathWithBothKeepsTheOneShownAgain() {
        both()
        val p = plan()
        p.show(watch, Of.WATCH)
        p.write(gone)
        p.write(watch)
        p.write(null)
        assertEquals(setOf("W"), left)
    }
}
