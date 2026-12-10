package io.github.andrewhnn.foldsync.notif

import io.github.andrewhnn.foldsync.notif.LiveThrottle.Decision
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveLogicTest {

    private fun content(
        title: String = "Timer",
        status: String = "15 m / 14:36",
        progress: Int? = null,
        max: Int? = null,
        clock: LiveClock = LiveClock.NONE,
        clockAt: Long? = null,
    ) = LiveContent(
        key = "k", pkg = "com.sec.android.app.clockpackage", app = "Clock", title = title, status = status,
        progress = progress, progressMax = max, clock = clock, clockAt = clockAt, postedAt = 1L,
    )

    @Test
    fun detect() {
        assertTrue(LiveDetect.isLive(promoted = true, hasSamsungNowBar = false, template = null, ongoing = false))
        assertTrue(LiveDetect.isLive(false, true, null, ongoing = true))
        assertTrue(LiveDetect.isLive(false, false, LiveDetect.PROGRESS_STYLE, ongoing = true))
        assertFalse(LiveDetect.isLive(false, false, null, ongoing = true)) // plain foreground service
        assertFalse(LiveDetect.isLive(false, true, null, ongoing = false))
        assertFalse(LiveDetect.isLive(true, true, LiveDetect.CALL_STYLE, ongoing = true))
    }

    @Test
    fun samsungTimerTotal() {
        assertEquals(15 * 60_000L, LiveMessages.samsungTimerTotalMs("15 m / 14:36"))
        assertEquals(3_600_000L + 5 * 60_000L + 30_000L, LiveMessages.samsungTimerTotalMs("1 h 5 m 30 s / 15:40"))
        assertEquals(45_000L, LiveMessages.samsungTimerTotalMs("45 sec"))
        assertNull(LiveMessages.samsungTimerTotalMs("No laps completed"))
        assertNull(LiveMessages.samsungTimerTotalMs(null))
    }

    @Test
    fun pausedByActions() {
        assertTrue(LiveMessages.pausedByActions(listOf("Cancel", "Resume")))
        assertFalse(LiveMessages.pausedByActions(listOf("Cancel", "Pause")))
        assertFalse(LiveMessages.pausedByActions(listOf("Lap", "Stop")))
    }

    @Test
    fun body_countdown() {
        val c = content(clock = LiveClock.DOWN, clockAt = 2_000L).copy(clockFrom = 1_000L, color = 0x998E8E, actions = listOf("Cancel", "Pause"))
        val b = LiveMessages.body(c)
        assertEquals("down", b.getString("clock"))
        assertEquals(2_000L, b.getLong("clockAt"))
        assertEquals(1_000L, b.getLong("clockFrom"))
        assertEquals("#998E8E", b.getString("color"))
        assertEquals(2, b.getJSONArray("actions").length())
        assertFalse(b.has("progress"))
    }

    @Test
    fun body_pausedAndProgress() {
        val p = LiveMessages.body(content(clock = LiveClock.PAUSED).copy(clockText = "09:41"))
        assertEquals("paused", p.getString("clock"))
        assertEquals("09:41", p.getString("clockText"))
        assertFalse(p.has("clockAt"))
        val g = LiveMessages.body(content(progress = 30, max = 120))
        assertEquals(0.25, g.getDouble("progress"), 1e-9)
        assertFalse(g.has("clock"))
    }

    @Test
    fun rgbDropsAlpha() {
        assertEquals(0x998E8E, LiveMessages.rgb(0xff998e8e.toInt()))
        assertNull(LiveMessages.rgb(0))
        assertNull(LiveMessages.rgb(null))
    }

    @Test
    fun parseAction() {
        assertEquals("k" to 1, LiveMessages.parseAction(JSONObject().put("key", "k").put("i", 1)))
        assertNull(LiveMessages.parseAction(JSONObject().put("key", "k").put("i", 3)))
        assertNull(LiveMessages.parseAction(JSONObject().put("i", 0)))
    }

    @Test
    fun throttle() {
        val t = LiveThrottle()
        assertEquals(Decision.SEND, t.check(content(progress = 10, max = 100), 0))
        assertEquals(Decision.DROP, t.check(content(progress = 10, max = 100), 100)) // unchanged
        assertEquals(Decision.LATER, t.check(content(progress = 11, max = 100), 500)) // progress inside the window
        assertEquals(Decision.SEND, t.check(content(progress = 12, max = 100), 2_500)) // window passed
        assertEquals(Decision.SEND, t.check(content(progress = 100, max = 100), 2_600)) // done goes at once
        assertEquals(Decision.SEND, t.check(content(status = "Paused", progress = 100, max = 100), 2_700)) // visible change
        t.forget("k")
        assertEquals(Decision.SEND, t.check(content(status = "Paused", progress = 100, max = 100), 2_800))
    }

    @Test
    fun throttle_forgetTimeFlushes() {
        val t = LiveThrottle()
        t.check(content(progress = 10, max = 100), 0)
        assertEquals(Decision.LATER, t.check(content(progress = 20, max = 100), 10))
        t.forgetTime("k")
        assertEquals(Decision.SEND, t.check(content(progress = 20, max = 100), 20))
    }
}
