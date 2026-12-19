package io.github.andrewhnn.recap

import android.app.*
import android.content.Intent
import android.content.pm.ServiceInfo
import android.util.Log
import kotlinx.coroutines.*

class SpeechDownloadService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var task: Job? = null

    override fun onBind(intent: Intent?) = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (task?.isActive == true) return START_NOT_STICKY
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "Speech model", NotificationManager.IMPORTANCE_LOW))
        val notification = Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("Downloading Whisper").setOnlyAlertOnce(true).setOngoing(true)
        startForeground(ID, notification.build(), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        task = scope.launch {
            try {
                Speech.store(this@SpeechDownloadService, intent?.getStringExtra(Speech.VARIANT)).download {
                    manager.notify(ID, notification.setProgress(100, it, false).build())
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(CHANNEL, "Download failed", e)
            } finally {
                stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) { stopSelf() }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL = "WhisperDownload"
        private const val ID = 7241
    }
}
