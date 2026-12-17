package io.github.andrewhnn.recap

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.Locale

/** Transcribe on the phone, summarise the text with Claude, save the recap, delete the audio. */
object RecapProcessor {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val lock = Mutex() // one recogniser session at a time
    /** Bumped on every saved recap so the Recaps screen reloads. */
    val changes = MutableStateFlow(0)

    fun prefs(ctx: Context) = ctx.getSharedPreferences("recap", Context.MODE_PRIVATE)

    /** Processes in [ProcessingService] so the work (and a long Gemma run) survives the app being in the background. */
    fun process(ctx: Context, session: String, expectedChunks: Int) {
        val i = android.content.Intent(ctx, ProcessingService::class.java)
            .putExtra("session", session).putExtra("chunks", expectedChunks)
        runCatching { ctx.startForegroundService(i) }.onFailure {
            Log.w("Recap", "foreground service not allowed, processing in place", it)
            run(ctx, session, expectedChunks)
        }
    }

    fun run(ctx: Context, session: String, expectedChunks: Int) = scope.launch {
        lock.withLock {
            val dir = RecapStore.audioDir(ctx, session)
            val chunks = dir.listFiles { f -> f.name.endsWith(".ogg") }.orEmpty().sortedBy { it.name }
            val prefs = prefs(ctx)
            val language = prefs.getString("language", null) ?: Locale.getDefault().toLanguageTag()
            var transcript = ""
            val recap = try {
                Gemma.finishDownload(ctx)
                val gemma = Gemma.available(ctx)
                // Transcript: Gemma listens to the audio itself; otherwise ML Kit speech, then the platform recogniser.
                transcript = (if (gemma) runCatching { Gemma.transcribe(ctx, chunks, language) }
                    .onFailure { Log.w("Recap", "Gemma transcript failed", it) }.getOrNull()
                    ?.also { Log.i("Recap", "transcribed with Gemma") } else null)
                    ?: runCatching { OnDevice.transcribe(chunks, language) }
                        .onFailure { Log.w("Recap", "ML Kit speech failed", it) }.getOrNull()
                        ?.also { Log.i("Recap", "transcribed with ML Kit") }
                    ?: Transcriber.transcribe(ctx, chunks, language)
                val key = prefs.getString("anthropic_key", null).orEmpty()
                // Summary: Nano (AICore refuses apps in the background, so this can fail), then Gemma, then Claude.
                val summary = if (transcript.isBlank()) "No speech recognised." else
                    (if (OnDevice.nanoAvailable()) runCatching { OnDevice.summarise(Summariser.SYSTEM, transcript) }
                        .onFailure { Log.w("Recap", "Nano summary failed (foreground=${Background.inForeground()})", it) }.getOrNull()
                        ?.takeIf { it.isNotBlank() }?.also { Log.i("Recap", "summarised with Gemini Nano") } else null)
                    ?: (if (gemma) runCatching { Gemma.summarise(ctx, Summariser.SYSTEM, transcript) }
                        .onFailure { Log.w("Recap", "Gemma summary failed", it) }.getOrNull()
                        ?.also { Log.i("Recap", "summarised with Gemma") } else null)
                    ?: if (key.isNotBlank()) Summariser.summarise(key, transcript)
                    else error("No on-device model could summarise this. Download Gemma 4 or add a Claude API key in Recaps")
                val missing = expectedChunks - chunks.size
                Recap(session, System.currentTimeMillis(), chunks.size, summary, transcript,
                    if (missing > 0) "$missing minute(s) of audio didn't arrive from the watch" else null)
            } catch (e: Exception) {
                Log.w("Recap", "session $session failed", e)
                Recap(session, System.currentTimeMillis(), chunks.size, "", transcript, e.message ?: e.toString())
            }
            finish(ctx, recap)
        }
    }

    private fun finish(ctx: Context, recap: Recap) {
        RecapStore.save(ctx, recap)
        // Audio stays with the recap so it can be played back in the app; deleting the recap deletes it.
        changes.value++
        notify(ctx, recap)
    }

    private fun notify(ctx: Context, r: Recap) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("recaps", "Recaps", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(ctx, 0, Intent(ctx, RecapsActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        nm.notify(r.id.hashCode(), Notification.Builder(ctx, "recaps")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle(if (r.error == null) "Recap ready" else "Recap needs attention")
            .setContentText(r.summary.lineSequence().firstOrNull().orEmpty().ifBlank { r.error })
            .setContentIntent(open)
            .setAutoCancel(true)
            .build())
    }
}
