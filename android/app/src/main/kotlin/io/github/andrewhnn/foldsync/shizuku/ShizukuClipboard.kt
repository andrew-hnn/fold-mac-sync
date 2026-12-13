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
 *
 * The same UserService also runs the instant hotspot: [withService] binds it on demand and
 * [setHold] keeps it bound while the hotspot is in use, whether or not the clipboard toggle is on.
 * The clipboard listener itself only runs while the toggle is on.
 */
class ShizukuClipboard(
    context: Context,
    private val onText: (String) -> Unit,
    private val onChanged: () -> Long,
    private val onImage: (android.os.ParcelFileDescriptor, Long) -> Unit,
    private val onFile: (android.os.ParcelFileDescriptor, String, String, Long) -> Unit,
) {

    enum class Availability { NOT_INSTALLED, NOT_RUNNING, UNSUPPORTED, NEEDS_PERMISSION, OFF, READY }

    enum class Status { NOT_INSTALLED, NOT_RUNNING, UNSUPPORTED, NEEDS_PERMISSION, OFF, STARTING, ACTIVE, ERROR }

    companion object {
        private const val TAG = "FoldSyncShizuku"
        const val SHIZUKU_PACKAGE = "moe.shizuku.privileged.api"
        private const val PREFS = "settings"
        private const val KEY_ENABLED = "shizuku_clipboard"
        private const val RETRY_MS = 3_000L
        private const val BIND_TIMEOUT_MS = 10_000L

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

        /** Shizuku running (v11+) with permission granted; ignores the clipboard toggle. */
        fun usable(): Boolean = hasPermission()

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

    /** Called on a background thread each time the UserService (re)connects. */
    @Volatile var onServiceConnected: ((IClipService) -> Unit)? = null
    /** Binder calls to the UserService stay off the main thread. */
    private val io = Executors.newSingleThreadExecutor { r -> Thread(r, "shizuku-clip") }

    private var started = false
    private var bound = false
    @Volatile private var service: IClipService? = null
    /** The clipboard listener was started on [service]. */
    private var listening = false
    /** Reasons ("hotspot", "callAudio") to keep the UserService bound even with the clipboard toggle off. */
    private val holds = HashSet<String>()
    private val hold: Boolean get() = holds.isNotEmpty()
    /** [withService] calls waiting for the UserService to connect. */
    private val pending = ArrayList<(IClipService?) -> Unit>()
    private val pendingTimeout = Runnable { failPending("bind timeout") }

    private val userServiceArgs = Shizuku.UserServiceArgs(
        ComponentName(BuildConfig.APPLICATION_ID, ClipUserService::class.java.name),
    )
        .daemon(false)
        .processNameSuffix("clip")
        .debuggable(BuildConfig.DEBUG)
        // Changes with every install, so Shizuku never keeps a UserService from an older build running
        // (versionCode stays 1 during development, and an old service lacks newer IClipService methods).
        .version(serviceVersion())

    private fun serviceVersion(): Int = try {
        val updated = app.packageManager.getPackageInfo(app.packageName, 0).lastUpdateTime
        ((updated / 1000L) xor BuildConfig.VERSION_CODE.toLong()).toInt() and Int.MAX_VALUE
    } catch (t: Throwable) {
        BuildConfig.VERSION_CODE
    }

    private val binderReceived = Shizuku.OnBinderReceivedListener { refresh() }
    private val binderDead = Shizuku.OnBinderDeadListener { onShizukuDead() }
    private val permissionResult = Shizuku.OnRequestPermissionResultListener { _, _ -> refresh() }
    private val retry = Runnable { refresh() }

    private val callback = object : IClipCallback.Stub() {
        @Volatile private var revision = 0L

        override fun onClipboardChanged() {
            revision = onChanged()
        }

        override fun onImage(fd: android.os.ParcelFileDescriptor?) {
            if (fd == null) return
            val observed = revision
            main.post {
                if (started && listening) onImage(fd, observed)
                else runCatching { fd.close() }
            }
        }

        override fun onFile(fd: android.os.ParcelFileDescriptor?, name: String?, mime: String?) {
            if (fd == null) return
            val observed = revision
            main.post {
                if (started && listening) onFile(fd, name ?: "Copied file", mime ?: "application/octet-stream", observed)
                else runCatching { fd.close() }
            }
        }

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
            listening = false
            syncListener(svc)
            onServiceConnected?.let { hook -> runIo { hook(svc) } }
            main.removeCallbacks(pendingTimeout)
            val ops = ArrayList(pending)
            pending.clear()
            for (op in ops) runIo { op(svc) }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            // The UserService process died (Shizuku stopped or it crashed). Retry if still wanted.
            service = null
            bound = false
            listening = false
            if (started && (isEnabled(app) || hold)) {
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
        failPending("stopped")
        // Unbind only after already queued calls (e.g. a final hotspot stop) have run.
        runIo { main.post { unbind() } }
        io.shutdown()
        SyncState.update { it.copy(shizuku = null, shizukuDetail = null) }
    }

    /** Re-evaluates state (toggle changed, permission granted, Shizuku (re)started). */
    fun refresh() {
        if (!started) return
        val enabled = isEnabled(app)
        if (usable() && (enabled || hold)) {
            bind()
            service?.let { syncListener(it) }
        } else {
            unbind()
        }
        if (!enabled || !usable()) publishAvailability()
    }

    /** Keeps the UserService bound for [reason] (hotspot, call audio) or lets [refresh] unbind it once nothing holds it and the toggle is off. */
    fun setHold(on: Boolean, reason: String = "hotspot") {
        main.post {
            val changed = if (on) holds.add(reason) else holds.remove(reason)
            if (changed) refresh()
        }
    }

    /**
     * Runs [op] on a background thread with the UserService, binding it if needed. [op] gets null if
     * Shizuku is not usable, the service is stopped or the UserService does not connect in 10 s.
     * Any thread.
     */
    fun withService(op: (IClipService?) -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) withServiceOnMain(op) else main.post { withServiceOnMain(op) }
    }

    private fun withServiceOnMain(op: (IClipService?) -> Unit) {
        run {
            val svc = service
            when {
                !started || !usable() -> runIo { op(null) }
                svc != null -> runIo { op(svc) }
                else -> {
                    pending += op
                    bind()
                    if (!bound) {
                        failPending("bind failed")
                    } else {
                        main.removeCallbacks(pendingTimeout)
                        main.postDelayed(pendingTimeout, BIND_TIMEOUT_MS)
                    }
                }
            }
        }
    }

    private fun failPending(why: String) {
        if (pending.isEmpty()) return
        Log.i(TAG, "UserService not available for queued calls: $why")
        val ops = ArrayList(pending)
        pending.clear()
        for (op in ops) runIo { op(null) }
    }

    /** On the io thread, or a fresh thread once it has been shut down. */
    private fun runIo(block: () -> Unit) {
        try {
            io.execute(block)
        } catch (e: java.util.concurrent.RejectedExecutionException) {
            Thread(block, "shizuku-clip-late").start()
        }
    }

    /** Starts or stops the clipboard listener on [svc] to match the toggle. Main thread. */
    private fun syncListener(svc: IClipService) {
        val enabled = isEnabled(app)
        if (enabled && !listening) {
            listening = true
            publish(Status.STARTING, null)
            val userId = Process.myUid() / 100_000 // UserHandle.PER_USER_RANGE
            runIo {
                val result = try {
                    svc.start(callback, userId) ?: "error null result"
                } catch (t: Throwable) {
                    "error ${t.javaClass.simpleName}: ${t.message}"
                }
                Log.i(TAG, "UserService start: $result")
                main.post {
                    if (service !== svc || !listening) return@post
                    if (result.startsWith("ok")) {
                        publish(Status.ACTIVE, result.removePrefix("ok").trim())
                    } else {
                        publish(Status.ERROR, result.removePrefix("error").trim())
                    }
                }
            }
        } else if (!enabled && listening) {
            listening = false
            runIo { runCatching { svc.stop() } }
        }
    }

    private fun bind() {
        if (bound) return
        try {
            if (isEnabled(app)) publish(Status.STARTING, null)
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
        listening = false
        if (svc != null) {
            // Direct binder to the UserService process; works even if Shizuku itself is gone.
            runIo { runCatching { svc.stop() } }
        }
        if (bound) {
            bound = false
            try {
                Shizuku.unbindUserService(userServiceArgs, connection, true)
            } catch (t: Throwable) {
                // Shizuku is dead: the call cannot reach it. The UserService exits with its server
                // or when we call destroy() below.
                svc?.let { s -> runIo { runCatching { s.destroy() } } }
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
        listening = false
        failPending("Shizuku died")
        svc?.let { s -> runIo { runCatching { s.stop() }; runCatching { s.destroy() } } }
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
