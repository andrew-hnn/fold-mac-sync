package io.github.andrewhnn.foldsync.pods

import io.github.andrewhnn.foldsync.pods.BatteryPlan.Entry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** PodsBattery keeps a plan for the AirPods and one for the watch, each with its own saved addresses. */
class TwoPlansTest {
    private var podsLeft = emptySet<String>()
    private var watchLeft = emptySet<String>()
    private fun pods() = BatteryPlan(podsLeft) { podsLeft = it }
    private fun watch() = BatteryPlan(watchLeft) { watchLeft = it }

    private val podsAt80 = Entry("A", 80, false)
    private val watchAt60 = Entry("W", 60, false)

    private fun BatteryPlan.write(entry: Entry) {
        show(entry)
        starting(entry)
        done(entry)
    }

    @Test fun clearingTheAirPodsInANewProcessLeavesTheWatch() {
        pods().write(podsAt80)
        watch().write(watchAt60)
        val p = pods()
        p.clear()
        assertEquals(Entry("A", -1, false), p.next())
        p.done(p.next()!!)
        assertNull(p.next())
        assertEquals(setOf("W"), watchLeft)
    }

    @Test fun theWatchInANewProcessLeavesTheAirPods() {
        pods().write(podsAt80)
        watch().write(watchAt60)
        val w = watch()
        w.show(watchAt60)
        assertEquals(watchAt60, w.next())
        assertEquals(setOf("A"), podsLeft)
    }

    @Test fun offBeforeTheFirstWriteWritesNothing() {
        val w = watch()
        w.show(watchAt60)
        w.clear()
        assertNull(w.next())
        assertEquals(emptySet<String>(), watchLeft)
    }
}
