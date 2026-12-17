package io.github.andrewhnn.foldsync.wear

import android.app.NotificationManager
import android.content.Context
import android.provider.Settings

/**
 * "Don't listen right now" signals the watch exposes without any special permission: Samsung Modes by name, Samsung's Sleep mode,
 * Wear OS Theater and Bedtime modes, and Do Not Disturb (which Samsung Modes switch on when they are active).
 * Only scheduled recording checks this; a recap you start by hand always records.
 */
object QuietModes {
    private fun global(ctx: Context, key: String) = Settings.Global.getInt(ctx.contentResolver, key, 0) == 1
    private fun globalString(ctx: Context, key: String) = Settings.Global.getString(ctx.contentResolver, key).orEmpty()

    /** Which quiet mode is on, for the log and notification, or null when recording is fine. */
    fun active(ctx: Context): String? {
        if (!Scheduler.prefs(ctx).getBoolean(PREF_PAUSE, true)) return null
        val filter = ctx.getSystemService(NotificationManager::class.java).currentInterruptionFilter
        return when {
            // Samsung Modes (Sleep, Work, Personal, Custom...): the active mode's name, also for custom modes with no DND.
            // Seen on the Fold (not public API); the watch may or may not have the same keys, so the rest still apply.
            global(ctx, "mode_enabled") -> globalString(ctx, "mode_display_name").ifBlank { "a mode" }.let { "$it mode" }
            global(ctx, "setting_bedtime_mode_running_state") || global(ctx, "bedtime_mode") -> "Sleep mode"
            global(ctx, "theater_mode_on") -> "Theater mode"
            filter != NotificationManager.INTERRUPTION_FILTER_ALL && filter != NotificationManager.INTERRUPTION_FILTER_UNKNOWN -> "Do Not Disturb"
            else -> null
        }
    }

    const val PREF_PAUSE = "pauseInModes"
}
