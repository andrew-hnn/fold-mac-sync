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
import kotlinx.coroutines.flow.MutableSharedFlow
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
        LIVE(MacLive.CHANNEL, "Mac Live Activities", "The Mac's timers and the like, while they run", false),
    }

    /**
     * The running services post their notification again on this. Android drops what a hidden channel gets, and doesn't
     * bring it back when the channel is shown again.
     */
    val postAgain = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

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

    /** Shizuku runs, and the last change went through. */
    fun works() = !failed && ShizukuClipboard.usable()

    @Volatile private var failed = false

    /** [done] comes on the main thread, with false if only Android's own settings can do it now. */
    fun show(context: Context, kind: Kind, show: Boolean, done: (Boolean) -> Unit) {
        val app = context.applicationContext
        wait(app, kind, !show)
        // It was only waiting to be hidden.
        if (show && isShown(app, kind)) return done(true)
        if (!ShizukuClipboard.usable() || (show && !manager(app).areNotificationsEnabled())) return done(false)
        io.execute {
            val ok = if (show) write(app, kind, NotificationManager.IMPORTANCE_LOW) else hide(app, kind)
            if (ok && show) postAgain.tryEmit(Unit)
            main.post { done(ok) }
        }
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

    /** False if Android or Shizuku refused. */
    private fun hide(context: Context, kind: Kind): Boolean {
        val channel = manager(context).getNotificationChannel(kind.channel) ?: return true
        // Android undoes this once, when a channel carries its first service notification. So wait for that one.
        if (channel.importance != NotificationManager.IMPORTANCE_NONE) {
            if (kind.ofService && !hasCarriedService(channel)) return true
            if (!write(context, kind, NotificationManager.IMPORTANCE_NONE)) return false
        }
        wait(context, kind, false)
        return true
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
        (now == importance).also { failed = !it }
    } catch (t: Throwable) {
        Log.w(TAG, "${kind.channel}: not changed", t.cause ?: t)
        failed = true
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
