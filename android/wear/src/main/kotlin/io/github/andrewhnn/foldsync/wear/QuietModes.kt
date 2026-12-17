package io.github.andrewhnn.foldsync.wear

import android.app.NotificationManager
import android.content.Context
import android.provider.Settings

/**
 * "Don't listen right now" signals the watch exposes without any special permission: the active Samsung Mode by
 * name, Samsung's Sleep mode, Wear OS Theater and Bedtime modes, and Do Not Disturb. Which of them count is the
 * user's choice (Recaps settings on the Fold, synced as /recap/quiet). Only scheduled recording checks this; a
 * recap you start by hand always records.
 */
object QuietModes {
    const val PREF_PAUSE = "pauseInModes"
    const val PREF_DND = "pauseInDnd"
    const val PREF_IGNORE = "ignoredModes"

    private fun global(ctx: Context, key: String) = Settings.Global.getInt(ctx.contentResolver, key, 0) == 1
    private fun globalString(ctx: Context, key: String) = Settings.Global.getString(ctx.contentResolver, key).orEmpty()

    /** Which quiet mode is on and should pause recording, for the log, or null when recording is fine. */
    fun active(ctx: Context): String? {
        val prefs = Scheduler.prefs(ctx)
        if (!prefs.getBoolean(PREF_PAUSE, true)) return null
        // A named Samsung Mode (Sleep, Work, a custom one...): the name decides, even if the mode also turns on Do Not Disturb.
        // These are Samsung's own settings, not public API; if the watch lacks them the generic checks below still apply.
        if (global(ctx, "mode_enabled")) {
            val name = globalString(ctx, "mode_display_name")
            return if (name.isNotBlank() && name in prefs.getStringSet(PREF_IGNORE, emptySet()).orEmpty()) null else "${name.ifBlank { "a" }} mode"
        }
        if (!prefs.getBoolean(PREF_DND, true)) return null
        val filter = ctx.getSystemService(NotificationManager::class.java).currentInterruptionFilter
        return when {
            global(ctx, "setting_bedtime_mode_running_state") || global(ctx, "bedtime_mode") -> "Sleep mode"
            global(ctx, "theater_mode_on") -> "Theater mode"
            filter != NotificationManager.INTERRUPTION_FILTER_ALL && filter != NotificationManager.INTERRUPTION_FILTER_UNKNOWN -> "Do Not Disturb"
            else -> null
        }
    }
}
