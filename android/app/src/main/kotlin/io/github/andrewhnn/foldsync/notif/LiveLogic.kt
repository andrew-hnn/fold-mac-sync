package io.github.andrewhnn.foldsync.notif

import io.github.andrewhnn.foldsync.protocol.Message
import org.json.JSONObject

/**
 * Live Updates / Now Bar activities (docs/protocol.md, "Live activities (v7)"): ongoing notifications that
 * the Fold shows as a live card (timer, stopwatch, navigation, ride, delivery, recording). Pure (no Android
 * types) so it runs in JVM unit tests; [NotifListener] reads the Bundle and fills [LiveContent].
 *
 * Two formats exist on the Fold and both are handled:
 *  - Android 16+ standard: the system sets `Notification.FLAG_PROMOTED_ONGOING`, the template is usually
 *    `ProgressStyle`, with `android.progress*`, `android.shortCriticalText`, and a chronometer.
 *  - Samsung Now Bar: `android.ongoingActivityNoti.*` extras (primaryInfo, secondaryInfo, chipBgColor, ...)
 *    on an ongoing notification. Samsung Clock uses only this, without the standard flag.
 */
object LiveDetect {
    /** Samsung Now Bar extras prefix. */
    const val SAMSUNG_PREFIX = "android.ongoingActivityNoti."
    const val PROGRESS_STYLE = "android.app.Notification\$ProgressStyle"
    const val CALL_STYLE = "android.app.Notification\$CallStyle"
    const val METRIC_STYLE = "android.app.Notification\$MetricStyle"

    /**
     * True if this ongoing notification is a live activity to mirror. [promoted]: the system set
     * FLAG_PROMOTED_ONGOING. [hasSamsungNowBar]: it carries `android.ongoingActivityNoti.*` extras.
     * [template]: `android.template`. [ongoing]: FLAG_ONGOING_EVENT.
     * Calls (CallStyle) are excluded: the `call` message (v3) already mirrors them.
     */
    fun isLive(promoted: Boolean, hasSamsungNowBar: Boolean, template: String?, ongoing: Boolean): Boolean {
        if (template == CALL_STYLE) return false
        if (promoted) return true
        if (!ongoing) return false
        return hasSamsungNowBar || template == PROGRESS_STYLE || template == METRIC_STYLE
    }
}

/** How the live card's clock runs. The Mac renders the running time itself, so updates are only on change. */
enum class LiveClock { NONE, UP, DOWN, PAUSED }

/** A ProgressStyle segment ([f] = its share of the bar) or point ([f] = its position), 0..1. */
data class LiveMark(val f: Double, val color: Int? = null)

/**
 * A MetricStyle metric. Fixed values arrive already formatted in [text]; a timer/stopwatch has [clock]
 * (UP from [at], DOWN to [at], or PAUSED with the frozen value in [text]).
 */
data class LiveMetric(
    val label: String,
    val text: String = "",
    val unit: String? = null,
    val clock: LiveClock = LiveClock.NONE,
    val at: Long? = null,
    val color: Int? = null,
)

/** Fields of a `live` body, already extracted from the StatusBarNotification. */
data class LiveContent(
    val key: String,
    val pkg: String,
    val app: String,
    /** Headline: Samsung primaryInfo, else contentTitle. */
    val title: String,
    /** Detail line: Samsung secondaryInfo, else shortCriticalText, else contentText. */
    val status: String,
    /** Progress current/max (both >0 for a determinate bar), or null. */
    val progress: Int? = null,
    val progressMax: Int? = null,
    val indeterminate: Boolean = false,
    /**
     * Clock direction and its reference time (start for UP, finish for DOWN), ms since epoch. PAUSED has no
     * reference time; [clockText] carries the frozen value ("09:41").
     */
    val clock: LiveClock = LiveClock.NONE,
    val clockAt: Long? = null,
    val clockText: String? = null,
    /** DOWN only: when the countdown started, so the Mac can show the remaining fraction. */
    val clockFrom: Long? = null,
    /** Accent colour as 0xRRGGBB (alpha dropped), or null. */
    val color: Int? = null,
    /** Action titles, in order (index is the action id for a later `live_action`). */
    val actions: List<String> = emptyList(),
    val postedAt: Long,
    /** Header sub-text (subText). */
    val sub: String = "",
    /** Body line (contentText / bigText). */
    val text: String = "",
    /** Status-chip text (shortCriticalText). */
    val chip: String = "",
    /** Header time when it lies in the future (an end or arrival time), ms. */
    val whenAt: Long? = null,
    val segments: List<LiveMark> = emptyList(),
    val points: List<LiveMark> = emptyList(),
    /** ProgressStyle.isStyledByProgress (default true). */
    val styledByProgress: Boolean = true,
    val metrics: List<LiveMetric> = emptyList(),
    /** Index into [metrics] of the critical metric, or null. */
    val critical: Int? = null,
)

object LiveMessages {
    const val TITLE_MAX = 128
    const val STATUS_MAX = 256
    const val ACTION_MAX = 40
    const val ACTIONS_MAX = 3
    const val SEGMENTS_MAX = 24
    const val POINTS_MAX = 12
    const val METRICS_MAX = 3

    /** True for chip text that reads as a running clock: "4:05", "24:51", "1:02:03". */
    fun chipIsClock(chip: String?): Boolean =
        chip != null && Regex("""\d{1,2}(:\d{2}){1,2}""").matches(chip.trim())

    /** Notification.SEMANTIC_STYLE_* (INFO 1, SAFE 2, CAUTION 3, DANGER 4) as 0xRRGGBB, or null. */
    fun semanticRgb(style: Int): Int? = when (style) {
        1 -> 0x3D8BFF
        2 -> 0x34C759
        3 -> 0xFFB020
        4 -> 0xFF453A
        else -> null
    }

    /**
     * Segments ([lengths] with their colours) and points ([positions]) as fractions of the bar. The bar is
     * as long as the segments together, else [max]. Zero-length segments and points outside the bar are dropped.
     */
    fun marks(lengths: List<Pair<Int, Int?>>, positions: List<Pair<Int, Int?>>, max: Int): Pair<List<LiveMark>, List<LiveMark>> {
        val sum = lengths.sumOf { it.first.coerceAtLeast(0).toLong() }
        val total = if (sum > 0) sum else max.toLong()
        if (total <= 0) return emptyList<LiveMark>() to emptyList()
        val segs = if (lengths.size < 2 && lengths.all { it.second == null }) emptyList()
        else lengths.filter { it.first > 0 }.take(SEGMENTS_MAX).map { LiveMark(it.first.toDouble() / total, it.second) }
        val pts = positions.filter { it.first in 0..total }.take(POINTS_MAX).map { LiveMark(it.first.toDouble() / total, it.second) }
        return segs to pts
    }

    /** Determinate progress as 0..1, or null when there is no usable bar. */
    fun fraction(progress: Int?, max: Int?): Double? {
        if (progress == null || max == null || max <= 0) return null
        return (progress.toDouble() / max).coerceIn(0.0, 1.0)
    }

    /**
     * Clock from the notification's chronometer extras. [showChronometer]: EXTRA_SHOW_CHRONOMETER.
     * [countDown]: EXTRA_CHRONOMETER_COUNT_DOWN. [samsungChronometer]: Samsung's Now Bar chronometer is present
     * (it counts up from `when` unless [countDown]). [whenMs]: Notification.when.
     */
    fun clock(showChronometer: Boolean, countDown: Boolean, samsungChronometer: Boolean, whenMs: Long): Pair<LiveClock, Long?> {
        if (whenMs <= 0 || !(showChronometer || samsungChronometer)) return LiveClock.NONE to null
        return (if (countDown) LiveClock.DOWN else LiveClock.UP) to whenMs
    }

    /** ARGB int (signed, as Android stores it) to 0xRRGGBB, or null for 0/absent. */
    fun rgb(argb: Int?): Int? = argb?.takeIf { it != 0 }?.let { it and 0xFFFFFF }

    fun body(c: LiveContent): JSONObject {
        val b = JSONObject()
            .put("key", c.key)
            .put("pkg", c.pkg)
            .put("app", c.app)
            .put("title", c.title.take(TITLE_MAX))
            .put("status", c.status.take(STATUS_MAX))
            .put("postedAt", c.postedAt)
        fraction(c.progress, c.progressMax)?.let { b.put("progress", it) }
        if (c.indeterminate) b.put("indeterminate", true)
        when {
            c.clock == LiveClock.PAUSED -> {
                b.put("clock", "paused")
                c.clockText?.takeIf { it.isNotBlank() }?.let { b.put("clockText", it.take(16)) }
            }
            c.clock != LiveClock.NONE && c.clockAt != null -> {
                b.put("clock", if (c.clock == LiveClock.UP) "up" else "down").put("clockAt", c.clockAt)
                if (c.clock == LiveClock.DOWN) c.clockFrom?.takeIf { it < c.clockAt }?.let { b.put("clockFrom", it) }
            }
        }
        c.color?.let { b.put("color", String.format("#%06X", it and 0xFFFFFF)) }
        val acts = c.actions.filter { it.isNotBlank() }.take(ACTIONS_MAX).map { it.take(ACTION_MAX) }
        if (acts.isNotEmpty()) b.put("actions", org.json.JSONArray(acts))
        if (c.sub.isNotBlank()) b.put("sub", c.sub.take(TITLE_MAX))
        if (c.text.isNotBlank()) b.put("text", c.text.take(STATUS_MAX))
        if (c.chip.isNotBlank()) b.put("chip", c.chip.take(16))
        c.whenAt?.let { b.put("whenAt", it) }
        fun hex(rgb: Int) = String.format("#%06X", rgb and 0xFFFFFF)
        fun marks(list: List<LiveMark>) = org.json.JSONArray().also { a ->
            for (m in list) a.put(JSONObject().put("f", Math.round(m.f * 10_000) / 10_000.0).also { o -> m.color?.let { o.put("color", hex(it)) } })
        }
        if (c.segments.isNotEmpty()) b.put("segments", marks(c.segments))
        if (c.points.isNotEmpty()) b.put("points", marks(c.points))
        if (!c.styledByProgress) b.put("styled", false)
        val ms = c.metrics.take(METRICS_MAX)
        if (ms.isNotEmpty()) {
            val a = org.json.JSONArray()
            for (m in ms) {
                val o = JSONObject().put("label", m.label.take(40)).put("text", m.text.take(40))
                m.unit?.takeIf { it.isNotBlank() }?.let { o.put("unit", it.take(16)) }
                when (m.clock) {
                    LiveClock.UP, LiveClock.DOWN -> if (m.at != null) o.put("clock", if (m.clock == LiveClock.UP) "up" else "down").put("at", m.at)
                    LiveClock.PAUSED -> o.put("clock", "paused")
                    LiveClock.NONE -> Unit
                }
                m.color?.let { o.put("color", hex(it)) }
                a.put(o)
            }
            b.put("metrics", a)
            c.critical?.takeIf { it in ms.indices }?.let { b.put("critical", it) }
        }
        return b
    }

    /**
     * Total length of a Samsung Clock timer from its Now Bar `secondaryInfo`, e.g. "15 m / 14:36" or
     * "1 h 5 m 30 s / 15:40" (the part before " / "). Units h/m/s (also "hr", "min", "sec"); null if none parse.
     * Used only when the chronometer itself can't be read.
     */
    fun samsungTimerTotalMs(secondary: String?): Long? {
        val total = secondary?.substringBefore('/')?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val re = Regex("""(\d+)\s*(h|hr|hrs|hour|hours|m|min|mins|minute|minutes|s|sec|secs|second|seconds)\b""", RegexOption.IGNORE_CASE)
        var ms = 0L
        var any = false
        for (m in re.findAll(total)) {
            val n = m.groupValues[1].toLongOrNull() ?: continue
            any = true
            ms += n * when (m.groupValues[2].lowercase().first()) {
                'h' -> 3_600_000L
                'm' -> 60_000L
                else -> 1_000L
            }
        }
        return if (any && ms > 0) ms else null
    }

    /** Index of the action titled like a resume/start button, which means the clock is paused, or -1. */
    fun pausedByActions(titles: List<String>): Boolean =
        titles.any { t -> t.trim().lowercase().let { it == "resume" || it == "continue" || it == "start" } }

    /** (key, action index) of a `live_action` body, or null if the key is empty or the index is out of 0..2. */
    fun parseAction(body: JSONObject): Pair<String, Int>? {
        val key = body.optString("key")
        val i = body.optInt("i", -1)
        if (key.isEmpty() || i !in 0 until ACTIONS_MAX) return null
        return key to i
    }

    /** [icon]: base64 PNG of the app icon, sent once per app per subscription. */
    fun live(from: String, c: LiveContent, icon: String? = null, nowMs: Long = System.currentTimeMillis()) =
        Message.new(Message.T_LIVE, from, body(c).also { b -> icon?.let { b.put("icon", it) } }, nowMs)

    fun ended(from: String, key: String, nowMs: Long = System.currentTimeMillis()) =
        Message.new(Message.T_LIVE, from, JSONObject().put("key", key).put("ended", true), nowMs)
}

/**
 * Rate limits live cards over BLE. A change to what the Mac shows (title, status, clock, colour, actions)
 * goes out at once; a progress-only or chip-text-only change goes at most once per [PROGRESS_WINDOW_MS] (the latest value
 * is flushed after the window), and only when it moved by a whole percent; 100% goes at once.
 * Chronometers tick on the Mac, so a running clock needs no updates. Not thread-safe (main thread only).
 */
class LiveThrottle(private val maxKeys: Int = 64) {
    enum class Decision { SEND, LATER, DROP }

    private class Last(val sig: String, val pct: Int?, val chip: String, val clockAt: Long?, var at: Long)

    private val last = object : LinkedHashMap<String, Last>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Last>?) = size > maxKeys
    }

    /** Signature of what the Mac shows, without progress. */
    fun signature(c: LiveContent): String =
        listOf(c.title, c.status, c.indeterminate, c.clock, c.clockText, c.clockFrom, c.color, c.actions,
            c.sub, c.text, c.whenAt, c.segments, c.points, c.styledByProgress, c.metrics, c.critical)
            .joinToString("\u0001")

    fun check(c: LiveContent, nowMs: Long): Decision {
        val sig = signature(c)
        val pct = LiveMessages.fraction(c.progress, c.progressMax)?.let { (it * 100).toInt() }
        val prev = last[c.key]
        val d = when {
            prev == null || prev.sig != sig || clockMoved(prev.clockAt, c.clockAt) -> Decision.SEND
            prev.pct == pct && prev.chip == c.chip -> Decision.DROP
            pct == 100 || nowMs - prev.at >= PROGRESS_WINDOW_MS -> Decision.SEND
            else -> Decision.LATER
        }
        if (d == Decision.SEND) last[c.key] = Last(sig, pct, c.chip, c.clockAt, nowMs)
        return d
    }

    /**
     * Apps that tick their own countdown (Tomato) re-post every second with `when` recomputed as now +
     * remaining, so it jitters by milliseconds; only a real jump (more than [CLOCK_SLACK_MS]) is a change.
     */
    private fun clockMoved(a: Long?, b: Long?): Boolean =
        if (a == null || b == null) a != b else kotlin.math.abs(a - b) > CLOCK_SLACK_MS

    /** Lets the next progress change through at once (used by the delayed flush). */
    fun forgetTime(key: String) {
        last[key]?.at = Long.MIN_VALUE / 2
    }

    fun forget(key: String) {
        last.remove(key)
    }

    companion object {
        const val PROGRESS_WINDOW_MS = 2_000L
        const val CLOCK_SLACK_MS = 1_500L
    }
}
