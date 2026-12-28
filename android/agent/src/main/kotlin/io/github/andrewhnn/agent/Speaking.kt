package io.github.andrewhnn.agent

import android.app.Application
import android.content.Context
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
        // The shell user's process can't read Agent's settings. It has no use for them, and keeps the usual words.
        runCatching { Speaking.load(this) }
    }
}
