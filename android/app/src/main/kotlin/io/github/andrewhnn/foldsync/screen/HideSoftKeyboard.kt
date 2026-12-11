package io.github.andrewhnn.foldsync.screen

import android.util.Log
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * While screen sharing holds the Mac's keyboard on the Fold, the on-screen keyboard stays hidden from
 * the start, as with any hardware keyboard. Android shows it anyway when the secure setting
 * show_ime_with_hard_keyboard ("Show on-screen keyboard" under Physical keyboard) is 1, until a key is
 * typed. So the first session turns it off and the last one puts it back.
 *
 * Runs in the Shizuku UserService (shell, which may write secure settings). A marker file remembers
 * that it must be put back, so a session killed before it could restore it is fixed on the next one.
 */
object HideSoftKeyboard {
    private const val TAG = "FoldSyncMirror"
    private const val KEY = "show_ime_with_hard_keyboard"
    private val marker = File("/data/local/tmp/foldsync-show-ime-restore")
    private var holders = 0

    @Synchronized
    fun acquire() {
        if (holders++ > 0) return
        if (marker.exists()) return // already off from a session that did not end cleanly
        if (get() != "1") return
        runCatching { marker.writeText("1") }
        if (!put("0")) runCatching { marker.delete() }
    }

    @Synchronized
    fun release() {
        if (holders == 0 || --holders > 0) return
        restore()
    }

    /** Puts the setting back if a session left it off (call when no session holds it). */
    @Synchronized
    fun restoreIfStale() {
        if (holders == 0) restore()
    }

    private fun restore() {
        if (!marker.exists()) return
        if (put("1")) runCatching { marker.delete() }
    }

    private fun get(): String? = run("settings", "get", "secure", KEY)?.trim()

    private fun put(v: String): Boolean = run("settings", "put", "secure", KEY, v) != null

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
