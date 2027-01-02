package io.github.andrewhnn.foldsync.watch

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WatchSampleTest {
    private val now = 10 * WATCH_MAX_AGE_MS
    private val a = WatchSample("a", 60, false, now - 1_000)
    private val b = WatchSample("b", 40, false, now - 1_000)
    private fun pick(vararg samples: WatchSample, nearby: Set<String> = emptySet(), several: Boolean = false) =
        pickWatchSample(samples.toList(), now, nearby, several)

    @Test fun oneWatchNeedsNoNode() = assertEquals(a, pick(a))

    @Test fun anOldOrUnknownLevelIsNotShown() {
        assertNull(pick(a.copy(at = now - WATCH_MAX_AGE_MS)))
        assertNull(pick(a.copy(level = -1)))
    }

    @Test fun anotherWatchesLevelIsNotShown() {
        assertNull(pick(a, nearby = setOf("b")))
        assertEquals(a, pick(a, nearby = setOf("a")))
    }

    @Test fun severalWatchesNeedTheNearbyOne() {
        assertNull(pick(a, b))
        assertNull(pick(a, b, nearby = setOf("a", "b")))
        assertEquals(b, pick(a, b, nearby = setOf("b")))
        assertNull(pick(a, several = true))
    }
}
