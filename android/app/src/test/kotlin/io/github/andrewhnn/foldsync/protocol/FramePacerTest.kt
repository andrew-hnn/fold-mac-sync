package io.github.andrewhnn.foldsync.protocol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

// Same cases as FramePacerTests.swift.
class FramePacerTest {
    private val frame = 16_667L

    /**
     * The trace measured on the Fold (2026-12-10): 60 fps, frames normally 5 ms after their pts,
     * and once a second the next [gapFrames] frames are held and arrive together with the one after
     * them (a [gapFrames] x 16.7 ms delivery gap). Returns the show times.
     */
    private fun run(p: FramePacer, seconds: Int, gapFrames: (Int) -> Int): LongArray {
        val n = seconds * 60
        val shows = LongArray(n)
        var i = 0
        while (i < n) {
            val g = if (i % 60 == 30) gapFrames(i / 60) else 0
            val release = 1_000_000 + (i + g) * frame + 5_000
            for (k in 0..g) if (i + k < n) shows[i + k] = p.schedule((i + k) * frame, release)
            i += g + 1
        }
        return shows
    }

    private fun gaps(s: LongArray, from: Int) = (from + 1 until s.size).map { s[it] - s[it - 1] }

    @Test fun steadyStreamKeepsCadenceAndShrinksToMargin() {
        val p = FramePacer(120_000)
        val s = run(p, 10) { 0 }
        assertEquals(1_125_000L, s[0])
        assertTrue(gaps(s, 0).all { it in 15_000..18_000 })
        // After ~4 s the delay has come down from 120 ms to the 8 ms margin.
        assertEquals(1_000_000L + 599 * frame + 5_000 + 8_000, s[599])
    }

    @Test fun measured100msGapsAreHidden() {
        val p = FramePacer(120_000)
        val s = run(p, 20) { 6 } // 7 x 16.7 = 117 ms between deliveries, once a second
        val g = gaps(s, 0)
        assertTrue("show gaps ${g.minOrNull()}..${g.maxOrNull()}", g.all { it in 15_000..18_000 })
        // The delay settles near the gap + margin instead of staying at 120 ms or creeping up.
        val delay = s[1199] - (1_000_000 + 1199 * frame + 5_000)
        assertTrue("delay $delay", delay in 100_000..130_000)
    }

    @Test fun gapLongerThanTheDelayStretchesOnceThenIsHidden() {
        val p = FramePacer(60_000)
        val s = run(p, 12) { 9 } // 167 ms gaps, longer than the 60 ms start delay
        val g = gaps(s, 0)
        // The first long gap shows once (~107 ms = gap - delay), never a freeze plus a jump.
        assertTrue(g.maxOrNull()!! <= 115_000)
        assertTrue(g.count { it > 20_000 } <= 2)
        // Later gaps are hidden.
        assertTrue(gaps(s, 240).all { it in 15_000..18_000 })
        // Nothing bunched: no two frames shown closer than 15 ms.
        assertTrue(g.all { it >= 15_000 })
    }

    @Test fun delayNeverExceedsMax() {
        val p = FramePacer(120_000, maxUs = 150_000)
        val s = run(p, 12) { 14 } // 250 ms gaps
        val delay = s[700] - (1_000_000 + 700 * frame + 5_000)
        assertTrue("delay $delay", delay <= 150_000 + 18_000)
    }

    @Test fun showTimesNeverGoBackwards() {
        val p = FramePacer(120_000)
        val t0 = p.schedule(50_000, 1_000_000)
        assertEquals(t0 + 1, p.schedule(40_000, 1_000_100))
    }
}
