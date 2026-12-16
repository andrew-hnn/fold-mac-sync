package io.github.andrewhnn.foldsync.recap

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

    fun process(ctx: Context, session: String, expectedChunks: Int) = scope.launch {
        lock.withLock {
            val dir = RecapStore.audioDir(ctx, session)
            val chunks = dir.listFiles { f -> f.name.endsWith(".ogg") }.orEmpty().sortedBy { it.name }
            val prefs = prefs(ctx)
            val language = prefs.getString("language", null) ?: Locale.getDefault().toLanguageTag()
            var transcript = ""
            val recap = try {
                transcript = Transcriber.transcribe(ctx, chunks, language)
                val key = prefs.getString("anthropic_key", null).orEmpty()
                val summary = when {
                    transcript.isBlank() -> "No speech recognised."
                    key.isBlank() -> error("Add a Claude API key in Recaps to get summaries")
                    else -> Summariser.summarise(key, transcript)
                }
                val missing = expectedChunks - chunks.size
                Recap(session, System.currentTimeMillis(), chunks.size, summary, transcript,
                    if (missing > 0) "$missing minute(s) of audio didn't arrive from the watch" else null)
            } catch (e: Exception) {
                Log.w("Recap", "session $session failed", e)
                Recap(session, System.currentTimeMillis(), chunks.size, "", transcript, e.message ?: e.toString())
            }
            RecapStore.save(ctx, recap)
            // Audio is deleted once there is a transcript; kept for a retry if transcription itself failed.
            if (transcript.isNotBlank() || recap.error == null) dir.deleteRecursively()
            changes.value++
            notify(ctx, recap)
        }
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
