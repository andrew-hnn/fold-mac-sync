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

    private fun saved(ctx: Context, id: String): JSONObject? = runCatching { JSONObject(prefs(ctx).getString(id, null)!!) }.getOrNull()

    /** The way for [id], see [Trail.key], which is marked already. */
    fun get(ctx: Context, id: String, goal: String = ""): Trail = saved(ctx, id).let { Trail(Step.all(it?.optString("steps").orEmpty()), mark(ctx), Step.all(it?.optString("wrong").orEmpty()), goal) }

    /** How exactly [goal] was understood the last time it went the way [id], or null. */
    fun plan(ctx: Context, id: String, goal: String): Plan? = saved(ctx, id)?.optJSONObject("reading")?.takeIf { it.optString("goal") == mark(ctx)(goal) }?.let { Reading.plan(goal, it) }

    /** Whether anything is remembered. */
    fun any(ctx: Context) = prefs(ctx).all.isNotEmpty()

    /** How often everything was forgotten. A task that began before that has nothing to add. */
    @Volatile var clears = 0
        private set

    /** Remembers [steps] for [id], with the [plan] that they were for, and forgets the way when there are none. Null changes nothing. Returns whether there is a way now. */
    @Synchronized fun set(ctx: Context, id: String, steps: List<Step>?, plan: Plan? = null, whole: Boolean = false): Boolean {
        val old = saved(ctx, id)
        if (steps == null) return Step.all(old?.optString("steps").orEmpty()).isNotEmpty()
        if (steps.isEmpty()) prefs(ctx).edit().remove(id).apply()
        else put(ctx, id, JSONObject().putOpt("reading", plan?.let { Reading.of(it, it.goal)?.put("goal", mark(ctx)(it.goal)) }).put("steps", json(steps)).put("whole", whole).putOpt("wrong", old?.opt("wrong")))
        return steps.isNotEmpty()
    }

    private fun json(steps: List<Step>) = JSONArray(steps.map { it.json() }).toString()

    private fun put(ctx: Context, id: String, way: JSONObject) {
        val p = prefs(ctx)
        val edit = p.edit().putString(id, way.put("time", System.currentTimeMillis()).toString())
        fun time(value: Any?) = runCatching { JSONObject(value as String).getLong("time") }.getOrDefault(0)
        (p.all - id).entries.sortedByDescending { time(it.value) }.drop(MOST - 1).forEach { edit.remove(it.key) }
        edit.apply()
    }

    /** The user wants another way than [id]: the line that it ended with isn't taken again for this request. The way into a ride or an order is only forgotten. */
    @Synchronized fun refuse(ctx: Context, id: String) {
        val old = saved(ctx, id) ?: return
        val last = Step.all(old.optString("steps")).lastOrNull()?.takeIf { old.optBoolean("whole") && it.role.isEmpty() && it.query == -1 }
        val wrong = (Step.all(old.optString("wrong")) + listOfNotNull(last)).distinct().takeLast(10)
        if (wrong.isEmpty()) prefs(ctx).edit().remove(id).apply() else put(ctx, id, JSONObject().put("wrong", json(wrong)))
    }

    @Synchronized fun clear(ctx: Context) { clears++; prefs(ctx).edit().clear().apply() }
}
