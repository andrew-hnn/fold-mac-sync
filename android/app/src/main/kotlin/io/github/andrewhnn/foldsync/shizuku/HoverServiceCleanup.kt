package io.github.andrewhnn.foldsync.shizuku

import android.util.Log
import java.util.concurrent.TimeUnit

/**
 * Removes the accessibility service that older builds (the hover highlight) added to secure settings. The
 * service is gone from the app, and Android keeps a removed component listed after an update, so without
 * this `accessibility_enabled` would stay on for nothing. Runs as shell ([ClipUserService]); other apps'
 * services are left as they are.
 */
object HoverServiceCleanup {
    private const val TAG = "FoldSyncA11yCleanup"
    private const val KEY = "enabled_accessibility_services"
    private const val PREFIX = "io.github.andrewhnn.foldsync/"

    /** [current] without FoldSync's entries, or null if it has none. */
    fun without(current: String?): String? {
        val entries = current?.takeUnless { it == "null" }?.split(':')?.filter { it.isNotBlank() } ?: return null
        val kept = entries.filterNot { it.trim().startsWith(PREFIX) }
        return if (kept.size == entries.size) null else kept.joinToString(":")
    }

    /** Shell side: "removed", "absent" or "error <reason>". */
    fun run(): String = try {
        val updated = without(sh("settings", "get", "secure", KEY).trim())
        when {
            updated == null -> "absent"
            updated.isEmpty() -> {
                sh("settings", "delete", "secure", KEY)
                sh("settings", "put", "secure", "accessibility_enabled", "0")
                "removed"
            }
            else -> {
                sh("settings", "put", "secure", KEY, updated)
                "removed"
            }
        }
    } catch (t: Throwable) {
        "error ${t.javaClass.simpleName}"
    }.also { Log.i(TAG, "hover accessibility service: $it") }

    private fun sh(vararg cmd: String): String {
        val p = ProcessBuilder(*cmd).redirectErrorStream(true).start()
        val out = p.inputStream.bufferedReader().readText()
        if (!p.waitFor(5, TimeUnit.SECONDS)) p.destroyForcibly()
        if (p.exitValue() != 0) throw IllegalStateException("${cmd.joinToString(" ")} exited ${p.exitValue()}")
        return out
    }
}
