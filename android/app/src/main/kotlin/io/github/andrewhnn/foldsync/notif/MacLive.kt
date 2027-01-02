package io.github.andrewhnn.foldsync.notif

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import io.github.andrewhnn.foldsync.R
import io.github.andrewhnn.foldsync.ui.MainActivity
import org.json.JSONObject

/** What a `mac_live` message says (docs/protocol.md): one of the Mac's Live Activities, or its end. */
internal sealed interface MacLiveMessage {
    val key: String

    data class End(override val key: String) : MacLiveMessage

    /** At most one of the clocks, in seconds: [left] runs down, [passed] up, [stopped] stands still. */
    data class Show(override val key: String, val app: String, val text: String?, val left: Long?, val passed: Long?, val stopped: Long?) : MacLiveMessage

    companion object {
        const val TYPE = "mac_live"
        const val CAPABILITY = "macLive"
        private const val MAX_SECONDS = 100L * 3600

        fun parse(body: JSONObject): MacLiveMessage? {
            val key = (body.opt("key") as? String)?.takeIf { it.length in 1..200 } ?: return null
            if (body.opt("end") == true) return End(key)
            val app = (body.opt("app") as? String)?.trim()?.take(80)?.ifEmpty { null } ?: return null
            fun seconds(name: String) = (body.opt(name) as? Number)?.toLong()?.takeIf { it in 0..MAX_SECONDS }
            val left = seconds("left")
            val passed = if (left == null) seconds("passed") else null
            val stopped = if (left == null && passed == null) seconds("stopped") else null
            return Show(key, app, (body.opt("text") as? String)?.trim()?.take(200)?.ifEmpty { null }, left, passed, stopped)
        }

        /** As the Mac shows it. */
        fun clock(seconds: Long): String =
            if (seconds >= 3600) "%d:%02d:%02d".format(seconds / 3600, seconds / 60 % 60, seconds % 60) else "%d:%02d".format(seconds / 60, seconds % 60)
    }
}

/**
 * The Mac's Live Activities as Android's live notifications (Live Updates, Android 16): on the lock screen and as a chip in the
 * status bar. Only while the Mac is connected. All calls on the main thread.
 */
internal object MacLive {
    /** Made in FoldSyncApp. */
    const val CHANNEL = "mac_live"
    private const val NOTIFICATION = 29
    private const val MAX = 8
    /** Notification.EXTRA_REQUEST_PROMOTED_ONGOING. */
    private const val PROMOTE = "android.requestPromotedOngoing"
    /** Until Android lists what was just posted. */
    private const val LISTED_MS = 1_000L

    private const val OVER_MS = 5_000L

    /** When each was posted last. */
    private val posted = mutableMapOf<String, Long>()

    fun receive(context: Context, body: JSONObject) {
        val manager = context.getSystemService(NotificationManager::class.java)
        when (val message = MacLiveMessage.parse(body)) {
            null -> {}
            is MacLiveMessage.End -> {
                posted.remove(message.key)
                manager.cancel(message.key, NOTIFICATION)
            }
            is MacLiveMessage.Show -> {
                val before = posted[message.key]
                if (before == null && posted.size >= MAX) return
                val now = SystemClock.elapsedRealtime()
                // Swiped away: it stays away until the Mac starts another.
                if (before != null && now - before > LISTED_MS && manager.activeNotifications.none { it.tag == message.key && it.id == NOTIFICATION }) return
                posted[message.key] = now
                manager.notify(message.key, NOTIFICATION, build(context, message))
            }
        }
    }

    /** The Mac is out of reach and can't say when they end. */
    fun clear(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java)
        // Also those of an earlier process.
        for (old in manager.activeNotifications) if (old.id == NOTIFICATION && old.tag != null) manager.cancel(old.tag, NOTIFICATION)
        for (key in posted.keys) manager.cancel(key, NOTIFICATION)
        posted.clear()
    }

    private fun build(context: Context, live: MacLiveMessage.Show): Notification {
        val stopped = live.stopped?.let { if (it == 0L) MacLiveMessage.clock(0) else context.getString(R.string.mac_live_stopped, MacLiveMessage.clock(it)) }
        val text = listOfNotNull(stopped, live.text).joinToString(" · ").ifEmpty { context.getString(R.string.mac_live_on_mac) }
        val builder = Notification.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_sync)
            .setContentTitle(live.app)
            .setContentText(text)
            .setContentIntent(PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE))
            .setCategory(if (live.left != null) Notification.CATEGORY_ALARM else Notification.CATEGORY_STATUS)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setLocalOnly(true)
            .addExtras(Bundle().apply { putBoolean(PROMOTE, true) })
        val now = System.currentTimeMillis()
        when {
            live.left != null -> builder.setWhen(now + live.left * 1000).setShowWhen(true).setUsesChronometer(true).setChronometerCountDown(true)
                // It would count on below zero. The Mac may be locked or slow to say that it's over.
                .setTimeoutAfter(live.left * 1000 + OVER_MS)
            live.passed != null -> builder.setWhen(now - live.passed * 1000).setShowWhen(true).setUsesChronometer(true)
            else -> {
                builder.setShowWhen(false)
                if (Build.VERSION.SDK_INT >= 36) builder.setShortCriticalText(live.stopped?.let(MacLiveMessage::clock) ?: live.text ?: live.app)
            }
        }
        return builder.build()
    }
}
