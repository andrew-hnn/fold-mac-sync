package io.github.andrewhnn.foldsync.screen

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
    private var mirror: MirrorServer? = null
    private var callback: IScreenCallback? = null

    private val callbackDeath = IBinder.DeathRecipient {
        Log.i(TAG, "app died, exiting")
        synchronized(lock) { mirror?.stop("app process died") }
        exitProcess(0)
    }

    override fun destroy() {
        synchronized(lock) { mirror?.stop("service destroyed") }
        exitProcess(0)
    }

    override fun startMirror(
        sid: String, addrs: Array<String>, port: Int, sendKey: ByteArray, recvKey: ByteArray, cb: IScreenCallback,
    ): String? {
        val server: MirrorServer
        synchronized(lock) {
            mirror?.stop("replaced by a new session")
            if (callback == null) {
                runCatching { cb.asBinder().linkToDeath(callbackDeath, 0) }
            }
            callback = cb
            lateinit var srv: MirrorServer
            srv = MirrorServer(sid, sendKey, recvKey) { reason ->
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
