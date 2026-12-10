package io.github.andrewhnn.foldsync.shizuku

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Process
import android.util.Log
import io.github.andrewhnn.foldsync.BuildConfig
import io.github.andrewhnn.foldsync.service.SyncState
import rikka.shizuku.Shizuku
import java.util.concurrent.Executors

/**
 * App-side half of the automatic Fold -> Mac clipboard: binds [ClipUserService] through Shizuku
 * while Shizuku is running, permission is granted and the toggle is on, and re-attaches when
 * Shizuku restarts. Owned by SyncService; all public methods run on the main thread.
 */
class ShizukuClipboard(context: Context, private val onText: (String) -> Unit) {

    enum class Availability { NOT_INSTALLED, NOT_RUNNING, UNSUPPORTED, NEEDS_PERMISSION, OFF, READY }

    enum class Status { NOT_INSTALLED, NOT_RUNNING, UNSUPPORTED, NEEDS_PERMISSION, OFF, STARTING, ACTIVE, ERROR }

    companion object {
        private const val TAG = "FoldSyncShizuku"
        const val SHIZUKU_PACKAGE = "moe.shizuku.privileged.api"
        private const val PREFS = "settings"
        private const val KEY_ENABLED = "shizuku_clipboard"
        private const val RETRY_MS = 3_000L

        /** "Automatic clipboard (Shizuku)" toggle; defaults on, so it is active once permission is granted. */
        fun isEnabled(context: Context): Boolean =
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_ENABLED, true)

        fun setEnabled(context: Context, enabled: Boolean) {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_ENABLED, enabled).apply()
        }

        fun isInstalled(context: Context): Boolean = try {
            context.packageManager.getPackageInfo(SHIZUKU_PACKAGE, 0)
            true
        } catch (e: PackageManager.NameNotFoundException) {
            false
        }

        fun hasPermission(): Boolean = try {
            Shizuku.pingBinder() && !Shizuku.isPreV11() &&
                Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        } catch (t: Throwable) {
            false
        }

        /** Static checks, usable from the UI whether or not SyncService runs. */
        fun availability(context: Context): Availability = try {
            when {
                !Shizuku.pingBinder() ->
                    if (isInstalled(context)) Availability.NOT_RUNNING else Availability.NOT_INSTALLED
                Shizuku.isPreV11() -> Availability.UNSUPPORTED
                Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED -> Availability.NEEDS_PERMISSION
                !isEnabled(context) -> Availability.OFF
                else -> Availability.READY
            }
        } catch (t: Throwable) {
            Log.w(TAG, "availability check failed", t)
            Availability.NOT_RUNNING
        }
    }

    private val app = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    /** Binder calls to the UserService stay off the main thread. */
    private val io = Executors.newSingleThreadExecutor { r -> Thread(r, "shizuku-clip") }

    private var started = false
    private var bound = false
    @Volatile private var service: IClipService? = null

    private val userServiceArgs = Shizuku.UserServiceArgs(
        ComponentName(BuildConfig.APPLICATION_ID, ClipUserService::class.java.name),
    )
        .daemon(false)
        .processNameSuffix("clip")
        .debuggable(BuildConfig.DEBUG)
        .version(BuildConfig.VERSION_CODE)

    private val binderReceived = Shizuku.OnBinderReceivedListener { refresh() }
    private val binderDead = Shizuku.OnBinderDeadListener { onShizukuDead() }
    private val permissionResult = Shizuku.OnRequestPermissionResultListener { _, _ -> refresh() }
    private val retry = Runnable { refresh() }

    private val callback = object : IClipCallback.Stub() {
        override fun onClip(text: String?) {
            Log.d(TAG, "callback: ${text?.length ?: -1} chars, started=$started")
            if (!text.isNullOrEmpty()) main.post { if (started) onText(text) }
        }
    }

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            if (binder == null || !binder.pingBinder()) {
                publish(Status.ERROR, "clipboard service did not start")
                return
            }
            val svc = IClipService.Stub.asInterface(binder)
            service = svc
            val userId = Process.myUid() / 100_000 // UserHandle.PER_USER_RANGE
            io.execute {
                val result = try {
                    svc.start(callback, userId) ?: "error null result"
                } catch (t: Throwable) {
                    "error ${t.javaClass.simpleName}: ${t.message}"
                }
                Log.i(TAG, "UserService start: $result")
                main.post {
                    if (service !== svc) return@post
                    if (result.startsWith("ok")) {
                        publish(Status.ACTIVE, result.removePrefix("ok").trim())
                    } else {
                        publish(Status.ERROR, result.removePrefix("error").trim())
                    }
                }
            }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            // The UserService process died (Shizuku stopped or it crashed). Retry if still wanted.
            service = null
            bound = false
            if (started) {
                publishAvailability()
                main.removeCallbacks(retry)
                main.postDelayed(retry, RETRY_MS)
            }
        }
    }

    fun start() {
        if (started) return
        started = true
        Shizuku.addBinderReceivedListenerSticky(binderReceived, main)
        Shizuku.addBinderDeadListener(binderDead, main)
        Shizuku.addRequestPermissionResultListener(permissionResult, main)
        refresh()
    }

    fun stop() {
        if (!started) return
        started = false
        main.removeCallbacks(retry)
        Shizuku.removeBinderReceivedListener(binderReceived)
        Shizuku.removeBinderDeadListener(binderDead)
        Shizuku.removeRequestPermissionResultListener(permissionResult)
        unbind()
        io.shutdown()
        SyncState.update { it.copy(shizuku = null, shizukuDetail = null) }
    }

    /** Re-evaluates state (toggle changed, permission granted, Shizuku (re)started). */
    fun refresh() {
        if (!started) return
        if (availability(app) == Availability.READY) bind() else {
            unbind()
            publishAvailability()
        }
    }

    private fun bind() {
        if (bound) return
        try {
            publish(Status.STARTING, null)
            Shizuku.bindUserService(userServiceArgs, connection)
            bound = true
        } catch (t: Throwable) {
            Log.w(TAG, "bindUserService failed", t)
            publish(Status.ERROR, t.message)
        }
    }

    private fun unbind() {
        val svc = service
        service = null
        if (svc != null) {
            // Direct binder to the UserService process; works even if Shizuku itself is gone.
            io.execute { runCatching { svc.stop() } }
        }
        if (bound) {
            bound = false
            try {
                Shizuku.unbindUserService(userServiceArgs, connection, true)
            } catch (t: Throwable) {
                // Shizuku is dead: the call cannot reach it. The UserService exits with its server
                // or when we call destroy() below.
                svc?.let { s -> io.execute { runCatching { s.destroy() } } }
            }
        }
    }

    private fun onShizukuDead() {
        // Fall back silently to tile/share. A surviving UserService would duplicate the listener
        // once we re-attach, so stop it directly.
        Log.i(TAG, "Shizuku binder died")
        val svc = service
        service = null
        bound = false
        svc?.let { s -> io.execute { runCatching { s.stop() }; runCatching { s.destroy() } } }
        if (started) publish(Status.NOT_RUNNING, null)
    }

    private fun publishAvailability() {
        val status = when (availability(app)) {
            Availability.NOT_INSTALLED -> Status.NOT_INSTALLED
            Availability.NOT_RUNNING -> Status.NOT_RUNNING
            Availability.UNSUPPORTED -> Status.UNSUPPORTED
            Availability.NEEDS_PERMISSION -> Status.NEEDS_PERMISSION
            Availability.OFF -> Status.OFF
            Availability.READY -> Status.STARTING
        }
        publish(status, null)
    }

    private fun publish(status: Status, detail: String?) {
        SyncState.update { it.copy(shizuku = status, shizukuDetail = detail) }
    }
}
