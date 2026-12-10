package io.github.andrewhnn.foldsync.notif

import io.github.andrewhnn.foldsync.protocol.Message
import org.json.JSONObject

/**
 * Live Updates / Now Bar activities (docs/protocol.md, "Live activities (v6)"): ongoing notifications that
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
        return hasSamsungNowBar || template == PROGRESS_STYLE
    }
}

/** How the live card's clock runs. The Mac renders the running time itself, so updates are only on change. */
enum class LiveClock { NONE, UP, DOWN }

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
    /** Clock direction and its reference time (start for UP, finish for DOWN), ms since epoch. */
    val clock: LiveClock = LiveClock.NONE,
    val clockAt: Long? = null,
    /** Accent colour as 0xRRGGBB (alpha dropped), or null. */
    val color: Int? = null,
    /** Action titles, in order (index is the action id for a later `live_action`). */
    val actions: List<String> = emptyList(),
    val postedAt: Long,
)

object LiveMessages {
    const val TITLE_MAX = 128
    const val STATUS_MAX = 256
    const val ACTION_MAX = 40
    const val ACTIONS_MAX = 3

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
        if (c.clock != LiveClock.NONE && c.clockAt != null) {
            b.put("clock", if (c.clock == LiveClock.UP) "up" else "down").put("clockAt", c.clockAt)
        }
        c.color?.let { b.put("color", String.format("#%06X", it and 0xFFFFFF)) }
        val acts = c.actions.filter { it.isNotBlank() }.take(ACTIONS_MAX).map { it.take(ACTION_MAX) }
        if (acts.isNotEmpty()) b.put("actions", org.json.JSONArray(acts))
        return b
    }

    fun live(from: String, c: LiveContent, nowMs: Long = System.currentTimeMillis()) =
        Message.new(Message.T_LIVE, from, body(c), nowMs)

    fun ended(from: String, key: String, nowMs: Long = System.currentTimeMillis()) =
        Message.new(Message.T_LIVE, from, JSONObject().put("key", key).put("ended", true), nowMs)
}

/**
 * Skips a re-post of a live card whose visible content did not change, so a chronometer tick or a progress
 * nudge below one percent does not flood BLE. Not thread-safe (main thread only).
 */
class LiveThrottle(private val maxKeys: Int = 64) {
    private val last = object : LinkedHashMap<String, String>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?) = size > maxKeys
    }

    /** Signature of what the Mac shows; progress rounded to whole percent. */
    fun signature(c: LiveContent): String {
        val pct = LiveMessages.fraction(c.progress, c.progressMax)?.let { (it * 100).toInt() }
        return listOf(c.title, c.status, pct, c.indeterminate, c.clock, c.clockAt, c.color, c.actions)
            .joinToString("\u0001")
    }

    /** True if unchanged since the last send (drop it). Otherwise records it. */
    fun shouldDrop(c: LiveContent): Boolean {
        val sig = signature(c)
        if (last[c.key] == sig) return true
        last[c.key] = sig
        return false
    }

    fun forget(key: String) {
        last.remove(key)
    }
}
