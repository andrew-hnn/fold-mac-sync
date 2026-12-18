package io.github.andrewhnn.recap

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.Locale
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** Transcribes on the phone and saves recaps of qualifying conversations. */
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
            var gemmaDecision: String? = null
            val recap = try {
                Gemma.finishDownload(ctx)
                // Gemma first: it listens to the audio itself and, unlike Nano, also runs in the background.
                val zone = ZoneId.systemDefault()
                val day = Instant.ofEpochMilli(System.currentTimeMillis()).atZone(zone).toLocalDate()
                val mergeChoices = RecapStore.all(ctx).asSequence()
                    .filter { it.id != session && it.error == null && !Summariser.rejected(it.summary) }
                    .filter { Instant.ofEpochMilli(it.endedAt).atZone(zone).toLocalDate() == day }
                    .take(20).map { MergeDecision.Candidate(it.id, it.endedAt, it.summary) }.toList()
                val gemma = if (Gemma.available(ctx)) runCatching {
                    Gemma.process(ctx, chunks, language, Summariser.SYSTEM) { summary ->
                        mergeChoices.takeIf { it.isNotEmpty() }?.let { MergeDecision.prompt(summary, it, zone) }
                    }
                }
                    .onFailure { Log.w("Recap", "Gemma failed", it) }.getOrNull()?.also { Log.i("Recap", "transcribed and summarised with Gemma") }
                    ?.takeIf { it.summary.isNotBlank() } else null
                gemmaDecision = gemma?.continuation
                transcript = gemma?.transcript
                    ?: runCatching { OnDevice.transcribe(chunks, language) }
                        .onFailure { Log.w("Recap", "ML Kit speech failed", it) }.getOrNull()
                        ?.also { Log.i("Recap", "transcribed with ML Kit") }
                    ?: Transcriber.transcribe(ctx, chunks, language)
                val key = prefs.getString("anthropic_key", null).orEmpty()
                // Without Gemma: Nano (AICore only allows it while Recap is on screen), then Claude.
                val summary = gemma?.summary ?: if (transcript.isBlank()) "No speech recognised." else
                    (if (OnDevice.nanoAvailable()) runCatching { OnDevice.summarise(Summariser.SYSTEM, transcript) }
                        .onFailure { Log.w("Recap", "Nano summary failed (foreground=${Background.inForeground()})", it) }.getOrNull()
                        ?.takeIf { it.isNotBlank() }?.also { Log.i("Recap", "summarised with Gemini Nano") } else null)
                    ?: if (key.isNotBlank()) Summariser.summarise(key, transcript)
                    else error("No on-device model could summarise this in the background. Open Recap and tap Redo, download Gemma 4, or add a Claude API key")
                if (transcript.isBlank() || Summariser.rejected(summary)) {
                    RecapStore.delete(ctx, session)
                    changes.value++
                    Log.i("Recap", "session $session did not qualify for a recap")
                    return@withLock
                }
                val missing = expectedChunks - chunks.size
                Recap(session, System.currentTimeMillis(), chunks.size, summary, transcript,
                    if (missing > 0) "$missing minute(s) of audio didn't arrive from the watch" else null)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("Recap", "session $session failed", e)
                Recap(session, System.currentTimeMillis(), chunks.size, "", transcript, e.message ?: e.toString())
            }
            val target = if (recap.error == null && !Summariser.rejected(recap.summary)) try {
                continuation(ctx, recap, gemmaDecision)
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { Log.w("Recap", "continuation decision failed; keeping new recap", e); null } else null
            finish(ctx, if (target == null) recap else merge(target, recap))
        }
    }

    private suspend fun continuation(ctx: Context, incoming: Recap, gemmaDecision: String?): Recap? {
        val zone = ZoneId.systemDefault()
        val day = Instant.ofEpochMilli(incoming.endedAt).atZone(zone).toLocalDate()
        val candidates = RecapStore.all(ctx).asSequence()
            .filter { it.id != incoming.id && it.error == null && !Summariser.rejected(it.summary) }
            .filter { Instant.ofEpochMilli(it.endedAt).atZone(zone).toLocalDate() == day }
            .take(20).toList()
        if (candidates.isEmpty()) return null
        val choices = candidates.map { MergeDecision.Candidate(it.id, it.endedAt, it.summary) }
        val prompt = MergeDecision.prompt(incoming.summary, choices, zone)
        val key = prefs(ctx).getString("anthropic_key", null).orEmpty()
        val answer = gemmaDecision ?: (if (runCatching { Gemma.available(ctx) }.getOrDefault(false)) runCatching { Gemma.decide(ctx, prompt) }
            .onFailure { Log.w("Recap", "Gemma continuation decision failed", it) }.getOrNull() else null)
            ?: (if (Background.inForeground() && runCatching { OnDevice.nanoAvailable() }.getOrDefault(false)) runCatching { OnDevice.decide(prompt) }
                .onFailure { Log.w("Recap", "Nano continuation decision failed", it) }.getOrNull() else null)
            ?: (if (key.isNotBlank()) runCatching { Summariser.decide(key, prompt) }
                .onFailure { Log.w("Recap", "Claude continuation decision failed", it) }.getOrNull() else null)
            ?: "NEW"
        val id = MergeDecision.parse(answer, choices) ?: return null
        return candidates.firstOrNull { it.id == id }
    }

    private fun merge(earlier: Recap, incoming: Recap): Recap {
        val time = Instant.ofEpochMilli(incoming.endedAt).atZone(ZoneId.systemDefault())
            .format(DateTimeFormatter.ofPattern("HH:mm"))
        val marker = "Later, $time"
        val notes = MergeDecision.points(incoming.summary)
        return earlier.copy(
            endedAt = incoming.endedAt,
            minutes = earlier.minutes + incoming.minutes,
            summary = earlier.summary.trimEnd() + "\n\n$marker\n$notes",
            transcript = earlier.transcript.trimEnd() + "\n\n$marker\n" + incoming.transcript.trim(),
            parts = earlier.allParts() + incoming.allParts(),
        )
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
