package io.github.andrewhnn.foldsync.wear

import android.annotation.SuppressLint
import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import com.google.android.gms.wearable.CapabilityClient
import com.google.android.gms.wearable.Wearable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.IOException
import java.time.LocalTime
import java.util.UUID

/**
 * Records the conversation in 60-second Ogg/Opus chunks (16 kHz mono, ~16 kbit/s, about 120 KB a minute),
 * sends each finished chunk to the Fold over the Data Layer and deletes it from the watch once sent.
 * Chunks the Fold can't take yet stay in filesDir/pending and go with the next send.
 */
class RecordService : Service() {
    enum class Phase { WAITING, PROBING, CONVERSATION, PAUSED, MANUAL }
    @Volatile private var phase = Phase.WAITING
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default + CoroutineExceptionHandler { _, error ->
        Log.e(TAG, "recording loop crashed", error)
        Scheduler.note(this, "error: loop crashed: ${error.javaClass.simpleName}")
        android.os.Handler(mainLooper).post {
            if (activeService === this && scheduled && loop?.isActive != true &&
                RecapSchedule.inside(Scheduler.windows(this), java.time.LocalDateTime.now())) start()
        }
    })
    private val sendLock = Mutex()
    private val snippets = ProbeSnippets()
    private var loop: Job? = null
    private var session = ""
    private var chunks = 0
    private var webRtcAvailable = true

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> if (!running) { scheduled = intent.getBooleanExtra(EXTRA_SCHEDULED, false); start() }
            ACTION_STOP -> stop(intent.getStringExtra(EXTRA_REASON) ?: "user")
            ACTION_WAKE -> {
                Scheduler.note(this, "probe alarm fired")
                if (loop?.isActive != true && RecapSchedule.inside(Scheduler.windows(this), java.time.LocalDateTime.now())) {
                    scheduled = true
                    start()
                }
                else if (loop?.isActive == true) {
                    if (!wakeLock.isHeld) wakeLock.acquire(CHUNK_MS * 3)
                    wake?.complete(Unit)
                } else stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    private fun start() {
        startForeground(1, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        wakeLock.acquire(if (scheduled) CHUNK_MS * 3 else MANUAL_MAX_MS + MANUAL_WAKE_MARGIN_MS)
        activeService = this
        Scheduler.prefs(this).edit().putLong("serviceStart", System.currentTimeMillis()).apply()
        Scheduler.note(this, if (scheduled) "scheduled service started" else "manual service started")
        session = UUID.randomUUID().toString()
        chunks = 0
        val began = SystemClock.elapsedRealtime()
        phase = if (scheduled) Phase.WAITING else Phase.MANUAL
        if (!scheduled) Scheduler.note(this, "manual recording since ${LocalTime.now().toString().take(5)}")
        loop = if (scheduled) scope.launch { adaptive() } else scope.launch {
            val reason = try {
                continuous(began)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "manual recording failed", e)
                "error"
            }
            if (reason != null) withContext(Dispatchers.Main) { stop(reason) }
        }
    }

    private fun nextFile() = File(File(filesDir, "pending").apply { mkdirs() }, "$session-${"%04d".format(chunks)}.ogg")

    private suspend fun continuous(began: Long): String? = speechProbe().use { detector ->
        withMicrophone { input ->
            val job = currentCoroutineContext()
            val pcm = ShortArray(SpeechProbe.FRAME_SAMPLES)
            var lastSpeech = began
            var reason: String? = null
            fun shouldStop(): Boolean {
                if (reason != null || !job.isActive) return true
                val now = SystemClock.elapsedRealtime()
                reason = when {
                    now - began >= MANUAL_MAX_MS -> "2 h limit"
                    now - lastSpeech >= MANUAL_SILENCE_MS -> "silence"
                    else -> null
                }
                return reason != null
            }
            while (!shouldStop()) {
                recordPcmChunk {
                    if (shouldStop()) return@recordPcmChunk null
                    readFrame(input, pcm)
                    if (detector.add(pcm, ongoing = true)?.speech == true) lastSpeech = SystemClock.elapsedRealtime()
                    pcm
                }
            }
            reason
        }
    }

    /**
     * Probes at the configured interval and records detected speech in 60 s chunks.
     * Stops recording after [SILENCE_MS] without speech or when the conversation reaches the cap.
     */
    private suspend fun adaptive() {
        val prefs = Scheduler.prefs(this)
        val probeMs = prefs.getInt("probeSec", 10).coerceIn(3, 60) * 1000L
        val gapMs = prefs.getInt("gapSec", 180) * 1000L
        while (currentCoroutineContext().isActive) {
            try {
                quietCheckedAt = 0L
                if (quietNow()) {
                    phase = Phase.PAUSED
                    Scheduler.note(this, "paused by $quietReason")
                } else {
                    phase = Phase.PROBING
                    speechProbe().use { listen(probeMs, it) }
                }
            } catch (e: CancellationException) {
                discardUnaccepted()
                throw e
            } catch (e: Exception) {
                discardUnaccepted()
                Log.w(TAG, "scheduled recording failed", e)
                Scheduler.note(this, "error: ${e.javaClass.simpleName}: ${e.message.orEmpty().take(60)}")
            } finally {
                if (phase != Phase.PAUSED) phase = Phase.WAITING
            }
            try { withWakeLockReleased { sleepUntilAlarm(gapMs) } }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { Scheduler.note(this, "gap alarm error: ${e.javaClass.simpleName}") }
        }
    }

    private fun speechProbe() = SpeechProbe(webRtcAvailable, ::onVadFailure)

    private fun onVadFailure(error: Throwable) {
        if (!webRtcAvailable) return
        webRtcAvailable = false
        Log.w(TAG, "WebRTC VAD failed, using the speech heuristic", error)
    }

    @SuppressLint("MissingPermission")
    private inline fun <T> withMicrophone(block: (AudioRecord) -> T): T {
        val min = AudioRecord.getMinBufferSize(SpeechProbe.SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT)
        check(min > 0) { "16 kHz mono PCM is unavailable" }
        val input = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, SpeechProbe.SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
            maxOf(min, SpeechProbe.FRAME_SAMPLES * Short.SIZE_BYTES * 8))
        try {
            check(input.state == AudioRecord.STATE_INITIALIZED) { "Microphone initialization failed" }
            input.startRecording()
            check(input.recordingState == AudioRecord.RECORDSTATE_RECORDING) { "Microphone did not start" }
            return block(input)
        } finally {
            try {
                if (input.recordingState == AudioRecord.RECORDSTATE_RECORDING) input.stop()
            } finally {
                input.release()
            }
        }
    }

    private suspend fun listen(probeMs: Long, detector: SpeechProbe) {
        withMicrophone { input ->
            val pcm = ShortArray(SpeechProbe.FRAME_SAMPLES)
            var result = SpeechProbe.Result(false, 0, 0, 0)
            var speech: SpeechProbe.Result? = null
            val job = currentCoroutineContext()
            repeat((probeMs / SpeechProbe.FRAME_MS).toInt()) {
                if (!job.isActive || quietNow()) return
                readFrame(input, pcm)
                detector.add(pcm, capture = true)?.let {
                    result = it
                    if (it.speech) speech = it
                    saveSnippet(it, detector.snapshotPcm())
                }
            }
            if (!job.isActive || quietNow()) return
            val detected = speech
            if (detected == null) {
                Log.i(TAG, "probe: quiet (${result.speechFrames}/${result.frames} voiced)")
                Scheduler.probe(this, "no speech (${result.frameStatus()})")
                return
            }

            session = UUID.randomUUID().toString()
            chunks = 0
            val conversationId = session
            val turns = TurnTaking()
            val began = SystemClock.elapsedRealtime()
            var lastSpeech = began
            fun shouldStop(): Boolean {
                val now = SystemClock.elapsedRealtime()
                return !job.isActive || quietNow() || now - lastSpeech >= SILENCE_MS ||
                    now - began >= MAX_CONVERSATION_MS
            }
            Scheduler.probe(this, "speech (${detected.frameStatus()})")
            phase = Phase.CONVERSATION
            Scheduler.note(this, "recording a conversation")
            while (!shouldStop()) {
                recordPcmChunk(publish = false) {
                    if (shouldStop()) return@recordPcmChunk null
                    readFrame(input, pcm)
                    detector.add(pcm, ongoing = true)?.let {
                        if (it.speech) lastSpeech = SystemClock.elapsedRealtime()
                        turns.add(it.speech, it.level)
                    }
                    pcm
                }
                if (!turns.accepted && SystemClock.elapsedRealtime() - began >= 2 * 60_000L) break
            }
            val count = chunks
            chunks = 0
            if (turns.accepted && count > 0) {
                Scheduler.note(this, "kept two-sided conversation ($count chunks)")
                scope.launch { flush(conversationId); sendEnd(conversationId, count) }
            } else {
                File(filesDir, "pending").listFiles().orEmpty().filter { it.name.startsWith("$conversationId-") }.forEach { it.delete() }
                Scheduler.note(this, "dropped one-sided or unclear conversation")
            }
        }
    }

    private fun SpeechProbe.Result.frameStatus() = "$speechFrames/$frames frames, RMS $level"

    private fun discardUnaccepted() {
        if (chunks == 0) return
        val id = session
        File(filesDir, "pending").listFiles().orEmpty().filter { it.name.startsWith("$id-") }.forEach { it.delete() }
        chunks = 0
    }

    private fun saveSnippet(result: SpeechProbe.Result, pcm: ShortArray) {
        val capturedAt = System.currentTimeMillis()
        scope.launch(Dispatchers.IO) {
            try {
                val file = snippets.save(File(filesDir, "snippets"), capturedAt, result, pcm)
                val node = phoneNode()
                if (node == null) {
                    Log.w(TAG, "phone not reachable; snippet ${file.name} kept on watch")
                    return@launch
                }
                val client = Wearable.getChannelClient(this@RecordService)
                val channel = client.openChannel(node, RecapPaths.SNIPPET_PREFIX + file.name).await()
                try {
                    client.getOutputStream(channel).await().use { out ->
                        file.inputStream().use { it.copyTo(out) }
                    }
                } finally {
                    client.close(channel).await()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "probe snippet save or send failed", e)
            }
        }
    }

    private fun readFrame(input: AudioRecord, pcm: ShortArray) {
        var offset = 0
        while (offset < pcm.size) {
            val read = input.read(pcm, offset, pcm.size - offset)
            if (read <= 0) throw IOException("Microphone read failed ($read)")
            offset += read
        }
    }

    private fun recordPcmChunk(publish: Boolean = true, nextFrame: () -> ShortArray?) {
        val file = nextFile()
        val staging = File(filesDir, ".recording-$session.ogg")
        val start = SystemClock.elapsedRealtime()
        var kept = false
        try {
            val finished = OpusChunk(staging).use { chunk ->
                repeat((CHUNK_MS / SpeechProbe.FRAME_MS).toInt()) {
                    val pcm = nextFrame() ?: return@use chunk.finish()
                    chunk.write(pcm)
                }
                chunk.finish()
            }
            if (finished) {
                if (!staging.renameTo(file)) throw IOException("Could not publish ${file.name}")
                kept = true
                chunks++
                if (publish) scope.launch { flush() }
            }
        } finally {
            staging.delete()
            Scheduler.addMic(this, SystemClock.elapsedRealtime() - start, kept)
        }
    }

    private var quietCheckedAt = 0L
    private var quietReason: String? = null

    /** Whether a quiet mode (Sleep, Theater, Do Not Disturb) is on; re-read at most every 2 s. */
    private fun quietNow(): Boolean {
        val now = SystemClock.elapsedRealtime()
        if (now - quietCheckedAt > 2_000) { quietReason = QuietModes.active(this); quietCheckedAt = now }
        return quietReason != null
    }

    @Volatile private var wake: CompletableDeferred<Unit>? = null

    /** Waits [ms] with the CPU allowed to sleep: an exact allow-while-idle alarm wakes the watch for the next probe. */
    private suspend fun sleepUntilAlarm(ms: Long) {
        val d = CompletableDeferred<Unit>().also { wake = it }
        val pi = PendingIntent.getService(this, 3, Intent(this, RecordService::class.java).setAction(ACTION_WAKE), PendingIntent.FLAG_IMMUTABLE)
        val am = getSystemService(AlarmManager::class.java)
        Scheduler.arm(am, System.currentTimeMillis() + ms, pi)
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

    private fun stop(reason: String? = null) {
        val job = loop
        if (job == null) {
            if (!running) stopSelf()
            return
        }
        loop = null
        val status = "recording stopped: ${reason ?: "user"}"
        Scheduler.note(this, status)
        Log.i(TAG, status)
        scope.launch {
            job.cancel()
            job.join()
            flush()
            if (chunks > 0) sendEnd(session, chunks) // a quiet window makes no recap
            activeService = null
            if (wakeLock.isHeld) wakeLock.release()
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    /** Sends every pending chunk, oldest first. A chunk is deleted only after its stream closed cleanly. */
    private suspend fun flush(onlySession: String? = null) = sendLock.withLock {
        val node = phoneNode() ?: return@withLock
        val channels = Wearable.getChannelClient(this)
        val files = File(filesDir, "pending").listFiles().orEmpty()
            .filter { onlySession == null || it.name.startsWith("$onlySession-") }.sortedBy { it.name }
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
            .setContentTitle(if (scheduled) "Automatic listening is on" else "Manual recap recording")
            .setContentText(if (scheduled) "Mic opens for brief checks and conversations" else "Recording until stopped")
            .setContentIntent(open)
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null, getString(R.string.stop), stop).build())
            .build()
    }

    override fun onDestroy() {
        if (activeService === this) activeService = null
        if (wakeLock.isHeld) wakeLock.release()
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        const val ACTION_START = "start"
        const val ACTION_STOP = "stop"
        const val EXTRA_REASON = "reason"
        private const val ACTION_WAKE = "wake"
        const val EXTRA_SCHEDULED = "scheduled"
        /** Started by the schedule (stops at the window's end) rather than by hand. */
        @Volatile var scheduled = false
        private const val CHUNK_MS = 60_000L
        private const val MANUAL_SILENCE_MS = 10 * 60_000L
        private const val MANUAL_MAX_MS = 2 * 60 * 60_000L
        private const val MANUAL_WAKE_MARGIN_MS = 60_000L
        /** A conversation ends after this long without speech. */
        private const val SILENCE_MS = 60_000L
        /** Longest single conversation before a forced pause and a fresh probe. */
        private const val MAX_CONVERSATION_MS = 30 * 60_000L
        private const val TAG = "RecapRecord"
        @Volatile private var activeService: RecordService? = null
        val running: Boolean get() = activeService?.loop?.isActive == true
        val currentPhase: Phase? get() = activeService?.takeIf { it.loop?.isActive == true }?.phase
    }
}
