package io.github.andrewhnn.agent.suggest

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.provider.Settings
import io.github.andrewhnn.agent.recall.plain

/** What the user has chosen for suggestions in other apps. */
object Suggest {
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("suggest", Context.MODE_PRIVATE)

    /** Whether the user wants suggestions in text fields. Off until they turn it on. */
    fun wanted(ctx: Context) = prefs(ctx).getBoolean("on", false)
    fun want(ctx: Context, on: Boolean) = prefs(ctx).edit().putBoolean("on", on).apply()
    fun allowed(ctx: Context) = Settings.canDrawOverlays(ctx)

    /** Apps where nothing is suggested, by package. What was read in them stays in the memory. */
    fun quiet(ctx: Context): Set<String> = prefs(ctx).getStringSet("quiet", emptySet()).orEmpty().toSet()
    fun quiet(ctx: Context, app: String, on: Boolean) = prefs(ctx).edit().putStringSet("quiet", if (on) quiet(ctx) + app else quiet(ctx) - app).apply()

    /** What the user took or refused isn't suggested again for a day. Only a number that stands for the words is kept. */
    fun done(ctx: Context, text: String, now: Long) = now - told(ctx).getLong(key(text), 0) in 0 until AGAIN_MS
    fun done(ctx: Context, text: String, on: Boolean) {
        val now = System.currentTimeMillis()
        told(ctx).edit().apply {
            for ((k, at) in told(ctx).all) if (at !is Long || now - at >= AGAIN_MS) remove(k)
            if (on) putLong(key(text), now) else remove(key(text))
        }.apply()
    }
    private fun told(ctx: Context) = ctx.getSharedPreferences("suggest_done", Context.MODE_PRIVATE)
    private fun key(text: String) = plain(text).hashCode().toString()
    private const val AGAIN_MS = 24 * 3_600_000L

    /** Whether "Ask Agent" stands in the menu on selected text. */
    fun menu(ctx: Context) = ctx.packageManager.getComponentEnabledSetting(ask(ctx)) != PackageManager.COMPONENT_ENABLED_STATE_DISABLED
    fun menu(ctx: Context, on: Boolean) = ctx.packageManager.setComponentEnabledSetting(
        ask(ctx), if (on) PackageManager.COMPONENT_ENABLED_STATE_DEFAULT else PackageManager.COMPONENT_ENABLED_STATE_DISABLED, PackageManager.DONT_KILL_APP)
    private fun ask(ctx: Context) = ComponentName(ctx, AskTextActivity::class.java)
}
