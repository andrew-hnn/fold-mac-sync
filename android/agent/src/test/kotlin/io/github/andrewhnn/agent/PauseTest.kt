package io.github.andrewhnn.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PauseTest {
    /** How many tenths of a second it listened. */
    private fun Pause.hear(vararg loud: Pair<Float, Int>): Int {
        var n = 0
        for ((level, parts) in loud) repeat(parts) { n++; if (after(level)) return n }
        return n
    }

    @Test fun endsAfterTheUserStops() {
        val pause = Pause()
        assertEquals(10 + 20 + 13, pause.hear(80f to 10, 2_000f to 20, 80f to 50))
        assertTrue(pause.spoke)
    }

    @Test fun waitsThroughAShortPause() = assertEquals(5 + 10 + 8 + 10 + 13, Pause().hear(80f to 5, 2_000f to 10, 80f to 8, 2_000f to 10, 80f to 50))

    /** A fan or a street isn't speech. */
    @Test fun givesUpWhenNobodySpeaks() {
        val pause = Pause()
        assertEquals(60, pause.hear(900f to 100))
        assertFalse(pause.spoke)
    }

    @Test fun hearsSpeechOverNoise() = assertEquals(10 + 15 + 13, Pause().hear(600f to 10, 4_000f to 15, 600f to 50))

    @Test fun endsWhenItNeverGetsQuiet() = assertEquals(200, Pause().hear(80f to 1, 2_000f to 500))
}
