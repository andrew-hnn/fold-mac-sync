package io.github.andrewhnn.foldsync.pods

import io.github.andrewhnn.foldsync.pods.PagePlan.Job
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PagePlanTest {
    private var ours = emptySet<String>()
    private fun plan() = PagePlan(ours) { ours = it }
    private fun PagePlan.write(job: Job?) {
        assertEquals(job, next())
        if (job != null) {
            starting(job)
            done(job)
        }
    }

    @Test fun everyLookWritesOnce() {
        val p = plan()
        p.take("A")
        p.write(Job("A", true))
        p.write(null)
        p.take("A")
        p.write(Job("A", true))
    }

    @Test fun offReplacesAWaitingOn() {
        val p = plan()
        p.take("A") // Shizuku is away, so no write
        p.giveBack(null)
        assertNull(p.next())
    }

    @Test fun offDuringTheWriteGivesItBack() {
        val p = plan()
        p.take("A")
        p.starting(Job("A", true))
        p.giveBack(null)
        p.done(Job("A", true))
        p.write(Job("A", false))
        p.write(null)
    }

    @Test fun offWhileDisconnectedGivesItBack() {
        plan().apply { take("A") }.write(Job("A", true))
        val p = plan()
        p.giveBack(null)
        p.write(Job("A", false))
        assertEquals(emptySet<String>(), ours)
    }

    @Test fun aFailedGiveBackIsOwedAfterAProcessDeath() {
        plan().apply { take("A") }.write(Job("A", true))
        plan().apply { giveBack(null) }.starting(Job("A", false)) // refused, and the process dies
        val p = plan()
        p.giveBack(null)
        p.write(Job("A", false))
    }

    @Test fun anUnknownEntryIsGivenBackToo() {
        val p = plan()
        p.giveBack("A")
        p.write(Job("A", false))
        p.write(null)
    }

    @Test fun onAgainStopsTheGivingBack() {
        plan().apply { take("A") }.write(Job("A", true))
        val p = plan()
        p.giveBack(null)
        p.take("A")
        p.write(Job("A", true))
        p.write(null)
    }
}
