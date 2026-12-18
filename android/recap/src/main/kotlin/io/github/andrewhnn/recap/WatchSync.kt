package io.github.andrewhnn.recap

import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import com.google.android.gms.wearable.Asset
import com.google.android.gms.wearable.PutDataMapRequest
import com.google.android.gms.wearable.Wearable
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.tasks.await

/**
 * Mirrors every recap to the watch as a Data Layer item /recap/item/<id>: title, summary, transcript and the
 * audio chunks as Assets. Called from [RecapStore] on save and delete, so redo and delete sync with no button.
 */
object WatchSync {
    const val ITEM = "/recap/item"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val sendLock = Mutex()

    /** First line of the summary is the title; an optional "Topic: x" line follows (see Summariser.SYSTEM). */
    fun title(r: Recap): String = r.summary.lineSequence().firstOrNull { it.isNotBlank() }?.trim().orEmpty()
    fun topic(r: Recap): String = r.summary.lineSequence().filter { it.isNotBlank() }.drop(1).firstOrNull()
        ?.takeIf { it.trim().startsWith("Topic:", ignoreCase = true) }?.substringAfter(':')?.trim()?.takeIf { it.isNotEmpty() } ?: "Other"
    fun body(r: Recap): String {
        val lines = r.summary.lineSequence().dropWhile { it.isBlank() }.drop(1).dropWhile { it.isBlank() }.toList()
        return (if (lines.firstOrNull()?.trim()?.startsWith("Topic:", ignoreCase = true) == true) lines.drop(1) else lines).joinToString("\n").trim()
    }

    fun push(ctx: Context, r: Recap, includeAudio: Boolean = false) {
        val app = ctx.applicationContext
        scope.launch { sendLock.withLock {
            val fds = mutableListOf<ParcelFileDescriptor>()
            try {
                val latest = RecapStore.get(app, r.id) ?: return@withLock
                val files = if (includeAudio) RecapStore.audio(app, latest.id) else emptyList()
                val parts = latest.allParts()
                val req = PutDataMapRequest.create("$ITEM/${r.id}").apply {
                    dataMap.putString("title", title(latest))
                    dataMap.putString("summary", body(latest))
                    dataMap.putString("transcript", latest.transcript.take(40_000))
                    dataMap.putString("error", latest.error.orEmpty())
                    dataMap.putLong("endedAt", latest.endedAt)
                    dataMap.putInt("minutes", latest.minutes)
                    dataMap.putInt("chunks", files.size)
                    dataMap.putIntegerArrayList("partChunks", ArrayList(parts.map { if (includeAudio) RecapStore.audioPart(app, it.id).size else 0 }))
                    dataMap.putLongArray("partTimes", parts.map { it.endedAt }.toLongArray())
                    files.forEachIndexed { i, f ->
                        val fd = ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY).also(fds::add)
                        dataMap.putAsset("a$i", Asset.createFromFd(fd))
                    }
                }.asPutDataRequest().setUrgent()
                Wearable.getDataClient(app).putDataItem(req).await()
            } catch (e: Exception) {
                android.util.Log.w("WatchSync", "push ${r.id} failed", e)
            } finally {
                fds.forEach { runCatching { it.close() } }
            }
        } }
    }

    fun delete(ctx: Context, id: String) {
        val app = ctx.applicationContext
        scope.launch { sendLock.withLock {
            if (RecapStore.get(app, id) != null) return@withLock
            runCatching {
                Wearable.getDataClient(app).deleteDataItems(Uri.Builder().scheme("wear").authority("*").path("$ITEM/$id").build()).await()
            }
        } }
    }

    /** Publishes the schedule the watch arms its alarms from. */
    private fun pushSchedule(ctx: Context, spec: String, probeSec: Int, gapSec: Int, diagnosticsUntil: Long) {
        val req = PutDataMapRequest.create("/recap/schedule").apply {
            dataMap.putString("spec", spec)
            dataMap.putInt("probeSec", probeSec)
            dataMap.putInt("gapSec", gapSec)
            dataMap.putLong("diagnosticsUntil", diagnosticsUntil)
        }.asPutDataRequest().setUrgent()
        Wearable.getDataClient(ctx.applicationContext).putDataItem(req)
    }

    /** The "schedule" the watch runs when automatic listening is on: the whole day, every day. There are no windows to set. */
    const val ALL_DAY = "daily 00:00-23:59"

    /** Pushes the automatic-listening state and timing to the watch if it differs from what was last sent. */
    fun syncSchedule(ctx: Context) {
        val prefs = RecapProcessor.prefs(ctx)
        val spec = if (prefs.getBoolean("autoListen", true)) ALL_DAY else ""
        val probeSec = prefs.getInt("probeSec", 8).coerceIn(3, 60)
        val gapSec = prefs.getInt("gapSec", 240).coerceIn(60, 1800)
        val diagnosticsUntil = prefs.getLong("diagnosticsUntil", 0L).takeIf { it > System.currentTimeMillis() } ?: 0L
        if (spec != prefs.getString("schedule", null) || prefs.getInt("sentProbe", -1) != probeSec ||
            prefs.getInt("sentGap", -1) != gapSec || prefs.getLong("sentDiagnosticsUntil", -1L) != diagnosticsUntil) {
            prefs.edit().putString("schedule", spec).putInt("sentProbe", probeSec).putInt("sentGap", gapSec)
                .putLong("sentDiagnosticsUntil", diagnosticsUntil).apply()
            pushSchedule(ctx, spec, probeSec, gapSec, diagnosticsUntil)
        }
    }

    /** Re-sends everything, e.g. from Settings after pairing a new watch. */
    fun pushAll(ctx: Context) = RecapStore.all(ctx).forEach { push(ctx, it) }
}
