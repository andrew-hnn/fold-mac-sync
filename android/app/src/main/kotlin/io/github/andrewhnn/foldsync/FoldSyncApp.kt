package io.github.andrewhnn.foldsync

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager

class FoldSyncApp : Application() {
    override fun onCreate() {
        super.onCreate()
        val channel = NotificationChannel(
            CHANNEL_SYNC,
            getString(R.string.channel_sync),
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            setShowBadge(false)
        }
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    companion object {
        const val CHANNEL_SYNC = "sync"
    }
}
