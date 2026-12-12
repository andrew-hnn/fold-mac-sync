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
            NotificationManager.IMPORTANCE_MIN, // silent and collapsed: the user wants no visible prompts
        ).apply {
            setShowBadge(false)
        }
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel("airplay", "AirPlay audio", NotificationManager.IMPORTANCE_LOW).apply {
                setSound(null, null)
            },
        )
    }

    companion object {
        const val CHANNEL_SYNC = "sync"
    }
}
