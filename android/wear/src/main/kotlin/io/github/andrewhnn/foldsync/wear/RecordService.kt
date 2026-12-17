package io.github.andrewhnn.foldsync.wear

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.MediaRecorder
import android.os.IBinder
import android.util.Log
import com.google.android.gms.wearable.CapabilityClient
import com.google.android.gms.wearable.Wearable
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.tasks.await
import java.io.File
import java.util.UUID

/**
 * Records the conversation in 60-second Ogg/Opus chunks (16 kHz mono, ~16 kbit/s, about 120 KB a minute),
 * sends each finished chunk to the Fold over the Data Layer and deletes it from the watch once sent.
 * Chunks the Fold can't take yet stay in filesDir/pending and go with the next send.
 */
class RecordService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val sendLock = Mutex()
    private var loop: Job? = null
    private var session = ""
    private var chunks = 0

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> if (!running) { scheduled = intent.getBooleanExtra(EXTRA_SCHEDULED, false); start() }
            ACTION_STOP -> stop()
        }
        return START_NOT_STICKY
    }

    private fun start() {
        startForeground(1, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        running = true
        session = UUID.randomUUID().toString()
        chunks = 0
        val pending = File(filesDir, "pending").apply { mkdirs() }
        loop = scope.launch {
            while (isActive) {
                val file = File(pending, "$session-${"%04d".format(chunks)}.ogg")
                val recorder = recorder(file)
                try {
                    var elapsed = 0L
                    while (isActive && elapsed < CHUNK_MS) { delay(500); elapsed += 500 }
                } finally {
                    runCatching { recorder.stop() }.onFailure { file.delete() }
                    recorder.release()
                    if (file.exists()) chunks++
                    scope.launch { flush() }
                }
            }
        }
    }

    private fun stop() {
        val job = loop ?: run { stopSelf(); return }
        loop = null
        scope.launch {
            job.cancel()
            job.join()
            flush()
            sendEnd(session, chunks)
            running = false
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    private fun recorder(file: File) = MediaRecorder(this).apply {
        setAudioSource(MediaRecorder.AudioSource.VOICE_RECOGNITION)
        setOutputFormat(MediaRecorder.OutputFormat.OGG)
        setAudioEncoder(MediaRecorder.AudioEncoder.OPUS)
        setAudioChannels(1)
        setAudioSamplingRate(16_000)
        setAudioEncodingBitRate(16_000)
        setOutputFile(file)
        prepare()
        start()
    }

    /** Sends every pending chunk, oldest first. A chunk is deleted only after its stream closed cleanly. */
    private suspend fun flush() = sendLock.withLock {
        val node = phoneNode() ?: return@withLock
        val channels = Wearable.getChannelClient(this)
        val files = File(filesDir, "pending").listFiles().orEmpty().sortedBy { it.name }
        for (f in files) {
            val (sid, index) = f.nameWithoutExtension.split("-").let { it.dropLast(1).joinToString("-") to it.last() }
            try {
                val ch = channels.openChannel(node, "${RecapPaths.AUDIO}/$sid/$index").await()
                channels.getOutputStream(ch).await().use { out -> f.inputStream().use { it.copyTo(out) } }
                channels.close(ch).await()
                f.delete()
            } catch (e: Exception) {
                Log.w(TAG, "send ${f.name} failed, will retry", e)
                return@withLock
            }
        }
    }

    private suspend fun sendEnd(sid: String, count: Int) {
        val node = phoneNode() ?: run { Log.w(TAG, "phone not reachable; end of $sid not sent"); return }
        runCatching {
            Wearable.getMessageClient(this).sendMessage(node, "${RecapPaths.END}/$sid", count.toString().toByteArray()).await()
        }.onFailure { Log.w(TAG, "end message failed", it) }
    }

    private suspend fun phoneNode(): String? = runCatching {
        Wearable.getCapabilityClient(this)
            .getCapability(RecapPaths.PHONE_CAPABILITY, CapabilityClient.FILTER_REACHABLE).await()
            .nodes.firstOrNull { it.isNearby }?.id
    }.getOrNull()

    private fun notification(): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("rec", getString(R.string.notif_channel), NotificationManager.IMPORTANCE_LOW))
        val stop = PendingIntent.getService(this, 0, Intent(this, RecordService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE)
        val open = PendingIntent.getActivity(this, 0, Intent(this, RecapActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, "rec")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle(getString(R.string.notif_title))
            .setContentIntent(open)
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null, getString(R.string.stop), stop).build())
            .build()
    }

    override fun onDestroy() {
        running = false
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        const val ACTION_START = "start"
        const val ACTION_STOP = "stop"
        const val EXTRA_SCHEDULED = "scheduled"
        /** Started by the schedule (stops at the window's end) rather than by hand. */
        @Volatile var scheduled = false
        private const val CHUNK_MS = 60_000L
        private const val TAG = "RecapRecord"
        @Volatile var running = false
    }
}
