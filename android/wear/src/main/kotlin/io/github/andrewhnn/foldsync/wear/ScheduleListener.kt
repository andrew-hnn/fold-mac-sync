package io.github.andrewhnn.foldsync.wear

import com.google.android.gms.wearable.DataEventBuffer
import com.google.android.gms.wearable.DataEvent
import com.google.android.gms.wearable.DataMapItem
import com.google.android.gms.wearable.WearableListenerService

/** The schedule is set on the Fold (Recaps screen) and synced as the data item /recap/schedule. */
class ScheduleListener : WearableListenerService() {
    override fun onDataChanged(events: DataEventBuffer) {
        events.filter { it.type == DataEvent.TYPE_CHANGED && it.dataItem.uri.path == RecapPaths.SCHEDULE }.forEach {
            Scheduler.setSpec(this, DataMapItem.fromDataItem(it.dataItem).dataMap.getString("spec").orEmpty())
        }
    }
}
