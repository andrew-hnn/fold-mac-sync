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
import kotlinx.coroutines.tasks.await

/**
 * Mirrors every recap to the watch as a Data Layer item /recap/item/<id>: title, summary and the
 * audio chunks as Assets. Called from [RecapStore] on save and delete, so redo and delete sync with no button.
 */
object WatchSync {
    const val ITEM = "/recap/item"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** First line of the summary is the title (see Summary.SYSTEM). */
    fun title(r: Recap): String = if (r.pending) "Waiting to summarise" else
        r.summary.lineSequence().firstOrNull { it.isNotBlank() }?.trim().orEmpty()
    fun body(r: Recap): String = r.summary.lineSequence().dropWhile { it.isBlank() }.drop(1).joinToString("\n").trim()

    fun push(ctx: Context, r: Recap) {
        val app = ctx.applicationContext
        scope.launch {
            val fds = mutableListOf<ParcelFileDescriptor>()
            try {
                val files = RecapStore.audio(app, r.id)
                val req = PutDataMapRequest.create("$ITEM/${r.id}").apply {
                    dataMap.putString("title", title(r))
                    dataMap.putString("summary", body(r))
                    dataMap.putString("transcript", "") // transcripts are gone; the watch app still reads the key
                    dataMap.putString("error", r.error.orEmpty())
                    dataMap.putLong("endedAt", r.endedAt)
                    dataMap.putInt("minutes", r.minutes)
                    dataMap.putInt("chunks", files.size)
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
        }
    }

    fun delete(ctx: Context, id: String) {
        val app = ctx.applicationContext
        scope.launch {
            runCatching {
                Wearable.getDataClient(app).deleteDataItems(Uri.Builder().scheme("wear").authority("*").path("$ITEM/$id").build()).await()
            }
        }
    }

    /** Publishes the schedule the watch arms its alarms from. */
    fun pushSchedule(ctx: Context, spec: String, probeSec: Int, gapSec: Int) {
        val req = PutDataMapRequest.create("/recap/schedule").apply {
            dataMap.putString("spec", spec)
            dataMap.putInt("probeSec", probeSec)
            dataMap.putInt("gapSec", gapSec)
        }.asPutDataRequest().setUrgent()
        Wearable.getDataClient(ctx.applicationContext).putDataItem(req)
    }

    /** Re-sends everything, e.g. from Settings after pairing a new watch. */
    fun pushAll(ctx: Context) = RecapStore.all(ctx).forEach { push(ctx, it) }
}
