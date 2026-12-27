package io.github.andrewhnn.agent.suggest

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.provider.Settings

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

    /** Whether "Ask Agent" stands in the menu on selected text. */
    fun menu(ctx: Context) = ctx.packageManager.getComponentEnabledSetting(ask(ctx)) != PackageManager.COMPONENT_ENABLED_STATE_DISABLED
    fun menu(ctx: Context, on: Boolean) = ctx.packageManager.setComponentEnabledSetting(
        ask(ctx), if (on) PackageManager.COMPONENT_ENABLED_STATE_DEFAULT else PackageManager.COMPONENT_ENABLED_STATE_DISABLED, PackageManager.DONT_KILL_APP)
    private fun ask(ctx: Context) = ComponentName(ctx, AskTextActivity::class.java)
}
