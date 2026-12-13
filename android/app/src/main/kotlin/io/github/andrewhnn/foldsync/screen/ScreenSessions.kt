package io.github.andrewhnn.foldsync.screen

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Process
import android.util.Log
import io.github.andrewhnn.foldsync.BuildConfig
import io.github.andrewhnn.foldsync.notif.NotifListener
import io.github.andrewhnn.foldsync.protocol.Crypto
import io.github.andrewhnn.foldsync.protocol.Message
import io.github.andrewhnn.foldsync.protocol.ScreenProto
import io.github.andrewhnn.foldsync.service.SyncState
import io.github.andrewhnn.foldsync.shizuku.ShizukuClipboard
import org.json.JSONObject
import rikka.shizuku.Shizuku
import java.util.concurrent.Executors

/**
 * App-side coordinator for screen sharing (docs/protocol.md "Screen sharing"). SyncService hands it
 * `screen_start` / `screen_stop` from the Mac. One session at a time.
 *
 * - mirror: binds [ScreenUserService] through Shizuku and asks it to stream display 0.
 * - extend: keeps the session parameters here and starts [ExtendActivity] (as shell, since the app
 *   is in the background), which connects and shows the Mac's virtual display.
 * - control (Universal Control): binds [ScreenUserService] and asks it to inject the Mac's mouse and
 *   keyboard into display 0; [ControlCursor] draws the pointer. A slot of its own ([control]), so it
 *   runs alongside the other modes and neither replaces the other.
 *
 * The shell UserService process lives only while a session needs it; it is unbound afterwards.
 */
object ScreenSessions {
    private const val TAG = "FoldSyncScreen"
    private const val UNBIND_DELAY_MS = 5_000L
    /** App mode's display: phone-shaped (multiples of 8 for the encoder), like the Fold's cover screen in width. */
    private const val APP_W = 1080
    private const val APP_H = 2336
    private const val APP_DPI = 420

    /** Parameters of a session, as the Fold needs them to connect. */
    class Params(
        val sid: String,
        val mode: String,
        val addrs: List<String>,
        val port: Int,
        val sendKey: ByteArray,
        val recvKey: ByteArray,
        /** Extend: > 0 = smooth playback, frames shown this many ms behind arrival (FramePacer). */
        val bufferMs: Int = 0,
        /** App mode: the Mac-side notification key and package of the app to open. */
        val notifKey: String? = null,
        val pkg: String? = null,
    ) {
        /** Modes that run in the shell UserService (stream a display of the Fold to the Mac). */
        val usesShell get() = mode == ScreenProto.MODE_MIRROR || mode == ScreenProto.MODE_APP || mode == ScreenProto.MODE_CONTROL
    }

    /** Sends a message to the Mac over BLE (set by SyncService while it runs). */
    interface Sink {
        val deviceId: String
        fun sendToMac(msg: Message): Boolean
    }

    @Volatile var sink: Sink? = null

    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor { r -> Thread(r, "screen-session") }

    /** The current session, if any (main thread). */
    @Volatile var current: Params? = null
        private set

    /** The Universal Control session, if any (main thread). */
    @Volatile var control: Params? = null
        private set

    /** What app mode opens on its display: the notification's intent, else the package's launcher activity. */
    class LaunchTarget(val intent: android.app.PendingIntent?, val pkg: String?)

    @Volatile private var pendingLaunch: Pair<String, LaunchTarget>? = null

    /** For LaunchOnDisplayActivity: the pending launch if [token] matches (once). */
    @Synchronized fun takeLaunch(token: String?): LaunchTarget? {
        val p = pendingLaunch ?: return null
        if (token == null || token != p.first) return null
        pendingLaunch = null
        return p.second
    }

    /** The running ExtendActivity registers here so a stop from the Mac can close it. */
    @Volatile var extendCloser: ((String) -> Unit)? = null

    private var app: Context? = null
    private var bound = false
    @Volatile private var service: IScreenService? = null
    private val waiting = ArrayList<(IScreenService?, String?) -> Unit>()

    private val userServiceArgs by lazy {
        Shizuku.UserServiceArgs(ComponentName(BuildConfig.APPLICATION_ID, ScreenUserService::class.java.name))
            .daemon(false)
            .processNameSuffix("screen")
            .debuggable(BuildConfig.DEBUG)
            .version(BuildConfig.VERSION_CODE)
    }

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            val svc = binder?.takeIf { it.pingBinder() }?.let { IScreenService.Stub.asInterface(it) }
            service = svc
            flushWaiting(svc, if (svc == null) "screen service did not start" else null)
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            service = null
            bound = false
            current?.takeIf { it.usesShell }?.let { ended(it.sid, "screen service died", notifyMac = true) }
            control?.let { ended(it.sid, "screen service died", notifyMac = true) }
        }
    }

    private val callback = object : IScreenCallback.Stub() {
        override fun onEnded(sid: String?, reason: String?) {
            main.post { if (sid != null) ended(sid, reason ?: "ended", notifyMac = true) }
        }

        override fun onPointer(sid: String?, x: Float, y: Float, visible: Boolean) {
            val ctx = app ?: return
            if (sid == null || sid != control?.sid) return
            ControlCursor.update(ctx, x, y, visible)
        }
    }

    // ---- from SyncService (BLE thread) ----

    fun onStartFromMac(context: Context, body: JSONObject, keys: Crypto.Keys) {
        val sid = body.optString("sid")
        val mode = body.optString("mode")
        val salt = ScreenProto.decodeSalt(body.optString("salt"))
        val port = body.optInt("port", 0)
        val arr = body.optJSONArray("addrs")
        val addrs = (0 until (arr?.length() ?: 0)).mapNotNull { arr?.optString(it)?.takeIf { s -> s.isNotBlank() } }
        if (sid.isEmpty() || salt == null || port !in 1..65535 || addrs.isEmpty() ||
            (mode != ScreenProto.MODE_EXTEND && mode != ScreenProto.MODE_MIRROR && mode != ScreenProto.MODE_APP &&
                mode != ScreenProto.MODE_CONTROL)
        ) {
            Log.w(TAG, "screen_start: bad body")
            if (sid.isNotEmpty()) sendStop(sid, "bad screen_start")
            return
        }
        val p = Params(
            sid, mode, addrs, port,
            sendKey = ScreenProto.sessionKey(keys.foldToMac, salt),
            recvKey = ScreenProto.sessionKey(keys.macToFold, salt),
            bufferMs = body.optInt("buffer_ms", 0).coerceIn(0, 1000),
            notifKey = body.optString("notif_key").takeIf { it.isNotEmpty() },
            // Package: given, else from the notification key ("<user>|<pkg>|<id>|<tag>|<uid>").
            pkg = body.optString("pkg").takeIf { it.isNotEmpty() }
                ?: body.optString("notif_key").split('|').getOrNull(1)?.takeIf { it.isNotEmpty() },
        )
        main.post { start(context.applicationContext, p) }
    }

    fun onStopFromMac(body: JSONObject) {
        val sid = body.optString("sid")
        main.post {
            control?.let { c ->
                if (sid == c.sid) { stopLocal(c, "Mac ended the session", notifyMac = false); return@post }
            }
            val cur = current ?: return@post
            if (sid.isNotEmpty() && sid != cur.sid) return@post
            stopLocal(cur, "Mac ended the session", notifyMac = false)
        }
    }

    // ---- main thread ----

    fun onScreenOff() {
        control?.let { stopLocal(it, "Fold screen turned off", notifyMac = true) }
    }

    private fun start(context: Context, p: Params) {
        app = context
        if (p.mode == ScreenProto.MODE_CONTROL) { startControl(context, p); return }
        current?.let { stopLocal(it, "replaced by a new session", notifyMac = true) }
        current = p
        SyncState.update { it.copy(lastEvent = "Screen: ${p.mode} starting") }
        Log.i(TAG, "start ${p.mode} sid=${p.sid} addrs=${p.addrs} port=${p.port}")
        when (p.mode) {
            ScreenProto.MODE_MIRROR -> withService(context) { svc, err ->
                if (current !== p) return@withService
                if (svc == null) { ended(p.sid, err ?: "Shizuku unavailable", notifyMac = true); return@withService }
                io.execute {
                    val result = try {
                        svc.startMirror(p.sid, p.addrs.toTypedArray(), p.port, p.sendKey, p.recvKey, callback)
                    } catch (t: Throwable) {
                        "${t.javaClass.simpleName}: ${t.message}"
                    }
                    main.post {
                        if (result != null) ended(p.sid, result, notifyMac = true)
                        else if (current === p) SyncState.update { it.copy(lastEvent = "Screen: mirroring to Mac") }
                    }
                }
            }
            ScreenProto.MODE_EXTEND -> launchExtend(context, p)
            ScreenProto.MODE_APP -> withService(context) { svc, err ->
                if (current !== p) return@withService
                if (svc == null) { ended(p.sid, err ?: "Shizuku unavailable", notifyMac = true); return@withService }
                // The shell service opens LaunchOnDisplayActivity on the new display with this token; that
                // activity (visible, ours) sends the notification's intent, which shell itself may not.
                val token = java.util.UUID.randomUUID().toString()
                pendingLaunch = token to LaunchTarget(p.notifKey?.let { NotifListener.contentIntent(it) }, p.pkg)
                val launch = android.os.Bundle().apply {
                    putString("token", token)
                    p.pkg?.let { putString("pkg", it) }
                }
                io.execute {
                    val result = try {
                        svc.startApp(p.sid, p.addrs.toTypedArray(), p.port, p.sendKey, p.recvKey, callback,
                            APP_W, APP_H, APP_DPI, launch)
                    } catch (t: Throwable) {
                        "${t.javaClass.simpleName}: ${t.message}"
                    }
                    main.post {
                        if (result != null) ended(p.sid, result, notifyMac = true)
                        else if (current === p) SyncState.update { it.copy(lastEvent = "Screen: app on the Mac") }
                    }
                }
            }
        }
    }

    private fun startControl(context: Context, p: Params) {
        control?.let { stopLocal(it, "replaced by a new session", notifyMac = true) }
        control = p
        Log.i(TAG, "start control sid=${p.sid} addrs=${p.addrs} port=${p.port}")
        withService(context) { svc, err ->
            if (control !== p) return@withService
            if (svc == null) { ended(p.sid, err ?: "Shizuku unavailable", notifyMac = true); return@withService }
            val hover = ControlCursor.hoverHighlight(context)
            io.execute {
                setHoverHighlight(svc, hover)
                val result = try {
                    svc.startControl(p.sid, p.addrs.toTypedArray(), p.port, p.sendKey, p.recvKey, callback)
                } catch (t: Throwable) {
                    "${t.javaClass.simpleName}: ${t.message}"
                }
                main.post {
                    if (result != null) ended(p.sid, result, notifyMac = true)
                    else if (control === p) SyncState.update { it.copy(lastEvent = "Universal Control: ready") }
                }
            }
        }
    }

    /**
     * Main thread: applies the hover highlight switch now when a Universal Control session already holds the
     * shell service; otherwise the next session applies it.
     */
    fun applyHoverHighlight(context: Context) {
        val svc = service ?: return
        if (control == null) return
        val on = ControlCursor.hoverHighlight(context)
        io.execute { setHoverHighlight(svc, on) }
    }

    /** [io] thread. Older shell services lack the call; the highlight is then just not turned on. */
    private fun setHoverHighlight(svc: IScreenService, on: Boolean) {
        val result = try { svc.setHoverHighlight(on) } catch (t: Throwable) { "error ${t.javaClass.simpleName}" }
        Log.i(TAG, "hover highlight $on: $result")
    }

    private fun launchExtend(context: Context, p: Params) {
        val component = "${BuildConfig.APPLICATION_ID}/${ExtendActivity::class.java.name}"
        if (ShizukuClipboard.hasPermission()) {
            withService(context) { svc, err ->
                if (current !== p) return@withService
                if (svc == null) { directLaunch(context, p, err); return@withService }
                io.execute {
                    val userId = Process.myUid() / 100_000
                    val result = try { svc.startActivity(component, p.sid, userId) } catch (t: Throwable) { t.message ?: "error" }
                    main.post {
                        if (result != null) directLaunch(context, p, result)
                        else maybeUnbind() // the activity does the rest; no shell process needed
                    }
                }
            }
        } else {
            directLaunch(context, p, "Shizuku unavailable")
        }
    }

    /** Fallback when shell can't start it: works only while the app may start activities. */
    private fun directLaunch(context: Context, p: Params, why: String?) {
        Log.i(TAG, "extend: launching directly ($why)")
        try {
            context.startActivity(
                Intent(context, ExtendActivity::class.java)
                    .putExtra(ExtendActivity.EXTRA_SID, p.sid)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            )
        } catch (t: Throwable) {
            ended(p.sid, "cannot open the display screen: ${why ?: t.message}", notifyMac = true)
        }
    }

    /** The activity or mirror service reports the end of a session. */
    fun ended(sid: String, reason: String, notifyMac: Boolean) {
        main.post {
            control?.takeIf { it.sid == sid }?.let {
                control = null
                ControlCursor.hide()
                Log.i(TAG, "control session $sid ended: $reason")
                if (notifyMac) sendStop(sid, reason)
                maybeUnbind()
                return@post
            }
            val cur = current
            if (cur == null || cur.sid != sid) return@post
            current = null
            pendingLaunch = null
            Log.i(TAG, "session $sid ended: $reason")
            SyncState.update { it.copy(lastEvent = "Screen: ended ($reason)") }
            if (notifyMac) sendStop(sid, reason)
            maybeUnbind()
        }
    }

    private fun stopLocal(p: Params, reason: String, notifyMac: Boolean) {
        if (p.mode == ScreenProto.MODE_CONTROL) {
            Log.i(TAG, "stopping control session ${p.sid}: $reason")
            service?.let { s -> io.execute { runCatching { s.stopControl() } } }
            control = null
            ControlCursor.hide()
            if (notifyMac) sendStop(p.sid, reason)
            maybeUnbind()
            return
        }
        when (p.mode) {
            ScreenProto.MODE_MIRROR, ScreenProto.MODE_APP -> service?.let { s -> io.execute { runCatching { s.stopMirror() } } }
            ScreenProto.MODE_EXTEND -> extendCloser?.invoke(reason)
        }
        current = null
        pendingLaunch = null
        SyncState.update { it.copy(lastEvent = "Screen: ended ($reason)") }
        if (notifyMac) sendStop(p.sid, reason)
        maybeUnbind()
    }

    private fun sendStop(sid: String, reason: String) {
        val s = sink ?: return
        val body = JSONObject().put("sid", sid).put("reason", reason.take(200))
        io.execute { s.sendToMac(Message.new(ScreenProto.T_SCREEN_STOP, s.deviceId, body)) }
    }

    // ---- Shizuku UserService ----

    private fun withService(context: Context, action: (IScreenService?, String?) -> Unit) {
        main.removeCallbacks(unbindRunnable)
        service?.let { action(it, null); return }
        if (!ShizukuClipboard.hasPermission()) {
            action(null, "Shizuku is not running or not allowed")
            return
        }
        waiting.add(action)
        if (!bound) {
            try {
                Shizuku.bindUserService(userServiceArgs, connection)
                bound = true
            } catch (t: Throwable) {
                Log.w(TAG, "bindUserService failed", t)
                flushWaiting(null, "Shizuku bind failed: ${t.message}")
            }
        }
    }

    private fun flushWaiting(svc: IScreenService?, err: String?) {
        main.post {
            val list = ArrayList(waiting)
            waiting.clear()
            list.forEach { it(svc, err) }
        }
    }

    private val unbindRunnable = Runnable {
        if (current?.usesShell == true || control != null || !bound) return@Runnable
        bound = false
        service = null
        runCatching { Shizuku.unbindUserService(userServiceArgs, connection, true) }
    }

    private fun maybeUnbind() {
        main.removeCallbacks(unbindRunnable)
        main.postDelayed(unbindRunnable, UNBIND_DELAY_MS)
    }
}
