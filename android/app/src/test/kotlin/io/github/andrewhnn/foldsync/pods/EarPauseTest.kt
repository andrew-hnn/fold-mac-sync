package io.github.andrewhnn.foldsync.pods

import io.github.andrewhnn.foldsync.pods.EarPause.Action.NONE
import io.github.andrewhnn.foldsync.pods.EarPause.Action.PAUSE
import io.github.andrewhnn.foldsync.pods.EarPause.Action.PLAY
import org.junit.Assert.assertEquals
import org.junit.Test

class EarPauseTest {
    private val ear = EarPause()
    private fun worn(now: Boolean, at: Long, playing: Boolean = false, free: Boolean = true, enabled: Boolean = true) =
        ear.onWorn(now, at, playing, free, enabled)

    @Test fun offPausesAndOnPlays() {
        assertEquals(NONE, worn(true, 0, playing = true))
        assertEquals(PAUSE, worn(false, 10, playing = true))
        assertEquals(NONE, worn(false, 11, playing = true)) // the second report of the same move
        assertEquals(PLAY, worn(true, 5_000))
        assertEquals(PAUSE, worn(false, 9_000, playing = true))
    }

    @Test fun firstReportDoesNothing() {
        assertEquals(NONE, worn(false, 0, playing = true))
        assertEquals(NONE, worn(true, 1))
    }

    @Test fun whatTheOwnerPausedStaysPaused() {
        worn(true, 0)
        assertEquals(NONE, worn(false, 10))
        assertEquals(NONE, worn(true, 20))
    }

    @Test fun afterALongTimeItStaysPaused() {
        worn(true, 0)
        worn(false, 10, playing = true)
        assertEquals(NONE, worn(true, 11 + EarPause.RESUME_WITHIN_MS))
    }

    @Test fun somethingElsePlayedMeanwhile() {
        worn(true, 0)
        worn(false, 10, playing = true)
        ear.onMediaPlaying(500) // our own pause fading out
        ear.onMediaPlaying(10_000)
        assertEquals(NONE, worn(true, 20_000))
    }

    @Test fun ourOwnPauseFadingOutDoesNotCount() {
        worn(true, 0)
        worn(false, 10, playing = true)
        ear.onMediaPlaying(500)
        assertEquals(PLAY, worn(true, 3_000))
    }

    @Test fun callsAndTheSwitchKeepItQuiet() {
        worn(true, 0)
        assertEquals(NONE, worn(false, 10, playing = true, free = false))
        assertEquals(NONE, worn(true, 20))
        assertEquals(NONE, worn(false, 30, playing = true, enabled = false))
        assertEquals(NONE, worn(true, 40))
        assertEquals(PAUSE, worn(false, 50, playing = true))
        assertEquals(NONE, worn(true, 60, free = false)) // on a call when they go back on
    }

    @Test fun disconnectForgetsThePause() {
        worn(true, 0)
        worn(false, 10, playing = true)
        ear.reset()
        assertEquals(NONE, worn(true, 20))
    }

    @Test fun aShortLiftPlaysOnWhileTheMusicStillFades() {
        worn(true, 0)
        worn(false, 10, playing = true)
        assertEquals(PLAY, worn(true, 500, playing = true))
    }

    @Test fun aPauseSurvivesAProcessDeath() {
        var saved: Long? = null
        val first = EarPause { saved = it }
        first.onWorn(true, 0, playing = true, free = true, enabled = true)
        first.onWorn(false, 10, playing = true, free = true, enabled = true)
        assertEquals(10L, saved)
        val second = EarPause(saved) { saved = it }
        assertEquals(NONE, second.onWorn(false, 5_000, playing = false, free = true, enabled = true))
        assertEquals(PLAY, second.onWorn(true, 120_000, playing = false, free = true, enabled = true))
        assertEquals(null, saved)
    }

    @Test fun aPauseFromALaterClockIsIgnored() {
        assertEquals(NONE, EarPause(saved = 9_000).onWorn(true, 50, playing = false, free = true, enabled = true))
    }
}
