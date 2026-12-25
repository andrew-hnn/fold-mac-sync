package io.github.andrewhnn.agent

import android.content.Context
import io.github.andrewhnn.agent.task.About
import io.github.andrewhnn.agent.task.Ask
import io.github.andrewhnn.agent.task.Plan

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

    /** Its lines, sorted by what they are about. A new line costs a question or two, once. */
    fun sorted(ctx: Context, ask: Ask): List<About> {
        val known = ctx.getSharedPreferences("about", Context.MODE_PRIVATE)
        val lines = get(ctx).lines().map { it.trim() }.filter { it.isNotEmpty() }
        val all = lines.map { line -> known.getString(line, null)?.let { About.parse(line, it) } ?: About.sort(line, ask) }
        known.edit().clear().apply { all.forEach { putString(it.line, it.json()) } }.apply()
        return all
    }

    /** The lines that fit a kind of task, for Gemini. A line that Gemma hasn't sorted yet fits every kind. */
    fun fitting(ctx: Context, kind: Plan.Kind): List<String> {
        val known = ctx.getSharedPreferences("about", Context.MODE_PRIVATE)
        return get(ctx).lines().map { it.trim() }.filter { it.isNotEmpty() }
            .filter { line -> known.getString(line, null)?.let { About.parse(line, it) }?.let { kind in it.type.kinds } != false }
    }

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("profile", Context.MODE_PRIVATE)
}
