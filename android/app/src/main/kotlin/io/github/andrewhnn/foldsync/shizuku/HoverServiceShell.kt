package io.github.andrewhnn.foldsync.shizuku

import android.util.Log
import io.github.andrewhnn.foldsync.BuildConfig
import io.github.andrewhnn.foldsync.screen.HoverLogic

/**
 * Turns the app's hover highlight accessibility service on or off in secure settings, as shell (both
 * UserServices call it). Android 13+ blocks the Settings toggle for sideloaded apps; shell may write the
 * setting directly. Other enabled services are kept as they are.
 */
object HoverServiceShell {
    private const val TAG = "FoldSyncHover"
    private const val KEY = "enabled_accessibility_services"
    private const val SERVICE = "io.github.andrewhnn.foldsync.screen.HoverHighlightService"

    /** "on", "off", "unchanged" or "error <reason>". */
    @Synchronized
    fun set(on: Boolean): String {
        val component = "${BuildConfig.APPLICATION_ID}/$SERVICE"
        val (getCode, current) = run("settings", "get", "secure", KEY)
        if (getCode != 0) return "error settings get exit $getCode"
        val next = HoverLogic.withComponent(current.trim(), component, on)
        val result = when {
            next == null -> "unchanged"
            next.isEmpty() -> run("settings", "delete", "secure", KEY).outcome("off")
            else -> run("settings", "put", "secure", KEY, next).outcome(if (on) "on" else "off")
        }
        if (on && result == "on") run("settings", "put", "secure", "accessibility_enabled", "1")
        Log.i(TAG, "hover service $on: $result")
        return result
    }

    private fun Pair<Int, String>.outcome(ok: String) =
        if (first == 0) ok else "error ${second.trim().ifEmpty { "exit $first" }}"

    private fun run(vararg cmd: String): Pair<Int, String> = try {
        val p = ProcessBuilder(*cmd).redirectErrorStream(true).start()
        val out = p.inputStream.bufferedReader().readText()
        p.waitFor() to out
    } catch (t: Throwable) {
        -1 to "${t.javaClass.simpleName}: ${t.message}"
    }
}
