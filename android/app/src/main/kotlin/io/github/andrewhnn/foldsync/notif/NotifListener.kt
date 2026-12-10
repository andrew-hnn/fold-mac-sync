package io.github.andrewhnn.foldsync.notif

import android.app.ActivityOptions
import android.app.Notification
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.service.notification.NotificationListenerService
import android.service.notification.NotificationListenerService.Ranking
import android.service.notification.NotificationListenerService.RankingMap
import android.service.notification.StatusBarNotification
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.widget.Chronometer
import android.widget.FrameLayout
import android.widget.RemoteViews
import io.github.andrewhnn.foldsync.call.CallMirror
import java.io.ByteArrayOutputStream

/**
 * Mirrors posted notifications to the Mac (docs/protocol.md, "Notifications (v2)"). Silent: no toasts,
 * no notifications of its own.
 *
 * Component (grant via adb, since sideloaded apps hit "restricted settings"):
 *   adb shell cmd notification allow_listener io.github.andrewhnn.foldsync/io.github.andrewhnn.foldsync.notif.NotifListener
 *
 * Callbacks run on the main thread; all state below is main-thread only.
 */
class NotifListener : NotificationListenerService() {

    companion object {
        private const val TAG = "FoldSyncNotif"
        private const val ICON_PX = 48

        @Volatile private var instance: NotifListener? = null

        /** Notification.FLAG_PROMOTED_ONGOING (API 36). */
        private const val FLAG_PROMOTED_ONGOING = 0x00040000

        /** Mac pressed a live card's button. Safe from any thread. */
        fun liveActionFromMac(key: String, index: Int) {
            Handler(Looper.getMainLooper()).post {
                val l = instance ?: run { Log.i(TAG, "live_action: listener not connected"); return@post }
                l.fireLiveAction(key, index)
            }
        }

        /** The Mac (re)subscribed: re-send the live cards showing now. Safe from any thread. */
        fun resendLive() {
            Handler(Looper.getMainLooper()).post { instance?.resendAllLive() }
        }

        fun component(context: Context) = ComponentName(context, NotifListener::class.java)

        /** Mac dismissed [key]: cancel it here. Safe from any thread; no-op if the listener is not connected. */
        fun cancelFromMac(key: String) {
            if (key.isEmpty()) return
            Handler(Looper.getMainLooper()).post {
                val l = instance ?: run { Log.i(TAG, "dismiss from Mac: listener not connected"); return@post }
                l.mirrored.remove(key) // do not echo a notif_dismiss back to the Mac
                l.throttle.forget(key)
                try {
                    l.cancelNotification(key)
                } catch (e: Exception) {
                    Log.w(TAG, "cancelNotification failed", e)
                }
            }
        }

        /** The content intent of the live notification [key] (to open it on another display), if any. */
        fun contentIntent(key: String): android.app.PendingIntent? {
            val l = instance ?: return null
            return runCatching { l.getActiveNotifications(arrayOf(key)) }.getOrNull()
                ?.firstOrNull { it.key == key }?.notification?.contentIntent
        }

        /**
         * Mac sent a quick reply for [key]: fill the reply action's RemoteInput with [text] and fire it.
         * Safe from any thread. Logs the outcome only, never the text.
         */
        fun replyFromMac(key: String, text: String) {
            if (key.isEmpty() || text.isBlank()) return
            Handler(Looper.getMainLooper()).post {
                val l = instance ?: run { Log.i(TAG, "reply from Mac: listener not connected"); return@post }
                l.sendReply(key, text)
            }
        }
    }

    /** Reply action per mirrored key (fallback when the notification is no longer in the active list). */
    private val replyActions = object : LinkedHashMap<String, Notification.Action>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Notification.Action>?) = size > 64
    }

    private val mirrored = BoundedKeySet(512)
    /** Live-activity keys currently mirrored to the Mac, so removal sends a `live` end. */
    private val mirroredLive = BoundedKeySet(128)
    private val throttle = NotifThrottle()
    private val liveThrottle = LiveThrottle()
    private val iconsSent = HashSet<String>()
    private var iconsGeneration = -1
    /** Rendered icons by pkg ("" = could not render/too large), so a reconnect does not re-render. */
    private val iconCache = object : LinkedHashMap<String, String>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?) = size > 64
    }

    override fun onListenerConnected() {
        instance = this
    }

    override fun onListenerDisconnected() {
        if (instance === this) instance = null
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        super.onDestroy()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?, rankingMap: RankingMap?) {
        if (sbn == null) return
        try {
            handlePosted(sbn, rankingMap)
        } catch (e: Exception) {
            Log.w(TAG, "onNotificationPosted failed", e)
        }
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        val key = sbn?.key ?: return
        throttle.forget(key)
        replyActions.remove(key)
        pendingLive.remove(key)
        if (mirroredLive.remove(key)) {
            liveThrottle.forget(key)
            val sink = NotifBridge.sink ?: return
            if (!sink.macSubscribed) return
            sink.sendToMac(LiveMessages.ended(sink.deviceId, key))
            return
        }
        if (!mirrored.remove(key)) return
        val sink = NotifBridge.sink ?: return
        if (!sink.macSubscribed) return // not queued (protocol)
        sink.sendToMac(NotifMessages.dismiss(sink.deviceId, key))
    }

    private fun handlePosted(sbn: StatusBarNotification, rankingMap: RankingMap?) {
        val n = sbn.notification ?: return
        val extras = n.extras ?: Bundle()
        val pkg = sbn.packageName

        val isMessaging = extras.getString(Notification.EXTRA_TEMPLATE) == Notification.MessagingStyle::class.java.name
        val last = if (isMessaging) lastMessage(extras) else null
        val title = (
            extras.getCharSequence(Notification.EXTRA_TITLE)
                ?: extras.getCharSequence(Notification.EXTRA_TITLE_BIG)
                ?: extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE)
            )?.toString().orEmpty()
        val text = NotifMessages.pickText(
            text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString(),
            bigText = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString(),
            lastSender = last?.first,
            lastMessage = last?.second,
        )

        var importance = NotifFilter.IMPORTANCE_UNSPECIFIED
        val map = rankingMap ?: runCatching { currentRanking }.getOrNull()
        if (map != null) {
            val r = Ranking()
            if (map.getRanking(sbn.key, r)) importance = r.importance
        }

        val prefs = NotifPrefs.get(this)
        val ongoing = (n.flags and Notification.FLAG_ONGOING_EVENT) != 0
        val template = extras.getString(Notification.EXTRA_TEMPLATE)
        val hasNowBar = extras.keySet().any { it.startsWith(LiveDetect.SAMSUNG_PREFIX) }
        val groupSummary = (n.flags and Notification.FLAG_GROUP_SUMMARY) != 0
        if (!groupSummary && pkg != packageName &&
            LiveDetect.isLive(isPromoted(n), hasNowBar, template, ongoing)
        ) {
            handleLive(sbn, n, extras, pkg)
            return
        }
        val result = NotifFilter.check(
            pkg = pkg,
            ownPkg = packageName,
            ongoing = ongoing,
            foregroundService = (n.flags and Notification.FLAG_FOREGROUND_SERVICE) != 0,
            groupSummary = (n.flags and Notification.FLAG_GROUP_SUMMARY) != 0,
            importance = importance,
            title = title,
            text = text,
            masterEnabled = prefs.masterEnabled,
            appEnabled = prefs.isAppEnabled(pkg),
            callCategory = n.category == Notification.CATEGORY_CALL,
            callMirroring = CallMirror.active,
        )
        val appInfo = appInfo(pkg, extras)
        val label = appInfo?.let { runCatching { it.loadLabel(packageManager).toString() }.getOrNull() } ?: pkg
        if (NotifFilter.isUserVisibleApp(result)) prefs.markSeen(pkg, label)
        if (result != NotifFilter.Result.MIRROR) return

        val sink = NotifBridge.sink ?: return
        if (!sink.macSubscribed) return // not queued (protocol)
        val key = sbn.key
        if (throttle.shouldDrop(key, title, text, System.currentTimeMillis())) return

        if (sink.subscriptionGeneration != iconsGeneration) {
            iconsGeneration = sink.subscriptionGeneration
            iconsSent.clear()
        }
        val icon = if (pkg !in iconsSent) {
            iconsSent.add(pkg)
            iconFor(pkg, appInfo)
        } else {
            null
        }
        val replyAct = replyAction(n)
        if (replyAct != null) replyActions[key] = replyAct else replyActions.remove(key)
        val content = NotifContent(
            key = key,
            pkg = pkg,
            app = label,
            title = title,
            text = text,
            sub = extras.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString(),
            conv = isMessaging,
            postedAt = sbn.postTime,
            reply = replyAct != null,
        )
        if (sink.sendToMac(NotifMessages.notif(sink.deviceId, content, icon))) {
            mirrored.add(key)
        } else {
            throttle.forget(key)
        }
    }

    // ---- Live activities (v7) ----

    /** Android 16 Notification.FLAG_PROMOTED_ONGOING (0x40000); read by value so compileSdk 35 builds. */
    private fun isPromoted(n: Notification) = (n.flags and FLAG_PROMOTED_ONGOING) != 0

    /** Latest unsent live content per key, flushed by [flushLive] after the progress throttle window. */
    private val pendingLive = HashMap<String, LiveContent>()
    private val liveIconsSent = HashSet<String>()
    private var liveIconsGeneration = -1
    private val handler = Handler(Looper.getMainLooper())

    private fun handleLive(sbn: StatusBarNotification, n: Notification, extras: Bundle, pkg: String) {
        val prefs = NotifPrefs.get(this)
        if (!prefs.masterEnabled || !prefs.isAppEnabled(pkg)) return
        val sink = NotifBridge.sink ?: return
        if (!sink.macSubscribed) return // re-sent on subscribe by resendLive()
        val content = liveContent(sbn, n, extras, pkg)
        sendLive(content)
    }

    private fun sendLive(c: LiveContent) {
        val sink = NotifBridge.sink ?: return
        if (!sink.macSubscribed) return
        when (liveThrottle.check(c, System.currentTimeMillis())) {
            LiveThrottle.Decision.DROP -> return
            LiveThrottle.Decision.LATER -> {
                val first = !pendingLive.containsKey(c.key)
                pendingLive[c.key] = c
                if (first) handler.postDelayed({ flushLive(c.key) }, LiveThrottle.PROGRESS_WINDOW_MS)
                return
            }
            LiveThrottle.Decision.SEND -> Unit
        }
        pendingLive.remove(c.key)
        // The app icon goes with the first card of each app per subscription (the Mac keeps it).
        if (sink.subscriptionGeneration != liveIconsGeneration) {
            liveIconsGeneration = sink.subscriptionGeneration
            liveIconsSent.clear()
        }
        val icon = if (c.pkg !in liveIconsSent) iconFor(c.pkg, appInfo(c.pkg, Bundle.EMPTY)) else null
        if (sink.sendToMac(LiveMessages.live(sink.deviceId, c, icon))) {
            mirroredLive.add(c.key)
            if (icon != null) liveIconsSent.add(c.pkg)
        } else {
            liveThrottle.forget(c.key)
        }
    }

    private fun flushLive(key: String) {
        val c = pendingLive.remove(key) ?: return // removed meanwhile
        liveThrottle.forgetTime(key)
        sendLive(c)
    }

    private fun liveContent(sbn: StatusBarNotification, n: Notification, extras: Bundle, pkg: String): LiveContent {
        val sp = LiveDetect.SAMSUNG_PREFIX
        fun cs(k: String) = extras.getCharSequence(k)?.toString()?.takeIf { it.isNotBlank() }
        val title = cs(sp + "nowbarPrimaryInfo") ?: cs(sp + "primaryInfo")
            ?: cs(Notification.EXTRA_TITLE) ?: cs(Notification.EXTRA_TITLE_BIG) ?: ""
        val secondary = cs(sp + "secondaryInfo")
        val chipText = cs("android.shortCriticalText")
        var status = secondary ?: chipText ?: cs(Notification.EXTRA_TEXT) ?: ""
        val actionTitles = n.actions.orEmpty().map { it.title?.toString().orEmpty() }

        // ProgressStyle (segments, points) and MetricStyle, read through the recovered style.
        val (ps, metricStyle) = LiveStyleReader.read(this, n, extras.getString(Notification.EXTRA_TEMPLATE))
        val max = ps?.max ?: extras.getInt(Notification.EXTRA_PROGRESS_MAX, 0)
        val indeterminate = ps?.indeterminate ?: extras.getBoolean(Notification.EXTRA_PROGRESS_INDETERMINATE, false)
        val progress: Int? = if (max > 0) ps?.progress ?: extras.getInt(Notification.EXTRA_PROGRESS, 0) else null
        val progressMax: Int? = if (max > 0) max else null

        // Clock: Samsung's own chronometer RemoteViews first (exact base and direction), then the standard extras.
        var clock = LiveClock.NONE
        var clockAt: Long? = null
        var clockText: String? = null
        val samsung = readSamsungChronometer(extras)
        val paused = LiveMessages.pausedByActions(actionTitles)
        if (samsung != null) {
            if (paused) {
                clock = LiveClock.PAUSED
                clockText = samsung.text
            } else {
                clock = if (samsung.down) LiveClock.DOWN else LiveClock.UP
                clockAt = samsung.wallBase
            }
        } else {
            val (c, at) = LiveMessages.clock(
                showChronometer = extras.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER, false),
                countDown = extras.getBoolean(Notification.EXTRA_CHRONOMETER_COUNT_DOWN, false),
                samsungChronometer = extras.containsKey(sp + "chronometerRemoteViewTag"),
                whenMs = n.`when`,
            )
            clock = c
            clockAt = at
            // Samsung Clock timer without a readable chronometer: finish = when + the total in secondaryInfo.
            val total = LiveMessages.samsungTimerTotalMs(secondary)
            if (total != null && extras.getString(sp + "chronometerRemoteViewTag")?.contains("timer") == true) {
                clock = LiveClock.DOWN
                clockAt = n.`when` + total
            }
            if (paused && clock != LiveClock.NONE) {
                clock = LiveClock.PAUSED
                clockAt = null
            }
        }
        // A chip that ticks like a clock ("24:51") with the header time ahead is a countdown to that time
        // (Tomato re-posts every second to tick it): let the Mac tick it instead of sending every second.
        var chip = chipText.orEmpty()
        if (clock == LiveClock.NONE && LiveMessages.chipIsClock(chipText) && n.`when` > System.currentTimeMillis() + 1_000) {
            clock = LiveClock.DOWN
            clockAt = n.`when`
            chip = ""
            if (status == chipText) status = cs(Notification.EXTRA_TEXT) ?: ""
        }
        // A countdown also carries its start, so the Mac can draw the remaining fraction itself.
        val clockFrom = if (clock == LiveClock.DOWN && clockAt != null && n.`when` in 1 until clockAt) n.`when` else null

        val chipBg = if (extras.containsKey(sp + "chipBgColor")) extras.getInt(sp + "chipBgColor") else null
        val appInfo = appInfo(pkg, extras)
        val label = appInfo?.let { runCatching { it.loadLabel(packageManager).toString() }.getOrNull() } ?: pkg
        return LiveContent(
            key = sbn.key,
            pkg = pkg,
            app = label,
            title = title,
            status = status,
            progress = progress,
            progressMax = progressMax,
            indeterminate = indeterminate && max == 0 && progress == null,
            clock = clock,
            clockAt = clockAt,
            clockText = clockText,
            clockFrom = clockFrom,
            color = LiveMessages.rgb(chipBg ?: n.color.takeIf { it != Notification.COLOR_DEFAULT }),
            actions = n.actions.orEmpty().filter { it.remoteInputs.isNullOrEmpty() }
                .map { it.title?.toString().orEmpty() },
            postedAt = sbn.postTime,
            sub = cs(Notification.EXTRA_SUB_TEXT).orEmpty(),
            // Samsung cards put their detail in secondaryInfo (already in status); others use contentText.
            text = if (secondary != null) "" else (cs(Notification.EXTRA_TEXT) ?: cs(Notification.EXTRA_BIG_TEXT)).orEmpty(),
            chip = chip,
            // The header time, only when it lies ahead (an end or arrival time; a past one is just the post time).
            whenAt = n.`when`.takeIf {
                clock == LiveClock.NONE && extras.getBoolean(Notification.EXTRA_SHOW_WHEN, true) &&
                    it > System.currentTimeMillis() + 30_000
            },
            segments = ps?.segments.orEmpty(),
            points = ps?.points.orEmpty(),
            styledByProgress = ps?.styledByProgress ?: true,
            metrics = metricStyle?.metrics.orEmpty(),
            critical = metricStyle?.critical,
        )
    }

    private class SamsungChrono(val wallBase: Long, val down: Boolean, val text: String?)

    /**
     * Inflates Samsung's `chronometerRemoteView` and reads its Chronometer (found by
     * `chronometerRemoteViewTag`): base (elapsedRealtime, converted to wall time) and direction. Null if absent
     * or it can't be inflated.
     */
    private fun readSamsungChronometer(extras: Bundle): SamsungChrono? {
        val sp = LiveDetect.SAMSUNG_PREFIX
        @Suppress("DEPRECATION")
        val rv = runCatching { extras.getParcelable<RemoteViews>(sp + "chronometerRemoteView") }.getOrNull() ?: return null
        val tag = extras.getString(sp + "chronometerRemoteViewTag")
        return try {
            val root = rv.apply(this, FrameLayout(this))
            val chrono = (tag?.let { root.findViewWithTag<View>(it) } as? Chronometer)
                ?: findChronometer(root) ?: return null
            val wall = System.currentTimeMillis() - SystemClock.elapsedRealtime() + chrono.base
            SamsungChrono(wall, chrono.isCountDown, chrono.text?.toString())
        } catch (e: Exception) {
            Log.w(TAG, "chronometer RemoteViews unreadable: ${e.javaClass.simpleName}")
            null
        }
    }

    private fun findChronometer(v: View): Chronometer? {
        if (v is Chronometer) return v
        if (v is ViewGroup) for (i in 0 until v.childCount) findChronometer(v.getChildAt(i))?.let { return it }
        return null
    }

    /** Mac pressed button [index] of live card [key]: fire that action's PendingIntent. */
    private fun fireLiveAction(key: String, index: Int) {
        val sbn = runCatching { getActiveNotifications(arrayOf(key)) }.getOrNull()?.firstOrNull { it.key == key }
        val action = sbn?.notification?.actions.orEmpty().filter { it.remoteInputs.isNullOrEmpty() }.getOrNull(index)
        val pi = action?.actionIntent
        if (pi == null) {
            Log.i(TAG, "live_action: no action $index for key")
            return
        }
        try {
            val options = if (Build.VERSION.SDK_INT >= 34) {
                ActivityOptions.makeBasic()
                    .setPendingIntentBackgroundActivityStartMode(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED)
                    .toBundle()
            } else {
                null
            }
            pi.send(this, 0, null, null, null, null, options)
            Log.i(TAG, "live_action: sent $index")
        } catch (e: Exception) {
            Log.w(TAG, "live_action: send failed: ${e.javaClass.simpleName}")
        }
    }

    /** New Mac subscription: send every live card currently showing (live state is not queued, so re-sync). */
    private fun resendAllLive() {
        val active = runCatching { activeNotifications }.getOrNull() ?: return
        for (sbn in active) {
            liveThrottle.forget(sbn.key)
            mirroredLive.remove(sbn.key)
            try {
                handlePosted(sbn, null)
            } catch (e: Exception) {
                Log.w(TAG, "resend live failed", e)
            }
        }
    }

    /** The quick-reply action (free-form RemoteInput, REPLY semantic preferred), or null. */
    private fun replyAction(n: Notification): Notification.Action? {
        val actions = n.actions ?: return null
        val idx = ReplyActionPicker.pick(
            actions.map { a ->
                ReplyActionPicker.ActionInfo(
                    semanticAction = a.semanticAction,
                    hasFreeFormInput = a.actionIntent != null && a.remoteInputs?.any { it.allowFreeFormInput } == true,
                )
            },
        )
        return if (idx >= 0) actions[idx] else null
    }

    private fun sendReply(key: String, text: String) {
        // Prefer the live notification (its action may have been refreshed), else the cached action.
        val live = runCatching { getActiveNotifications(arrayOf(key)) }.getOrNull()
            ?.firstOrNull { it.key == key }?.notification?.let { replyAction(it) }
        val action = live ?: replyActions[key]
        if (action == null) {
            Log.i(TAG, "reply from Mac: no reply action for key (live=${live != null})")
            return
        }
        val inputs = action.remoteInputs?.filter { it.allowFreeFormInput }.orEmpty()
        if (inputs.isEmpty() || action.actionIntent == null) {
            Log.i(TAG, "reply from Mac: action has no free-form input")
            return
        }
        val results = Bundle()
        for (ri in inputs) results.putCharSequence(ri.resultKey, text)
        val intent = Intent()
        RemoteInput.addResultsToIntent(inputs.toTypedArray(), intent, results)
        RemoteInput.setResultsSource(intent, RemoteInput.SOURCE_FREE_FORM_INPUT)
        try {
            val options = if (Build.VERSION.SDK_INT >= 34) {
                ActivityOptions.makeBasic()
                    .setPendingIntentBackgroundActivityStartMode(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED)
                    .toBundle()
            } else {
                null
            }
            action.actionIntent.send(this, 0, intent, null, null, null, options)
            Log.i(TAG, "reply from Mac: sent (live=${live != null})")
        } catch (e: PendingIntent.CanceledException) {
            Log.w(TAG, "reply from Mac: action intent canceled")
            replyActions.remove(key)
        } catch (e: Exception) {
            Log.w(TAG, "reply from Mac: send failed: ${e.javaClass.simpleName}")
        }
    }

    /** Last MessagingStyle message as (sender, text). A null sender means the device user. */
    private fun lastMessage(extras: Bundle): Pair<String?, String>? {
        @Suppress("DEPRECATION")
        val arr = extras.getParcelableArray(Notification.EXTRA_MESSAGES) ?: return null
        val m = runCatching { Notification.MessagingStyle.Message.getMessagesFromBundleArray(arr) }
            .getOrNull()?.lastOrNull() ?: return null
        val body = m.text?.toString()?.takeIf { it.isNotBlank() } ?: return null
        val sender = m.senderPerson?.name?.toString() ?: "You"
        return sender to body
    }

    @Suppress("DEPRECATION")
    private fun appInfo(pkg: String, extras: Bundle): ApplicationInfo? = try {
        packageManager.getApplicationInfo(pkg, 0)
    } catch (e: PackageManager.NameNotFoundException) {
        // The system stores the poster's ApplicationInfo in the extras ("android.appInfo").
        runCatching { extras.getParcelable<ApplicationInfo>("android.appInfo") }.getOrNull()
    }

    /** Base64 48x48 PNG of the app icon, or null. Cached per pkg. */
    private fun iconFor(pkg: String, appInfo: ApplicationInfo?): String? {
        iconCache[pkg]?.let { return it.ifEmpty { null } }
        val encoded = try {
            val d = if (appInfo != null) packageManager.getApplicationIcon(appInfo) else packageManager.getApplicationIcon(pkg)
            val bmp = Bitmap.createBitmap(ICON_PX, ICON_PX, Bitmap.Config.ARGB_8888)
            d.setBounds(0, 0, ICON_PX, ICON_PX)
            d.draw(Canvas(bmp))
            val out = ByteArrayOutputStream()
            bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
            bmp.recycle()
            NotifMessages.encodeIcon(out.toByteArray())
        } catch (e: Exception) {
            Log.w(TAG, "icon render failed for $pkg", e)
            null
        }
        iconCache[pkg] = encoded.orEmpty()
        return encoded
    }
}
