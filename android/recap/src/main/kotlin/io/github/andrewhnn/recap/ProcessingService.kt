package io.github.andrewhnn.recap

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicInteger

/**
 * Foreground service (type mediaProcessing) that keeps the process alive while pending recaps are summarised, so
 * it finishes with the screen off. Started by [SummaryJob] when the phone charges, or by "Summarise now", which
 * Android allows because Recap is exempt from battery optimisation (see [Background]).
 */
class ProcessingService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val jobs = AtomicInteger()

    override fun onBind(intent: Intent?) = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("processing", "Summarising", NotificationManager.IMPORTANCE_LOW))
        startForeground(1, Notification.Builder(this, "processing")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("Summarising your recaps…")
            .setOngoing(true)
            .build(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING)
        val ids = intent?.getStringArrayListExtra(EXTRA_IDS).orEmpty().toSet()
        val force = intent?.getBooleanExtra(EXTRA_FORCE, false) ?: false
        Log.i(TAG, "summarising ${if (ids.isEmpty()) "all pending" else ids} (force=$force)")
        jobs.incrementAndGet()
        scope.launch {
            try { RecapProcessor.run(this@ProcessingService, ids, force).join() }
            finally { if (jobs.decrementAndGet() == 0) stop() }
        }
        return START_NOT_STICKY
    }

    private fun stop(): Int {
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
        return START_NOT_STICKY
    }

    /** mediaProcessing services get 6 hours; a recap never needs that long. */
    override fun onTimeout(startId: Int, fgsType: Int) { Log.w(TAG, "timed out"); stop() }

    companion object {
        private const val TAG = "RecapProcessing"
        const val EXTRA_IDS = "ids"
        const val EXTRA_FORCE = "force"
    }
}
