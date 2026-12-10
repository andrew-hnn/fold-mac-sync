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
        private val ROOT = Regex("^RootTask id=(\\d+) .*displayId=(\\d+)")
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
        val pulled = PulledTasks(pkg)
        val target = MirrorServer.AppTarget(w, h, dpi,
            launch = { displayId -> openOn(displayId, token, pkg).also { if (it == null) pulled.watch(displayId) } },
            beforeRelease = { pulled.giveBack() },
        )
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

    /**
     * Some apps open a notification through a trampoline that then brings the app's existing task to the
     * front where it already is, on the phone's screen, leaving the session's display black (measured with
     * Zalo: its task stayed on display 0). For a few seconds after the launch this moves any task of [pkg]
     * that comes up visible on another display onto the session's display, and moves those tasks back to
     * the phone's screen when the session ends (the session's display destroys what it still holds).
     */
    private inner class PulledTasks(private val pkg: String?) {
        private val moved = mutableListOf<Int>()
        @Volatile private var displayId = -1
        @Volatile private var done = false

        fun watch(display: Int) {
            if (pkg.isNullOrEmpty()) return
            displayId = display
            Thread({
                val end = System.currentTimeMillis() + 5_000
                while (!done && System.currentTimeMillis() < end) {
                    for (id in visibleRootTasksElsewhere()) {
                        val (code, out) = run("am", "display", "move-stack", id.toString(), display.toString())
                        Log.i(TAG, "moved task $id of $pkg to display $display: exit $code")
                        if (code == 0 && !out.contains("Exception")) synchronized(moved) { moved += id }
                    }
                    Thread.sleep(250)
                }
            }, "app-pull").apply { isDaemon = true }.start()
        }

        /** Root task ids whose task runs [pkg], visible, on a display other than ours. */
        private fun visibleRootTasksElsewhere(): List<Int> {
            val out = run("am", "stack", "list").second
            val ids = mutableListOf<Int>()
            var root = -1
            var rootDisplay = -1
            for (line in out.lines()) {
                val r = ROOT.find(line)
                if (r != null) {
                    root = r.groupValues[1].toInt(); rootDisplay = r.groupValues[2].toInt(); continue
                }
                val t = line.trim()
                if (root >= 0 && rootDisplay != displayId && t.startsWith("taskId=") &&
                    t.contains(": $pkg/") && t.contains("visible=true") && root !in ids
                ) ids += root
            }
            return ids
        }

        fun giveBack() {
            done = true
            val ids = synchronized(moved) { moved.toList().also { moved.clear() } }
            for (id in ids) {
                val (code, _) = run("am", "display", "move-stack", id.toString(), "0")
                Log.i(TAG, "moved task $id back to the phone's screen: exit $code")
            }
        }
    }

    private fun run(vararg cmd: String): Pair<Int, String> = try {
        val p = ProcessBuilder(*cmd).redirectErrorStream(true).start()
        val out = p.inputStream.bufferedReader().readText()
        p.waitFor() to out
    } catch (t: Throwable) {
        -1 to "${t.javaClass.simpleName}: ${t.message}"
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
