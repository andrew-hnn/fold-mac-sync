package io.github.andrewhnn.agent

import android.content.Context

/**
 * What the user wants every model to know about them, in their own words: "Trường là ...", "GrabBike thường, không lấy Plus".
 * Only the user writes it. It stays on the phone, except that a task given to Gemini takes it along.
 */
object Profile {
    /** Leaves room for the screen in Gemma's 4096 tokens. */
    const val MAX = 1_500

    fun get(ctx: Context): String = prefs(ctx).getString("text", "").orEmpty()
    fun set(ctx: Context, text: String) = prefs(ctx).edit().putString("text", text.trim().take(MAX)).apply()

    /** The goal with the profile in front, for a model. */
    fun with(ctx: Context, goal: String): String {
        val about = get(ctx)
        return if (about.isEmpty()) goal else "$goal\n\nWhat the user told you about themselves. Use it where the goal leaves something open. The goal wins where they differ:\n$about"
    }

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("profile", Context.MODE_PRIVATE)
}
