package io.github.andrewhnn.foldsync.protocol

import org.junit.Assert.assertEquals
import org.junit.Test

// Same cases as FramePacerTests.swift.
class FramePacerTest {
    private val b = 120_000L

    @Test fun steadyStreamKeepsCadence() {
        val p = FramePacer(b)
        // 60 fps frames arriving on time, 5 ms after their pts on a clock 1 s ahead.
        for (i in 0 until 10) {
            val pts = i * 16_667L
            assertEquals(1_000_000L + 5_000 + b + pts, p.schedule(pts, 1_000_000L + 5_000 + pts))
        }
    }

    @Test fun gapShorterThanBufferIsHidden() {
        val p = FramePacer(b)
        assertEquals(1_120_000L, p.schedule(0, 1_000_000))
        // Frames 1..6 stuck for 100 ms, then all arrive at once: still shown at their own slots.
        for (i in 1..6) {
            val pts = i * 16_667L
            assertEquals(1_120_000L + pts, p.schedule(pts, 1_100_000 + 16_667))
        }
    }

    @Test fun stallLongerThanBufferReanchors() {
        val p = FramePacer(b)
        p.schedule(0, 1_000_000)
        // Frame 1 (pts 16.7 ms) arrives 300 ms late: its slot (1.137 s) has passed.
        assertEquals(1_316_667L + b, p.schedule(16_667, 1_316_667))
        // The next one follows at the new offset.
        assertEquals(1_316_667L + b + 16_667, p.schedule(33_334, 1_320_000))
    }

    @Test fun lateFirstFrameShrinksTowardsBuffer() {
        val p = FramePacer(b)
        // First frame arrived 100 ms late, so later on-time frames look 100 ms early.
        assertEquals(1_220_000L, p.schedule(0, 1_100_000))
        // Next frame (on time): early by 100 ms > b/2, so 1 ms comes off.
        assertEquals(1_000_000L + 16_667 + b + 100_000 - 1_000, p.schedule(16_667, 1_000_000 + 16_667))
    }

    @Test fun renderTimesNeverGoBackwards() {
        val p = FramePacer(b)
        val t0 = p.schedule(50_000, 1_000_000)
        assertEquals(t0 + 1, p.schedule(40_000, 1_000_100))
    }
}
