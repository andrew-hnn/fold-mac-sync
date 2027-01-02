package io.github.andrewhnn.foldsync.notif

import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Process
import android.util.Log
import androidx.core.content.edit
import io.github.andrewhnn.foldsync.FoldSyncApp
import io.github.andrewhnn.foldsync.handoff.MacHandoffInbox
import io.github.andrewhnn.foldsync.shizuku.ShizukuClipboard
import org.lsposed.hiddenapibypass.HiddenApiBypass
import rikka.shizuku.ShizukuBinderWrapper
import rikka.shizuku.SystemServiceHelper
import java.util.concurrent.Executors

/**
 * Hides Bridge's own notifications. Bridge's services must post one, and Android raises a quiet channel of a service
 * back to normal unless the user turned it off. So Bridge turns the channel off the way Settings does, as shell
 * through Shizuku: INotificationManager.updateNotificationChannelForPackage is open to shell, and it marks the choice
 * as the user's. The services run on without it. The same switches are in Android's settings for Bridge.
 */
object QuietNotices {
    enum class Kind(val channel: String, val label: String, val about: String, val ofService: Boolean) {
        SYNC(FoldSyncApp.CHANNEL_SYNC, "Sync status", "Always there while Bridge syncs", true),
        PODS(FoldSyncApp.CHANNEL_PODS, "AirPods", "Noise control, while they are connected", true),
        CAST(FoldSyncApp.CHANNEL_CAST, "AirPlay", "What is cast, with Stop", true),
        HANDOFF(MacHandoffInbox.CHANNEL, "Continue from Mac", "When the Mac has something open", false),
    }

    private const val TAG = "BridgeNotices"
    private const val WAITING = "to_hide"
    private val io = Executors.newSingleThreadExecutor { Thread(it, "notices") }
    private val main = Handler(Looper.getMainLooper())

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences("notices", Context.MODE_PRIVATE)
    private fun manager(context: Context) = context.getSystemService(NotificationManager::class.java)

    /** Kinds to hide as soon as that is possible. The two that are always there are hidden unless the owner wants them. */
    private fun waiting(context: Context): Set<String> =
        prefs(context).getStringSet(WAITING, null) ?: setOf(Kind.SYNC.name, Kind.PODS.name)

    private fun wait(context: Context, kind: Kind, on: Boolean) = synchronized(this) {
        prefs(context).edit { putStringSet(WAITING, waiting(context).let { if (on) it + kind.name else it - kind.name }) }
    }

    fun isShown(context: Context, kind: Kind): Boolean = manager(context).areNotificationsEnabled() &&
        manager(context).getNotificationChannel(kind.channel)?.importance != NotificationManager.IMPORTANCE_NONE

    fun isWaiting(context: Context, kind: Kind) = kind.name in waiting(context) && isShown(context, kind)

    /** Bridge can hide them itself: Shizuku runs, and Android hasn't refused. */
    fun canWrite() = !refused && ShizukuClipboard.usable()

    @Volatile private var refused = false

    /** False if only Android's own settings can do it now. [done] comes on the main thread. */
    fun show(context: Context, kind: Kind, show: Boolean, done: () -> Unit): Boolean {
        val app = context.applicationContext
        wait(app, kind, !show)
        if (!canWrite() || (show && !manager(app).areNotificationsEnabled())) return false
        io.execute {
            if (show) write(app, kind, NotificationManager.IMPORTANCE_LOW) else hide(app, kind)
            main.post(done)
        }
        return true
    }

    /**
     * Hides what still waits for it. Called when Shizuku arrives and when a service starts. Android can hold a service's
     * notification back for 10 seconds, hence the second look.
     */
    fun apply(context: Context) {
        val app = context.applicationContext
        for (after in longArrayOf(2_000, 12_000)) main.postDelayed({
            if (waiting(app).isNotEmpty() && ShizukuClipboard.usable()) io.execute {
                for (kind in Kind.entries) if (kind.name in waiting(app)) hide(app, kind)
            }
        }, after)
    }

    private fun hide(context: Context, kind: Kind) {
        val channel = manager(context).getNotificationChannel(kind.channel) ?: return
        // Android undoes this once, when a channel carries its first service notification. So wait for that one.
        if (channel.importance != NotificationManager.IMPORTANCE_NONE) {
            if (kind.ofService && !hasCarriedService(channel)) return
            if (!write(context, kind, NotificationManager.IMPORTANCE_NONE)) return
        }
        wait(context, kind, false)
    }

    @SuppressLint("BlockedPrivateApi", "PrivateApi")
    private fun write(context: Context, kind: Kind, importance: Int): Boolean = try {
        exempt
        val channel = checkNotNull(manager(context).getNotificationChannel(kind.channel)) { "no channel" }
        channel.importance = importance
        val remote = ShizukuBinderWrapper(SystemServiceHelper.getSystemService(Context.NOTIFICATION_SERVICE))
        val service = Class.forName("android.app.INotificationManager\$Stub").getMethod("asInterface", IBinder::class.java).invoke(null, remote)
        Class.forName("android.app.INotificationManager")
            .getMethod("updateNotificationChannelForPackage", String::class.java, Int::class.javaPrimitiveType, NotificationChannel::class.java)
            .invoke(service, context.packageName, Process.myUid(), channel)
        val now = manager(context).getNotificationChannel(kind.channel)?.importance
        Log.i(TAG, "${kind.channel}: importance $now, asked for $importance")
        (now == importance).also { refused = !it }
    } catch (t: Throwable) {
        Log.w(TAG, "${kind.channel}: not changed", t.cause ?: t)
        refused = true
        false
    }

    @SuppressLint("BlockedPrivateApi")
    private fun hasCarriedService(channel: NotificationChannel): Boolean = try {
        exempt
        NotificationChannel::class.java.getMethod("isUserVisibleTaskShown").invoke(channel) as Boolean
    } catch (t: Throwable) {
        true // not known on this Android: try
    }

    private val exempt by lazy {
        runCatching { HiddenApiBypass.addHiddenApiExemptions("Landroid/app/INotificationManager", "Landroid/app/NotificationChannel;") }.getOrDefault(false)
    }
}
