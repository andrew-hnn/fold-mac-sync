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
 * Foreground service (type mediaProcessing) that keeps the process alive while a recap is transcribed and
 * summarised, so it finishes with the screen off. Started from the Data Layer listener when the watch ends a
 * session, which Android allows because Recap is exempt from battery optimisation (see [Background]).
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
            .setContentTitle("Summarising your recap…")
            .setOngoing(true)
            .build(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING)
        val session = intent?.getStringExtra("session") ?: return stop()
        val chunks = intent.getIntExtra("chunks", 0)
        Log.i(TAG, "processing $session (foreground=${Background.inForeground()})")
        jobs.incrementAndGet()
        scope.launch {
            try { RecapProcessor.run(this@ProcessingService, session, chunks).join() }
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

    companion object { private const val TAG = "RecapProcessing" }
}
