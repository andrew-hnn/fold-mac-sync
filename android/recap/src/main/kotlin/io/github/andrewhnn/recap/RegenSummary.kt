package io.github.andrewhnn.recap

import android.content.Context
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

/**
 * "Regenerate summary": writes a new summary from the transcript the recap already has (no re-transcribing).
 * Runs while Recap is on screen: Gemini Nano first (AICore only allows it in the foreground), then Claude if a key is set.
 */
object RegenSummary {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** Id of the recap being regenerated, or null. */
    val running = MutableStateFlow<String?>(null)

    fun run(ctx: Context, r: Recap) {
        if (running.value != null || r.transcript.isBlank()) return
        val app = ctx.applicationContext
        running.value = r.id
        scope.launch {
            try {
                val key = RecapProcessor.prefs(app).getString("anthropic_key", null).orEmpty()
                val summary = (if (OnDevice.nanoAvailable()) runCatching { OnDevice.summarise(Summariser.SYSTEM, r.transcript) }
                    .onFailure { Log.w("RegenSummary", "Nano failed", it) }.getOrNull()?.takeIf { it.isNotBlank() } else null)
                    ?: if (key.isNotBlank()) Summariser.summarise(key, r.transcript)
                    else error("No model available to summarise. Keep Recap open for Gemini Nano, or add a Claude API key in Settings")
                val cleanSummary = if (summary.lineSequence().firstOrNull()?.startsWith("Conversation:", ignoreCase = true) == true)
                    summary.lineSequence().drop(1).joinToString("\n").trim() else summary
                RecapStore.save(app, r.copy(summary = cleanSummary, error = null))
            } catch (e: Exception) {
                Log.w("RegenSummary", "failed", e)
                RecapStore.save(app, r.copy(error = e.message ?: e.toString()))
            } finally {
                running.value = null
                RecapProcessor.changes.value++
            }
        }
    }
}
