package io.github.andrewhnn.foldsync.wear

import android.content.Context

internal object LoopRestarts {
    private const val KEY = "loopRestarts"
    private const val LIMIT = 5
    private const val HOUR_MS = 3_600_000L
    private const val BACKOFF_MS = 5_000L

    @Synchronized
    fun cooldown(ctx: Context): Long {
        val now = System.currentTimeMillis()
        val recent = recent(ctx, now)
        return if (recent.size >= LIMIT) recent.first() + HOUR_MS - now else 0
    }

    @Synchronized
    fun reserve(ctx: Context): Long? {
        val now = System.currentTimeMillis()
        val recent = recent(ctx, now)
        if (recent.size >= LIMIT) return null
        Scheduler.prefs(ctx).edit().putString(KEY, (recent + now).joinToString(",")).apply()
        return BACKOFF_MS shl recent.size
    }

    @Synchronized
    fun reset(ctx: Context) {
        Scheduler.prefs(ctx).edit().remove(KEY).apply()
    }

    private fun recent(ctx: Context, now: Long) =
        Scheduler.prefs(ctx).getString(KEY, "").orEmpty().split(',')
            .mapNotNull { it.toLongOrNull() }.filter { now - it in 0 until HOUR_MS }
}
