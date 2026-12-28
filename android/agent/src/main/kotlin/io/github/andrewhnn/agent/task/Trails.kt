package io.github.andrewhnn.agent.task

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.util.UUID

/**
 * The ways through apps that worked, on this phone only. Neither the request nor the lines are kept, only marks of them that need a secret
 * made on this phone, so the file doesn't say what the user asked or whom a line named.
 */
object Trails {
    private const val MOST = 200
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("trails", Context.MODE_PRIVATE)
    private fun secrets(ctx: Context) = ctx.getSharedPreferences("trails_secret", Context.MODE_PRIVATE)

    @Synchronized private fun secret(ctx: Context) = secrets(ctx).let { p -> p.getString("secret", null) ?: UUID.randomUUID().toString().also { p.edit().putString("secret", it).apply() } }

    fun mark(ctx: Context): (String) -> String {
        val secret = secret(ctx)
        return { words -> MessageDigest.getInstance("SHA-256").digest("$secret\n$words".toByteArray()).take(12).joinToString("") { "%02x".format(it) } }
    }

    /** The way for [id], see [Trail.key], which is marked already. */
    fun get(ctx: Context, id: String): Trail = Trail(prefs(ctx).getString(id, null)?.let { runCatching { JSONObject(it).getString("steps") }.getOrNull() }?.let(Step::all).orEmpty(), mark(ctx))

    /** How exactly [goal] was understood the last time it went the way [id], or null. */
    fun plan(ctx: Context, id: String, goal: String): Plan? = prefs(ctx).getString(id, null)?.let { runCatching { JSONObject(it).getJSONObject("reading") }.getOrNull() }
        ?.takeIf { it.optString("goal") == mark(ctx)(goal) }?.let { Reading.plan(goal, it) }

    /** Remembers [steps] for [id], with the [plan] that they were for, and forgets the way when there are none. Null changes nothing. Returns whether there is a way now. */
    @Synchronized fun set(ctx: Context, id: String, steps: List<Step>?, plan: Plan? = null): Boolean {
        val p = prefs(ctx)
        if (steps == null) return id in p
        val edit = p.edit()
        if (steps.isEmpty()) edit.remove(id) else {
            val reading = plan?.let { Reading.of(it, it.goal)?.put("goal", mark(ctx)(it.goal)) }
            edit.putString(id, JSONObject().putOpt("reading", reading).put("time", System.currentTimeMillis()).put("steps", JSONArray(steps.map { it.json() }).toString()).toString())
            fun time(value: Any?) = runCatching { JSONObject(value as String).getLong("time") }.getOrDefault(0)
            (p.all - id).entries.sortedByDescending { time(it.value) }.drop(MOST - 1).forEach { edit.remove(it.key) }
        }
        edit.apply()
        return steps.isNotEmpty()
    }

    fun forget(ctx: Context, id: String) { set(ctx, id, emptyList()) }
    @Synchronized fun clear(ctx: Context) = prefs(ctx).edit().clear().apply()
}
