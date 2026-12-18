package io.github.andrewhnn.foldsync.wear

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.MediaRecorder
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import com.google.android.gms.wearable.CapabilityClient
import com.google.android.gms.wearable.Wearable
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeoutOrNull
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
            ACTION_WAKE -> { if (!wakeLock.isHeld) wakeLock.acquire(CHUNK_MS * 3); wake?.complete(Unit) }
        }
        return START_NOT_STICKY
    }

    private fun start() {
        startForeground(1, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        wakeLock.acquire(CHUNK_MS * 3)
        running = true
        session = UUID.randomUUID().toString()
        chunks = 0
        loop = scope.launch { if (scheduled) adaptive() else continuous() }
    }

    private fun nextFile() = File(File(filesDir, "pending").apply { mkdirs() }, "$session-${"%04d".format(chunks)}.ogg")

    /** Manual session: the user said a conversation is happening, so record it all in 60 s chunks. */
    private suspend fun continuous() {
        while (currentCoroutineContext().isActive) recordChunk { _, _ -> false }
    }

    /**
     * Scheduled window: mostly off. Every [gapMs] it listens for [probeMs]; if that sounds like speech it keeps
     * recording in 60 s chunks until there has been [SILENCE_MS] without speech, then goes quiet again.
     * The service (and its mic access) stays up for the whole window; only the recorder is switched on and off.
     */
    private suspend fun adaptive() {
        val prefs = Scheduler.prefs(this)
        val probeMs = prefs.getInt("probeSec", 10) * 1000L
        val gapMs = prefs.getInt("gapSec", 180) * 1000L
        while (currentCoroutineContext().isActive) {
            quietCheckedAt = 0L
            if (quietNow()) {
                Log.i(TAG, "paused: ${quietReason} is on; next check in ${gapMs / 1000} s")
                Scheduler.note(this, "paused by $quietReason")
                withWakeLockReleased { sleepUntilAlarm(gapMs) }
                continue
            }
            var voiced = 0
            var polls = 0
            val amps = ArrayList<Int>()
            // Adaptive threshold: speech must stand out from the room's own noise floor (learnt from quiet probes).
            val floor = prefs.getInt("floor", 0)
            val thr = maxOf(SPEECH_AMP, floor * 3)
            var decided: Boolean? = null
            // The probe is the start of a chunk: if it's speech, this file becomes the first minute of the conversation.
            val talking = recordChunk(keepIf = { !quietNow() && (decided ?: (voiced * 100 >= polls * SPEECH_PERCENT)) }) { amp, t ->
                if (decided == null) {
                    polls++; amps += amp
                    if (amp > thr) voiced++
                    // Speech has pauses between words; a steady hum or fan is loud in nearly every poll.
                    if (t >= probeMs) decided = voiced * 100 >= polls * SPEECH_PERCENT && voiced * 100 <= polls * 90
                }
                decided == false || quietNow() // stop early: nobody talking, or a quiet mode just came on
            }
            if (talking) {
                var lastSpeech = System.currentTimeMillis()
                val began = lastSpeech
                val recent = ArrayDeque<Boolean>()
                Scheduler.note(this, "recording a conversation")
                // Speech = at least 3 loud polls in the last 3 s. A lone bang, a TV or a fan hum can't keep it going; the cap stops any runaway.
                while (currentCoroutineContext().isActive && System.currentTimeMillis() - lastSpeech < SILENCE_MS && !quietNow() &&
                    System.currentTimeMillis() - began < MAX_CONVERSATION_MS) {
                    recordChunk { amp, _ ->
                        val now = System.currentTimeMillis()
                        recent.addLast(amp > thr); if (recent.size > 30) recent.removeFirst()
                        if (recent.count { it } >= 3) lastSpeech = now
                        now - lastSpeech >= SILENCE_MS || quietNow() || now - began >= MAX_CONVERSATION_MS
                    }
                }
                if (quietNow()) Log.i(TAG, "stopped: ${quietReason} came on")
            }
            if (!talking && amps.isNotEmpty()) prefs.edit().putInt("floor", ((floor * 7 + amps.sorted()[amps.size / 2] * 3) / 10).coerceAtMost(6000)).apply()
            Log.i(TAG, "probe: ${if (talking) "conversation ended" else "quiet ($voiced/$polls voiced)"}; next check in ${gapMs / 1000} s")
            Scheduler.note(this, if (talking) "recorded a conversation" else "listened, no speech ($voiced/$polls loud, bar $thr)")
            withWakeLockReleased { sleepUntilAlarm(gapMs) }
        }
    }

    private var quietCheckedAt = 0L
    private var quietReason: String? = null

    /** Whether a quiet mode (Sleep, Theater, Do Not Disturb) is on; re-read at most every 2 s. */
    private fun quietNow(): Boolean {
        val now = android.os.SystemClock.elapsedRealtime()
        if (now - quietCheckedAt > 2_000) { quietReason = QuietModes.active(this); quietCheckedAt = now }
        return quietReason != null
    }

    /**
     * Records one chunk of up to [CHUNK_MS], polling the level every 100 ms. [stopEarly] gets the peak since the
     * last poll and the elapsed ms. Returns whether the chunk was kept ([keepIf], default keep).
     */
    private suspend fun recordChunk(keepIf: () -> Boolean = { true }, stopEarly: (Int, Long) -> Boolean): Boolean {
        val file = nextFile()
        val recorder = recorder(file)
        val t0 = System.currentTimeMillis()
        var keep = false
        try {
            recorder.maxAmplitude // reset the peak
            while (currentCoroutineContext().isActive) {
                delay(100)
                val t = System.currentTimeMillis() - t0
                if (t >= CHUNK_MS || stopEarly(recorder.maxAmplitude, t)) break
            }
        } finally {
            keep = keepIf()
            Scheduler.addMic(this@RecordService, System.currentTimeMillis() - t0, keep)
            runCatching { recorder.stop() }.onFailure { file.delete() }
            recorder.release()
            if (!keep) file.delete()
            if (file.exists()) { chunks++; scope.launch { flush() } }
        }
        return keep
    }

    @Volatile private var wake: CompletableDeferred<Unit>? = null

    /** Waits [ms] with the CPU allowed to sleep: an exact allow-while-idle alarm wakes the watch for the next probe. */
    private suspend fun sleepUntilAlarm(ms: Long) {
        val d = CompletableDeferred<Unit>().also { wake = it }
        val pi = PendingIntent.getService(this, 3, Intent(this, RecordService::class.java).setAction(ACTION_WAKE), PendingIntent.FLAG_IMMUTABLE)
        val am = getSystemService(AlarmManager::class.java)
        am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, System.currentTimeMillis() + ms, pi)
        try { withTimeoutOrNull(ms + 5_000) { d.await() } } finally { am.cancel(pi); wake = null }
    }

    /** Holds a partial wake lock while recording so chunk timing holds with the screen off; lets the CPU sleep in gaps. */
    private val wakeLock by lazy {
        // Not reference-counted: acquire() twice and release() once used to leave it held, so the CPU never slept between probes.
        getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "foldsync:recap").apply { setReferenceCounted(false) }
    }
    private suspend fun withWakeLockReleased(block: suspend () -> Unit) {
        if (wakeLock.isHeld) wakeLock.release()
        try { block() } finally { wakeLock.acquire(CHUNK_MS * 3) }
    }

    private fun stop() {
        val job = loop ?: run { stopSelf(); return }
        loop = null
        scope.launch {
            job.cancel()
            job.join()
            flush()
            if (chunks > 0) sendEnd(session, chunks) // a quiet window makes no recap
            running = false
            if (wakeLock.isHeld) wakeLock.release()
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
        if (wakeLock.isHeld) wakeLock.release()
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        const val ACTION_START = "start"
        const val ACTION_STOP = "stop"
        private const val ACTION_WAKE = "wake"
        const val EXTRA_SCHEDULED = "scheduled"
        /** Started by the schedule (stops at the window's end) rather than by hand. */
        @Volatile var scheduled = false
        private const val CHUNK_MS = 60_000L
        /** MediaRecorder peak (0..32767) that counts as speech near the wrist; tune from the probe logs. */
        private const val SPEECH_AMP = 1500
        /** Share of 100 ms polls above [SPEECH_AMP] for a probe to count as a conversation. */
        private const val SPEECH_PERCENT = 15
        /** A conversation ends after this long without speech. */
        private const val SILENCE_MS = 60_000L
        /** Longest single conversation before a forced pause and a fresh probe. */
        private const val MAX_CONVERSATION_MS = 30 * 60_000L
        private const val TAG = "RecapRecord"
        @Volatile var running = false
    }
}
