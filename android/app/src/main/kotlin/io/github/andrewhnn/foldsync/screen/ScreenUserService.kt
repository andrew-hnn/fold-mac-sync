package io.github.andrewhnn.foldsync.screen

import android.content.Intent
import io.github.andrewhnn.foldsync.BuildConfig
import android.os.Bundle
import android.os.IBinder
import android.util.Log
import kotlin.system.exitProcess

/**
 * Shizuku UserService for screen sharing, started only for a session and run as shell (uid 2000)
 * in its own process. Separate from the clipboard UserService so neither restarts the other.
 * Must keep a public no-argument constructor (Shizuku instantiates it reflectively).
 */
class ScreenUserService : IScreenService.Stub() {

    companion object {
        private const val TAG = "FoldSyncScreenSvc"
    }

    private val lock = Any()

    init {
        // A session killed before it could end cleanly may have left the on-screen keyboard setting off.
        HideSoftKeyboard.restoreIfStale()
        FlatMouse.release()
    }
    private var mirror: MirrorServer? = null
    /** Universal Control: its own session, alongside a mirror or app session. */
    private var control: ControlServer? = null
    private var callback: IScreenCallback? = null

    private val callbackDeath = IBinder.DeathRecipient {
        Log.i(TAG, "app died, exiting")
        synchronized(lock) { mirror?.stop("app process died"); control?.stop("app process died") }
        exitProcess(0)
    }

    override fun destroy() {
        synchronized(lock) { mirror?.stop("service destroyed"); control?.stop("service destroyed") }
        exitProcess(0)
    }

    override fun startMirror(
        sid: String, addrs: Array<String>, port: Int, sendKey: ByteArray, recvKey: ByteArray, cb: IScreenCallback,
    ): String? = startServer(sid, addrs, port, sendKey, recvKey, cb, null)

    private fun startServer(
        sid: String, addrs: Array<String>, port: Int, sendKey: ByteArray, recvKey: ByteArray, cb: IScreenCallback,
        app: MirrorServer.AppTarget?,
    ): String? {
        val server: MirrorServer
        synchronized(lock) {
            mirror?.stop("replaced by a new session")
            if (callback == null) {
                runCatching { cb.asBinder().linkToDeath(callbackDeath, 0) }
            }
            callback = cb
            lateinit var srv: MirrorServer
            srv = MirrorServer(sid, sendKey, recvKey, app) { reason ->
                synchronized(lock) { if (mirror === srv) mirror = null }
                runCatching { cb.onEnded(sid, reason) }
            }
            server = srv
            mirror = srv
        }
        val err = try {
            server.start(addrs.toList(), port)
        } catch (t: Throwable) {
            Log.e(TAG, "mirror start failed", t)
            "${t.javaClass.simpleName}: ${t.message}"
        }
        if (err != null) synchronized(lock) { if (mirror === server) mirror = null }
        Log.i(TAG, "startMirror: ${err ?: "ok"}")
        return err
    }

    override fun startApp(
        sid: String, addrs: Array<String>, port: Int, sendKey: ByteArray, recvKey: ByteArray, cb: IScreenCallback,
        w: Int, h: Int, dpi: Int, launch: Bundle?,
    ): String? {
        val token = launch?.getString("token")
        val pkg = launch?.getString("pkg")
        val target = MirrorServer.AppTarget(w, h, dpi) { displayId -> openOn(displayId, token, pkg) }
        return startServer(sid, addrs, port, sendKey, recvKey, cb, target)
    }

    /**
     * Opens the notification's target (or the package's launcher activity) on [displayId]: starts our
     * LaunchOnDisplayActivity there, which sends the intent (see that class); without a token, or if that
     * fails, starts the package's launcher activity directly.
     */
    private fun openOn(displayId: Int, token: String?, pkg: String?): String? {
        if (token != null) {
            val comp = "${BuildConfig.APPLICATION_ID}/${LaunchOnDisplayActivity::class.java.name}"
            val (code, out) = run("am", "start", "--display", displayId.toString(), "-f", "0x18000000",
                "-n", comp, "--es", LaunchOnDisplayActivity.EXTRA_TOKEN, token)
            Log.i(TAG, "am start --display $displayId LaunchOnDisplayActivity: exit $code")
            if (code == 0 && !out.contains("Error")) return null
            Log.w(TAG, "LaunchOnDisplayActivity failed: ${out.trim()}")
        }
        if (pkg.isNullOrEmpty()) return "no intent and no package"
        val comp = run("cmd", "package", "resolve-activity", "--brief", "-a", Intent.ACTION_MAIN,
            "-c", Intent.CATEGORY_LAUNCHER, pkg).second.lines().map { it.trim() }.lastOrNull { it.contains('/') }
            ?: return "$pkg has no launcher activity"
        val (code, out) = run("am", "start", "--display", displayId.toString(), "-f", "0x10000000", "-n", comp)
        Log.i(TAG, "am start --display $displayId $comp: exit $code")
        return if (code == 0 && !out.contains("Error")) null else out.trim().ifEmpty { "exit $code" }
    }

    private fun run(vararg cmd: String): Pair<Int, String> = try {
        val p = ProcessBuilder(*cmd).redirectErrorStream(true).start()
        val out = p.inputStream.bufferedReader().readText()
        p.waitFor() to out
    } catch (t: Throwable) {
        -1 to "${t.javaClass.simpleName}: ${t.message}"
    }

    override fun startControl(
        sid: String, addrs: Array<String>, port: Int, sendKey: ByteArray, recvKey: ByteArray, cb: IScreenCallback,
    ): String? {
        val server: ControlServer
        synchronized(lock) {
            control?.stop("replaced by a new session")
            if (callback == null) {
                runCatching { cb.asBinder().linkToDeath(callbackDeath, 0) }
            }
            callback = cb
            lateinit var srv: ControlServer
            srv = ControlServer(sid, sendKey, recvKey, { x, y, visible -> runCatching { cb.onPointer(sid, x, y, visible) } }) { reason ->
                synchronized(lock) { if (control === srv) control = null }
                runCatching { cb.onEnded(sid, reason) }
            }
            server = srv
            control = srv
        }
        val err = try {
            server.start(addrs.toList(), port)
        } catch (t: Throwable) {
            Log.e(TAG, "control start failed", t)
            "${t.javaClass.simpleName}: ${t.message}"
        }
        if (err != null) synchronized(lock) { if (control === server) control = null }
        Log.i(TAG, "startControl: ${err ?: "ok"}")
        return err
    }

    override fun startControlBle(sid: String, cb: IScreenCallback): String? {
        val server: ControlServer
        synchronized(lock) {
            control?.stop("replaced by a new session")
            if (callback == null) {
                runCatching { cb.asBinder().linkToDeath(callbackDeath, 0) }
            }
            callback = cb
            lateinit var srv: ControlServer
            // Keys are unused here: the app encrypts and decrypts the BLE frames.
            srv = ControlServer(sid, ByteArray(32), ByteArray(32), { x, y, visible -> runCatching { cb.onPointer(sid, x, y, visible) } }) { reason ->
                synchronized(lock) { if (control === srv) control = null }
                runCatching { cb.onEnded(sid, reason) }
            }
            server = srv
            control = srv
        }
        val err = try {
            server.startBle { type, payload -> cb.onControlSend(sid, type, payload) }
        } catch (t: Throwable) {
            Log.e(TAG, "control (BLE) start failed", t)
            "${t.javaClass.simpleName}: ${t.message}"
        }
        if (err != null) synchronized(lock) { if (control === server) control = null }
        Log.i(TAG, "startControlBle: ${err ?: "ok"}")
        return err
    }

    override fun controlFrame(sid: String, type: Byte, payload: ByteArray) {
        val srv = synchronized(lock) { control } ?: return
        if (srv.sid == sid) srv.frame(type, payload)
    }

    override fun stopControl() {
        synchronized(lock) { control }?.stop("stopped on the Fold")
    }

    override fun stopMirror() {
        synchronized(lock) { mirror }?.stop("stopped on the Fold")
    }

    override fun startActivity(component: String, sid: String, userId: Int): String? = try {
        val p = ProcessBuilder("am", "start", "--user", userId.toString(), "-n", component, "--es", "sid", sid)
            .redirectErrorStream(true)
            .start()
        val out = p.inputStream.bufferedReader().readText()
        val code = p.waitFor()
        Log.i(TAG, "am start $component: exit $code")
        if (code == 0 && !out.contains("Error")) null else out.trim().ifEmpty { "exit $code" }
    } catch (t: Throwable) {
        "${t.javaClass.simpleName}: ${t.message}"
    }
}
