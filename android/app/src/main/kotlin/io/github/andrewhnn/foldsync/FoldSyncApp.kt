package io.github.andrewhnn.foldsync

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import io.github.andrewhnn.foldsync.handoff.MacHandoffInbox
import io.github.andrewhnn.foldsync.notif.MacLive
import io.github.andrewhnn.foldsync.notif.QuietNotices
import io.github.andrewhnn.foldsync.watch.WatchBattery
import rikka.shizuku.Shizuku

class FoldSyncApp : Application() {
    override fun onCreate() {
        super.onCreate()
        val manager = getSystemService(NotificationManager::class.java)
        fun channel(id: String, name: String, importance: Int) = manager.createNotificationChannel(
            NotificationChannel(id, name, importance).apply {
                setShowBadge(false)
                setSound(null, null)
            },
        )
        channel(CHANNEL_SYNC, getString(R.string.channel_sync), NotificationManager.IMPORTANCE_MIN)
        channel(CHANNEL_CAST, "AirPlay", NotificationManager.IMPORTANCE_LOW)
        channel(CHANNEL_PODS, "AirPods", NotificationManager.IMPORTANCE_LOW)
        channel(MacHandoffInbox.CHANNEL, getString(R.string.mac_handoff_channel), NotificationManager.IMPORTANCE_LOW)
        channel(MacLive.CHANNEL, getString(R.string.mac_live_channel), NotificationManager.IMPORTANCE_LOW)
        Shizuku.addBinderReceivedListenerSticky { QuietNotices.apply(this) }
        // Every new process: a value from before may be old, or due again. Does nothing while switched off.
        WatchBattery.refresh(this)
    }

    companion object {
        const val CHANNEL_PODS = "pods"
        const val CHANNEL_SYNC = "sync"
        const val CHANNEL_CAST = "airplay"
    }
}
