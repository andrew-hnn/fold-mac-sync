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
    fun set(ctx: Context, text: String) {
        prefs(ctx).edit().putString("text", text.trim().take(MAX)).apply()
        // What was deleted is forgotten everywhere.
        val known = known(ctx)
        known.edit().apply { (known.all.keys - lines(ctx).toSet()).forEach(::remove) }.apply()
    }

    /** The goal with the profile in front, for a model. */
    fun with(ctx: Context, goal: String): String {
        val about = get(ctx)
        return if (about.isEmpty()) goal else "$goal\n\nWhat the user told you about themselves. Use it where the goal leaves something open. The goal wins where they differ:\n$about"
    }

    private fun lines(ctx: Context) = get(ctx).lines().map { it.trim() }.filter { it.isNotEmpty() }

    /** Its lines, sorted by what they are about. A new line costs a question or two, once. One that can't be sorted is tried in three tasks. */
    fun sorted(ctx: Context, ask: Ask): List<About> {
        val known = known(ctx)
        val edit = known.edit()
        return lines(ctx).map { line ->
            val saved = known.getString(line, null)
            saved?.let { About.parse(line, it) } ?: run {
                val tries = 1 + (saved?.removePrefix(TRIED)?.toIntOrNull() ?: 0)
                val sorted = About.sort(line, ask)
                val about = sorted ?: About(line, About.Type.OTHER)
                edit.putString(line, if (sorted != null || tries == 3) about.json() else "$TRIED$tries")
                about
            }
        }.also { edit.apply() }
    }

    /** Some lines were never sorted. */
    fun unsorted(ctx: Context) = known(ctx).let { known -> lines(ctx).any { it !in known } }

    /** The lines that fit a kind of task, for Gemini. Without Gemma no line is ever sorted, and then all of them count. */
    fun fitting(ctx: Context, kind: Plan.Kind): List<String> {
        val known = known(ctx)
        return lines(ctx).filter { line -> !Gemma.npuReady(ctx) || known.getString(line, null)?.let { About.parse(line, it) }?.let { kind in it.type.kinds } == true }
    }

    /** Before a number: how often a line couldn't be sorted. */
    private const val TRIED = "?"
    private fun known(ctx: Context) = ctx.getSharedPreferences("about", Context.MODE_PRIVATE)
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("profile", Context.MODE_PRIVATE)
}
