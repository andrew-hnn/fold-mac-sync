package io.github.andrewhnn.agent

import android.app.DownloadManager
import android.content.Context
import android.util.Log
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.Translator
import com.google.mlkit.nl.translate.TranslatorOptions
import io.github.andrewhnn.agent.task.English
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/** Google's small offline translator (ML Kit), Vietnamese to English. What it gets stays on the phone. Its model, about 30 MB, comes once, over any network: the user wants it so. */
object Translate : English {
    private var translator: Translator? = null
    @Volatile private var ready = false
    /** Apps show the same lines on every page. */
    private val known = ConcurrentHashMap<String, String>()

    /** Why nothing is translated, for the log. */
    @Volatile var state = "closed"
        private set

    /** Gets the model if it is missing. Until then every line stays untranslated. */
    @Synchronized fun prepare(ctx: Context) {
        if (ready || translator != null) return
        state = "waits for its model"
        runCatching { dropOld(ctx) }.onFailure { Log.w(TAG, "The old download stays: $it") }
        val new = Translation.getClient(TranslatorOptions.Builder().setSourceLanguage(TranslateLanguage.VIETNAMESE).setTargetLanguage(TranslateLanguage.ENGLISH).build())
        translator = new
        new.downloadModelIfNeeded(DownloadConditions.Builder().build())
            .addOnSuccessListener { ready = true; state = "ready" }
            .addOnFailureListener { Log.w(TAG, "The translator's model didn't come: $it"); close(); state = "failed: ${it.message}" }
    }

    /** Agent once asked for the model over Wi-Fi only. ML Kit waits for that download instead of starting one that any network can carry. */
    private fun dropOld(ctx: Context) {
        val prefs = ctx.getSharedPreferences("agent", Context.MODE_PRIVATE)
        if (prefs.getBoolean(DROPPED, false)) return
        val dm = ctx.getSystemService(DownloadManager::class.java)
        // An app only sees its own downloads. Gemma's are the only other ones here.
        dm.query(DownloadManager.Query().setFilterByStatus(DownloadManager.STATUS_PENDING or DownloadManager.STATUS_PAUSED)).use { c ->
            while (c.moveToNext()) {
                val from = c.getString(c.getColumnIndexOrThrow(DownloadManager.COLUMN_URI))
                if (from != Gemma.URL && from != Gemma.SMALL_URL) { dm.remove(c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_ID))); Log.i(TAG, "Dropped the old download of the translator's model") }
            }
        }
        prefs.edit().putBoolean(DROPPED, true).apply()
    }

    /** Frees its memory. */
    @Synchronized fun close() { ready = false; translator?.close(); translator = null; state = "closed" }

    /** Not on the main thread. */
    override fun of(text: String): String? {
        val now = translator?.takeIf { ready } ?: return null
        known[text]?.let { return it }
        if (known.size > 2_000) known.clear()
        return runCatching { Tasks.await(now.translate(text), 2, TimeUnit.SECONDS) }.getOrNull()?.also { known[text] = it }
    }

    private const val TAG = "Agent"
    private const val DROPPED = "translator-any-network"
}
