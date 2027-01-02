package io.github.andrewhnn.foldsync.pods

import io.github.andrewhnn.foldsync.pods.SoundPlan.Action.NONE
import io.github.andrewhnn.foldsync.pods.SoundPlan.Action.TO_AIRPODS
import io.github.andrewhnn.foldsync.pods.SoundPlan.Action.TO_PHONE
import org.junit.Assert.assertEquals
import org.junit.Test

class SoundPlanTest {
    private val plan = SoundPlan()

    @Test fun offAndOn() {
        assertEquals(NONE, plan.onWorn(true, true))
        assertEquals(TO_PHONE, plan.onWorn(false, true))
        assertEquals(NONE, plan.onWorn(false, true)) // the owner may have picked the AirPods by hand meanwhile
        assertEquals(TO_AIRPODS, plan.onWorn(true, true))
        plan.isBack()
        assertEquals(NONE, plan.onWorn(true, true))
        assertEquals(TO_PHONE, plan.onWorn(false, true))
    }

    @Test fun connectedWhileOffTheHead() {
        assertEquals(TO_PHONE, plan.onWorn(false, true))
        assertEquals(TO_AIRPODS, plan.onWorn(true, true))
    }

    @Test fun whatTheOwnerChoseStays() {
        plan.onWorn(true, true)
        plan.onWorn(false, true)
        plan.wasElsewhere()
        assertEquals(NONE, plan.onWorn(true, true))
    }

    @Test fun switchedOff() {
        plan.onWorn(true, false)
        assertEquals(NONE, plan.onWorn(false, false))
        assertEquals(NONE, plan.onWorn(true, false))
    }

    @Test fun switchedOffWhileMovedStillComesBack() {
        plan.onWorn(false, true)
        assertEquals(TO_AIRPODS, plan.onWorn(true, false))
    }

    @Test fun aProcessDeathKeepsIt() {
        var saved = false
        SoundPlan { saved = it }.onWorn(false, true)
        assertEquals(true, saved)
        val second = SoundPlan(saved) { saved = it }
        assertEquals(NONE, second.onWorn(false, true))
        assertEquals(TO_AIRPODS, second.onWorn(true, true))
        second.isBack()
        assertEquals(false, saved)
    }

    @Test fun aFailedWayBackIsStillOwed() {
        plan.onWorn(false, true)
        assertEquals(TO_AIRPODS, plan.onWorn(true, true)) // Shizuku is away
        assertEquals(TO_AIRPODS, plan.again())
        assertEquals(NONE, plan.onWorn(false, true)) // it is still on the phone
        assertEquals(TO_AIRPODS, plan.onWorn(true, true))
        plan.isBack()
        assertEquals(NONE, plan.again())
    }

    @Test fun androidSendsItToTheAirPodsLate() {
        plan.onWorn(false, true)
        plan.wasElsewhere() // no audio connection yet
        assertEquals(TO_PHONE, plan.lookAgain(enabled = true, sentByAndroid = true))
        assertEquals(TO_PHONE, plan.lookAgain(enabled = true, sentByAndroid = true)) // and again, after another device left
        assertEquals(TO_AIRPODS, plan.onWorn(true, true))
        assertEquals(NONE, plan.lookAgain(enabled = true, sentByAndroid = true))
    }

    @Test fun switchedOnWhileOffTheHead() {
        plan.onWorn(false, false)
        assertEquals(TO_PHONE, plan.lookAgain(enabled = true, sentByAndroid = false))
        assertEquals(NONE, plan.lookAgain(enabled = true, sentByAndroid = false))
    }

    @Test fun disconnectForgetsIt() {
        plan.onWorn(false, true)
        plan.reset()
        assertEquals(NONE, plan.onWorn(true, true))
    }
}
