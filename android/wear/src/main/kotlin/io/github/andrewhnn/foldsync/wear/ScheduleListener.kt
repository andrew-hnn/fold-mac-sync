package io.github.andrewhnn.foldsync.wear

import com.google.android.gms.wearable.DataEventBuffer
import com.google.android.gms.wearable.DataEvent
import com.google.android.gms.wearable.DataMapItem
import com.google.android.gms.wearable.WearableListenerService

/** The schedule (/recap/schedule) and the quiet-mode choice (/recap/quiet) are set on the Fold and synced as data items. */
class ScheduleListener : WearableListenerService() {
    override fun onDataChanged(events: DataEventBuffer) {
        events.filter { it.type == DataEvent.TYPE_CHANGED && it.dataItem.uri.path == RecapPaths.QUIET }.forEach {
            val map = DataMapItem.fromDataItem(it.dataItem).dataMap
            Scheduler.prefs(this).edit()
                .putBoolean(QuietModes.PREF_PAUSE, map.getBoolean("enabled", true))
                .putBoolean(QuietModes.PREF_DND, map.getBoolean("dnd", true))
                .putStringSet(QuietModes.PREF_IGNORE, map.getStringArray("ignore").orEmpty().toSet())
                .apply()
        }
        events.filter { it.type == DataEvent.TYPE_CHANGED && it.dataItem.uri.path == RecapPaths.SCHEDULE }.forEach {
            val map = DataMapItem.fromDataItem(it.dataItem).dataMap
            Scheduler.prefs(this).edit()
                .putInt("probeSec", map.getInt("probeSec", 10).coerceIn(3, 60))
                .putInt("gapSec", map.getInt("gapSec", 180).coerceIn(30, 1800))
                .apply()
            Scheduler.setSpec(this, map.getString("spec").orEmpty())
        }
    }
}
