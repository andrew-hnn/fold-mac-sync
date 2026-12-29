package io.github.andrewhnn.agent

import android.app.Activity
import android.app.Application
import android.content.Context
import android.os.Bundle
import org.json.JSONArray
import org.json.JSONObject

/** Which languages the user speaks to Agent, and their own names for the phone's settings. Each language is one more recogniser that hears every request. */
object Speaking {
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("speaking", Context.MODE_PRIVATE)

    /** At least one of [Words.LANGUAGES]. */
    fun languages(ctx: Context): Set<String> = prefs(ctx).getStringSet("languages", null)?.filter { it in Words.LANGUAGES }?.toSet()?.ifEmpty { null } ?: Words.LANGUAGES.toSet()

    fun use(ctx: Context, language: String, on: Boolean) {
        val all = languages(ctx).let { if (on) it + language else it - language }
        if (all.isEmpty()) return
        prefs(ctx).edit().putStringSet("languages", all).apply()
        load(ctx, all, words(ctx))
    }

    fun words(ctx: Context): Map<Switch, List<String>> = runCatching {
        val saved = JSONObject(prefs(ctx).getString("words", null) ?: "{}")
        Switch.entries.associateWith { s -> saved.optJSONArray(s.name)?.let { a -> List(a.length()) { a.getString(it) } }.orEmpty() }.filterValues { it.isNotEmpty() }
    }.getOrDefault(emptyMap())

    /** Replaces the user's own names for [switch]. */
    fun name(ctx: Context, switch: Switch, names: List<String>) {
        val all = (words(ctx) + (switch to names)).filterValues { it.isNotEmpty() }
        prefs(ctx).edit().putString("words", JSONObject().apply { all.forEach { (s, n) -> put(s.name, JSONArray(n)) } }.toString()).apply()
        load(ctx, languages(ctx), all)
    }

    fun load(ctx: Context, languages: Set<String> = languages(ctx), words: Map<Switch, List<String>> = words(ctx)) { Words.now = Dictionary(languages, words) }
}

/** Reads the user's choice before anything else runs, because every way into Agent uses it. */
class App : Application() {
    override fun onCreate() {
        super.onCreate()
        registerActivityLifecycleCallbacks(Front)
        // The shell user's process can't read Agent's settings. It has no use for them, and keeps the usual words.
        runCatching { Speaking.load(this) }
    }
}

/** Whether the user has Agent in front of them. Only then does Android let it open another app. */
object Front : Application.ActivityLifecycleCallbacks {
    private var pages = 0
    /** The assistant's card is no activity. */
    @Volatile var card = false
    val visible get() = pages > 0 || card

    override fun onActivityStarted(activity: Activity) { pages++ }
    override fun onActivityStopped(activity: Activity) { pages-- }
    override fun onActivityCreated(activity: Activity, state: Bundle?) {}
    override fun onActivityResumed(activity: Activity) {}
    override fun onActivityPaused(activity: Activity) {}
    override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) {}
    override fun onActivityDestroyed(activity: Activity) {}
}
