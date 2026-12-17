package io.github.andrewhnn.foldsync.screen

import android.util.Log
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * While the Mac's pointer is on the Fold, Android's mouse acceleration is off and its pointer speed is the
 * default, so the Mac's moves (already accelerated by macOS, mouse or trackpad) carry over as they are:
 * Android then moves its arrow dpi/160 pixels per count, as ControlServer expects. The user's values come
 * back when the pointer leaves.
 *
 * Runs in the Shizuku UserService (shell, which may write system settings). A marker file keeps the values to
 * put back, so a session killed before it could restore them is fixed on the next start.
 */
object FlatMouse {
    private const val TAG = "FoldSyncControl"
    private const val ACCEL = "mouse_pointer_acceleration_enabled"
    private const val SPEED = "pointer_speed"
    private val marker = File("/data/local/tmp/foldsync-mouse-restore")

    /** Turns acceleration off and the speed to default, remembering the user's values. */
    @Synchronized
    fun acquire() {
        if (!marker.exists()) {
            val accel = get(ACCEL) ?: return
            val speed = get(SPEED) ?: return
            if (accel == "0" && speed == "0") return
            runCatching { marker.writeText("$accel\n$speed\n") }.onFailure { return }
        }
        put(ACCEL, "0")
        put(SPEED, "0")
    }

    /** Puts the user's values back (also after a session that didn't end cleanly). */
    @Synchronized
    fun release() {
        val saved = runCatching { marker.readLines() }.getOrNull() ?: return
        if (saved.size < 2) { runCatching { marker.delete() }; return }
        if (put(ACCEL, saved[0]) && put(SPEED, saved[1])) runCatching { marker.delete() }
    }

    /** Settings' "null" (never set) is put back by deleting the value. */
    private fun get(key: String): String? = run("settings", "get", "system", key)?.trim()

    private fun put(key: String, v: String): Boolean =
        if (v == "null") run("settings", "delete", "system", key) != null
        else run("settings", "put", "system", key, v) != null

    private fun run(vararg cmd: String): String? = try {
        val p = ProcessBuilder(*cmd).redirectErrorStream(true).start()
        val out = p.inputStream.bufferedReader().readText()
        if (p.waitFor(5, TimeUnit.SECONDS) && p.exitValue() == 0) out
        else null.also { Log.w(TAG, "${cmd.joinToString(" ")} failed: $out") }
    } catch (e: Exception) {
        Log.w(TAG, "${cmd.joinToString(" ")}: ${e.message}")
        null
    }
}
