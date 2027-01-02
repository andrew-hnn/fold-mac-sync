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
            NotificationChannel("airplay", "AirPlay", NotificationManager.IMPORTANCE_LOW).apply {
                setSound(null, null)
            },
        )
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL_PODS, "AirPods", NotificationManager.IMPORTANCE_LOW).apply {
                setShowBadge(false)
            },
        )
    }

    companion object {
        const val CHANNEL_PODS = "pods"
        const val CHANNEL_SYNC = "sync"
    }
}
