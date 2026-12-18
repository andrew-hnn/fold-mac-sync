package io.github.andrewhnn.foldsync.wear

import android.util.Log
import com.google.android.gms.tasks.Tasks
import com.google.android.gms.wearable.DataEvent
import com.google.android.gms.wearable.DataEventBuffer
import com.google.android.gms.wearable.DataMapItem
import com.google.android.gms.wearable.Wearable
import com.google.android.gms.wearable.WearableListenerService
import java.io.File

/** Stores the recaps (and audio Assets) the phone publishes as /recap/item/<id>; removes them when the phone deletes. */
class RecapSyncListener : WearableListenerService() {
    override fun onDataChanged(events: DataEventBuffer) {
        for (e in events) {
            val path = e.dataItem.uri.path ?: continue
            if (!path.startsWith("/recap/item/")) continue
            val id = path.substringAfterLast('/')
            if (e.type == DataEvent.TYPE_DELETED) { WatchStore.delete(this, id); continue }
            runCatching {
                val map = DataMapItem.fromDataItem(e.dataItem).dataMap
                val dir = WatchStore.audioDir(this, id)
                val staging = File(dir.parentFile, "$id.staging").apply { deleteRecursively(); mkdirs() }
                val n = map.getInt("chunks", 0)
                for (i in 0 until n) {
                    val asset = map.getAsset("a$i") ?: error("Missing audio asset $i for $id")
                    val tmp = File(staging, "$i.part")
                    Tasks.await(Wearable.getDataClient(this).getFdForAsset(asset)).inputStream.use { inp -> tmp.outputStream().use { inp.copyTo(it) } }
                    check(tmp.renameTo(File(staging, "$i.ogg"))) { "Could not finish audio asset $i" }
                }
                val backup = File(dir.parentFile, "$id.backup").apply { deleteRecursively() }
                if (dir.exists()) check(dir.renameTo(backup)) { "Could not replace old audio" }
                if (!staging.renameTo(dir)) {
                    if (backup.exists()) backup.renameTo(dir)
                    error("Could not publish updated audio")
                }
                backup.deleteRecursively()
                WatchStore.save(this, WatchRecap(id, map.getString("title").orEmpty(), map.getString("summary").orEmpty(),
                    map.getString("transcript").orEmpty(), map.getLong("endedAt"), map.getInt("minutes"), map.getString("error").orEmpty(),
                    map.getIntegerArrayList("partChunks")?.toList().orEmpty(), map.getLongArray("partTimes")?.toList().orEmpty()))
            }.onFailure { Log.w("RecapSync", "item $id failed", it) }
        }
    }
}
