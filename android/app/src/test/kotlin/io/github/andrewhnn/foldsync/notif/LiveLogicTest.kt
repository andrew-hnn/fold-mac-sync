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

    @Test
    fun marks_segmentsAndPoints() {
        // Pomodoro-like: 25 m focus (blue), 5 m break (grey), twice; a point at the first break.
        val (segs, pts) = LiveMessages.marks(
            listOf(25 to 0x3D8BFF, 5 to null, 25 to 0x3D8BFF, 5 to null, 0 to null),
            listOf(25 to 0xFF0000, 999 to null), max = 100,
        )
        assertEquals(4, segs.size) // the zero-length one is dropped
        assertEquals(25.0 / 60, segs[0].f, 1e-9)
        assertEquals(0x3D8BFF, segs[0].color)
        assertEquals(1, pts.size) // past the end is dropped
        assertEquals(25.0 / 60, pts[0].f, 1e-9)
        // A single plain segment is just a bar.
        assertTrue(LiveMessages.marks(listOf(100 to null), emptyList(), 100).first.isEmpty())
        // No segments: points are placed on max.
        assertEquals(0.5, LiveMessages.marks(emptyList(), listOf(50 to null), 100).second[0].f, 1e-9)
    }

    @Test
    fun body_richFields() {
        val c = content(title = "Focus", status = "").copy(
            sub = "Tomato", text = "Up next: Short break (05:00)", chip = "24m", whenAt = 5_000L,
            segments = listOf(LiveMark(0.5, 0x3D8BFF), LiveMark(0.5)), points = listOf(LiveMark(0.25)),
            styledByProgress = false,
            metrics = listOf(LiveMetric("Left", clock = LiveClock.DOWN, at = 9_000L), LiveMetric("Steps", "1,204", "steps")),
            critical = 0,
        )
        val b = LiveMessages.body(c)
        assertEquals("Tomato", b.getString("sub"))
        assertEquals("Up next: Short break (05:00)", b.getString("text"))
        assertEquals("24m", b.getString("chip"))
        assertEquals(5_000L, b.getLong("whenAt"))
        assertEquals("#3D8BFF", b.getJSONArray("segments").getJSONObject(0).getString("color"))
        assertFalse(b.getJSONArray("segments").getJSONObject(1).has("color"))
        assertEquals(0.25, b.getJSONArray("points").getJSONObject(0).getDouble("f"), 1e-9)
        assertFalse(b.getBoolean("styled"))
        val m0 = b.getJSONArray("metrics").getJSONObject(0)
        assertEquals("down", m0.getString("clock"))
        assertEquals(9_000L, m0.getLong("at"))
        assertEquals("steps", b.getJSONArray("metrics").getJSONObject(1).getString("unit"))
        assertEquals(0, b.getInt("critical"))
        // Plain cards stay as before.
        val plain = LiveMessages.body(content())
        assertFalse(plain.has("segments") || plain.has("metrics") || plain.has("styled") || plain.has("sub"))
    }

    @Test
    fun semanticColours() {
        assertEquals(0xFF453A, LiveMessages.semanticRgb(4))
        assertNull(LiveMessages.semanticRgb(0))
    }

    @Test
    fun liveIncludesIconOnlyWhenGiven() {
        assertEquals("AAA=", LiveMessages.live("d", content(), "AAA=", 1L).body.getString("icon"))
        assertFalse(LiveMessages.live("d", content(), null, 1L).body.has("icon"))
    }

    @Test
    fun chipIsClock() {
        assertTrue(LiveMessages.chipIsClock("24:51"))
        assertTrue(LiveMessages.chipIsClock("1:02:03"))
        assertFalse(LiveMessages.chipIsClock("5 min"))
        assertFalse(LiveMessages.chipIsClock(null))
    }

    @Test
    fun throttle_chipTicksAreRateLimited() {
        val t = LiveThrottle()
        assertEquals(Decision.SEND, t.check(content().copy(chip = "5 min"), 0))
        assertEquals(Decision.LATER, t.check(content().copy(chip = "4 min"), 500))
        assertEquals(Decision.SEND, t.check(content().copy(chip = "3 min"), 2_600))
        assertEquals(Decision.DROP, t.check(content().copy(chip = "3 min"), 2_700))
    }

    @Test
    fun throttle_clockJitterIsNotAChange() {
        val t = LiveThrottle()
        assertEquals(Decision.SEND, t.check(content(clock = LiveClock.DOWN, clockAt = 100_000), 0))
        assertEquals(Decision.DROP, t.check(content(clock = LiveClock.DOWN, clockAt = 100_400), 1_000))
        assertEquals(Decision.DROP, t.check(content(clock = LiveClock.DOWN, clockAt = 99_200), 2_000))
        assertEquals(Decision.SEND, t.check(content(clock = LiveClock.DOWN, clockAt = 160_000), 3_000)) // skipped ahead
    }
}
