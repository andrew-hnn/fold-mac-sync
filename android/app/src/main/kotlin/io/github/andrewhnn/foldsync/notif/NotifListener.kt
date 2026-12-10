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
import android.service.notification.NotificationListenerService
import android.service.notification.NotificationListenerService.Ranking
import android.service.notification.NotificationListenerService.RankingMap
import android.service.notification.StatusBarNotification
import android.util.Log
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
        val result = NotifFilter.check(
            pkg = pkg,
            ownPkg = packageName,
            ongoing = (n.flags and Notification.FLAG_ONGOING_EVENT) != 0,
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
