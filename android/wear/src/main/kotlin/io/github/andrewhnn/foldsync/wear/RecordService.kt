package io.github.andrewhnn.foldsync.wear

import android.annotation.SuppressLint
import android.app.ForegroundServiceStartNotAllowedException
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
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
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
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
import kotlin.coroutines.CoroutineContext

/**
 * Records the conversation in 60-second Ogg/Opus chunks (16 kHz mono, ~16 kbit/s, about 120 KB a minute),
 * sends each finished chunk to the Fold over the Data Layer and deletes it from the watch once sent.
 * Chunks the Fold can't take yet stay in filesDir/pending and go with the next send.
 */
class RecordService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default + CoroutineExceptionHandler(::onLoopFailure))

    private val sendLock = Mutex()
    private val snippets = ProbeSnippets()
    @Volatile private var loop: Job? = null
    @Volatile private var scheduledRun = false
    @Volatile private var stopping = false
    @Volatile private var destroyed = false
    private var session = ""
    private var chunks = 0
    private var webRtcAvailable = true

    private fun onLoopFailure(context: CoroutineContext, error: Throwable) {
        reportError("uncaught recording error", error)
        scope.launch(Dispatchers.Main) {
            if (context[Job] === loop && !stopping) recoverLoop()
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        instance = this
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> if (!running && !stopping) {
                start(intent.getBooleanExtra(EXTRA_SCHEDULED, false), startId)
            }
            ACTION_STOP -> stop(intent.getStringExtra(EXTRA_STOP_REASON) ?: "requested")
            ACTION_WAKE -> {
                if (running) {
                    signalWake()
                } else {
                    wakeDeadService(startId)
                }
            }
        }
        return START_NOT_STICKY
    }

    private fun wakeDeadService(startId: Int) {
        Log.w(TAG, "alarm woke a dead service")
        EventLog.add(this, "alarm woke a dead service")
        if (stopping) return
        if (!Scheduler.insideWindow(this) || LoopRestarts.cooldown(this) > 0) {
            stopSelfResult(startId)
            return
        }
        start(true, startId, useShizukuOnFailure = true)
    }

    private fun start(scheduled: Boolean, startId: Int, useShizukuOnFailure: Boolean = false) {
        try {
            startForeground(1, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        } catch (e: ForegroundServiceStartNotAllowedException) {
            startFailed(e, scheduled, startId, useShizukuOnFailure)
            return
        } catch (e: SecurityException) {
            startFailed(e, scheduled, startId, useShizukuOnFailure)
            return
        }
        scheduledRun = scheduled
        if (loop == null || session.isEmpty() || !scheduled) {
            session = UUID.randomUUID().toString()
            chunks = 0
        }
        EventLog.add(this, "service start (${if (scheduled) "scheduled" else "manual"})")
        if (scheduled) {
            Scheduler.note(this, "window started")
            Scheduler.armProbe(this, Scheduler.gapMs(this))
        } else {
            Scheduler.note(this, "manual recording since ${LocalTime.now().toString().take(5)}")
        }
        launchLoop()
    }

    private fun startFailed(error: Exception, scheduled: Boolean, startId: Int, fallback: Boolean) {
        reportError("service start failed (Shizuku ${ShizukuStarter.state()})", error)
        if (scheduled && Scheduler.insideWindow(this)) Scheduler.armProbe(this, Scheduler.gapMs(this))
        if (fallback) {
            scope.launch {
                val started = Scheduler.start(applicationContext)
                if (!started) withContext(Dispatchers.Main) { stopSelfResult(startId) }
            }
        } else {
            stopSelfResult(startId)
        }
    }

    private fun launchLoop(backoff: Long = 0) {
        val job = scope.launch(start = CoroutineStart.LAZY) {
            if (scheduledRun) {
                try {
                    if (backoff > 0) {
                        sleepUntilAlarm(backoff)
                        EventLog.add(this@RecordService, "loop restart after ${backoff / 1000} s")
                    }
                    adaptive()
                } finally {
                    releaseWakeLock()
                }
            } else {
                val reason = try {
                    val began = SystemClock.elapsedRealtime()
                    acquireWakeLock(MANUAL_MAX_MS + MANUAL_WAKE_MARGIN_MS)
                    continuous(began)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    reportError("manual recording failed", e)
                    "error"
                } finally {
                    releaseWakeLock()
                }
                if (reason != null) withContext(Dispatchers.Main) { stop(reason) }
            }
        }
        loop = job
        job.start()
    }

    private fun recoverLoop() {
        if (!scheduledRun || !Scheduler.insideWindow(this)) {
            stop("loop failed")
            return
        }
        val backoff = LoopRestarts.reserve(this)
        if (backoff == null) {
            EventLog.add(this, "loop restart limit reached")
            Scheduler.note(this, "loop restart limit reached")
            stop("loop restart limit reached", keepProbeAlarm = true)
            Scheduler.reschedule(this)
            Scheduler.armProbe(this, maxOf(ALARM_GRACE_MS, LoopRestarts.cooldown(this)))
            return
        }
        launchLoop(backoff)
    }

    private fun reportError(message: String, error: Throwable) {
        Log.w(TAG, message, error)
        Scheduler.note(this, message)
        EventLog.add(this, "error: $message (${error.javaClass.simpleName})")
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
                    if (detector.add(pcm)?.speech == true) lastSpeech = SystemClock.elapsedRealtime()
                    pcm
                }
            }
            reason
        }
    }

    private suspend fun adaptive() {
        while (currentCoroutineContext().isActive) {
            var gapMs = Scheduler.DEFAULT_GAP_MS
            try {
                if (!Scheduler.insideWindow(this)) {
                    withContext(Dispatchers.Main) { stop("window ended") }
                    return
                }
                val probeMs = Scheduler.prefs(this).getInt("probeSec", 8).coerceIn(3, 60) * 1000L
                gapMs = Scheduler.gapMs(this)
                try {
                    Scheduler.armProbe(this, probeMs + gapMs + ALARM_GRACE_MS)
                    acquireWakeLock(CHUNK_MS * 3)
                    pauseCheckedAt = null
                    if (!pausedNow()) speechProbe().use { listen(probeMs, gapMs, it) }
                    else if (!callPaused) Scheduler.note(this, "paused by $quietReason")
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    reportError("scheduled recording failed", e)
                } finally {
                    releaseWakeLock()
                }
                currentCoroutineContext().ensureActive()
                if (chunks > 0) {
                    Scheduler.armProbe(this, DELIVERY_TIMEOUT_MS + gapMs + ALARM_GRACE_MS)
                    withTimeoutOrNull(DELIVERY_TIMEOUT_MS) {
                        flush()
                        sendEnd(session, chunks)
                    } ?: EventLog.add(this, "error: capture delivery timed out")
                    session = UUID.randomUUID().toString()
                    chunks = 0
                }
                sleepUntilAlarm(gapMs)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                reportError("scheduled cycle failed", e)
                try {
                    sleepUntilAlarm(gapMs)
                } catch (retry: CancellationException) {
                    throw retry
                } catch (retry: Exception) {
                    reportError("scheduled cycle could not re-arm", retry)
                    delay(gapMs)
                }
            }
        }
    }

    private fun speechProbe() = SpeechProbe(webRtcAvailable, ::onVadFailure)

    private fun onVadFailure(error: Throwable) {
        if (!webRtcAvailable) return
        webRtcAvailable = false
        reportError("WebRTC VAD failed, using the speech heuristic", error)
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

    private suspend fun listen(probeMs: Long, gapMs: Long, detector: SpeechProbe) {
        withMicrophone { input ->
            Scheduler.prefs(this).edit().putLong("lastProbe", System.currentTimeMillis()).apply()
            val pcm = ShortArray(SpeechProbe.FRAME_SAMPLES)
            var result = SpeechProbe.Result(false, 0, 0, 0)
            var speech: SpeechProbe.Result? = null
            val job = currentCoroutineContext()
            val captureDiagnostics = Scheduler.diagnosticsEnabled(this)
            val probeStarted = SystemClock.elapsedRealtime()
            try {
                repeat((probeMs / SpeechProbe.FRAME_MS).toInt()) {
                    if (!job.isActive) return
                    if (pausedNow()) {
                        EventLog.add(this, "probe interrupted")
                        return
                    }
                    readFrame(input, pcm)
                    detector.add(pcm, capture = captureDiagnostics)?.let {
                        if (!result.rejectedMusic || it.rejectedMusic) result = it
                        if (it.speech) speech = it
                        if (captureDiagnostics && Scheduler.diagnosticsEnabled(this)) {
                            saveSnippet(it, detector.snapshotPcm())
                        }
                    }
                }
            } finally {
                Scheduler.addProbeMic(this, SystemClock.elapsedRealtime() - probeStarted)
            }
            if (!job.isActive) return
            if (pausedNow()) {
                EventLog.add(this, "probe interrupted")
                return
            }
            val detected = speech
            if (detected == null) {
                val decision = if (result.rejectedMusic) "rejected: music-like" else "no speech"
                val status = "$decision (${result.frameStatus()})"
                Log.i(TAG, "probe: $status")
                EventLog.add(this, "probe: $status")
                Scheduler.note(this, "listened, $status")
                return
            }

            val began = SystemClock.elapsedRealtime()
            var lastSpeech = began
            var confirmed = false
            fun shouldStop(): Boolean {
                val now = SystemClock.elapsedRealtime()
                return !job.isActive || pausedNow() ||
                    (!confirmed && now - began >= CONFIRMATION_MS) ||
                    (confirmed && now - lastSpeech >= SILENCE_MS) ||
                    now - began >= MAX_CONVERSATION_MS
            }
            EventLog.add(this, "probe: speech (${detected.frameStatus()})")
            Scheduler.note(this, "recording a conversation (${detected.frameStatus()})")
            while (!shouldStop()) {
                Scheduler.armProbe(this, CHUNK_MS + gapMs + ALARM_GRACE_MS)
                recordPcmChunk(publish = { confirmed }) {
                    if (shouldStop()) return@recordPcmChunk null
                    readFrame(input, pcm)
                    if (detector.add(pcm)?.speech == true) {
                        val now = SystemClock.elapsedRealtime()
                        if (now - began >= CONFIRMATION_DELAY_MS) confirmed = true
                        lastSpeech = now
                    }
                    pcm
                }
            }
            if (!confirmed) {
                File(filesDir, "pending").listFiles().orEmpty()
                    .filter { it.name.startsWith("$session-") }.forEach { it.delete() }
                chunks = 0
                EventLog.add(this, "capture discarded: speech not confirmed")
                return
            }
            val reason = when {
                !job.isActive -> "loop stopped"
                callPaused -> "call"
                quietReason != null -> quietReason
                SystemClock.elapsedRealtime() - began >= MAX_CONVERSATION_MS -> "30 min limit"
                else -> "silence"
            }
            EventLog.add(this, "capture stopped: $reason")
            if (!callPaused && job.isActive) {
                Scheduler.note(this, "recorded a conversation (${detected.frameStatus()})")
            }
        }
    }

    private fun SpeechProbe.Result.frameStatus() = "$speechFrames/$frames frames, RMS $level"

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

    private fun recordPcmChunk(publish: () -> Boolean = { true }, nextFrame: () -> ShortArray?) {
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
                if (publish()) scope.launch { flush() }
            }
        } finally {
            staging.delete()
            Scheduler.addMic(this, SystemClock.elapsedRealtime() - start, kept)
        }
    }

    private var pauseCheckedAt: Long? = null
    private var quietReason: String? = null
    private var callPaused = false

    private fun pausedNow(): Boolean {
        val now = SystemClock.elapsedRealtime()
        if (now - (pauseCheckedAt ?: -PAUSE_CHECK_MS) >= PAUSE_CHECK_MS) {
            pauseCheckedAt = now
            quietReason = QuietModes.active(this)
            val route = CallState.route(this)
            val pause = route == CallState.Route.PRIVATE
            if (pause != callPaused) {
                callPaused = pause
                val message = when (route) {
                    CallState.Route.PRIVATE -> "paused: call"
                    CallState.Route.IDLE -> "resumed: call ended"
                    CallState.Route.SPEAKER -> "resumed: call on speaker"
                }
                EventLog.add(this, message)
                Scheduler.note(this, message)
            }
        }
        return callPaused || quietReason != null
    }

    @Volatile private var wake: CompletableDeferred<Unit>? = null

    @Synchronized
    private fun signalWake(): Boolean {
        val signal = wake ?: return false
        acquireWakeLock(CHUNK_MS * 3)
        return signal.complete(Unit)
    }

    private suspend fun sleepUntilAlarm(ms: Long) {
        val signal = CompletableDeferred<Unit>().also { wake = it }
        try {
            val armed = Scheduler.armProbe(this, ms)
            withTimeoutOrNull(ms + if (armed) ALARM_GRACE_MS else 0L) { signal.await() }
        } finally {
            synchronized(this) { wake = null }
        }
    }

    private val wakeLock by lazy {
        getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "foldsync:recap").apply {
            setReferenceCounted(false)
        }
    }

    @Synchronized
    private fun acquireWakeLock(ms: Long) {
        if (!destroyed) wakeLock.acquire(ms)
    }

    @Synchronized
    private fun releaseWakeLock() {
        if (wakeLock.isHeld) wakeLock.release()
    }

    private fun stop(reason: String, keepProbeAlarm: Boolean = false) {
        if (stopping) return
        stopping = true
        val job = loop
        job?.cancel()
        if (scheduledRun && !keepProbeAlarm) Scheduler.cancelProbe(this)
        val message = "${if (scheduledRun) "scheduled" else "manual"} recording stopped: $reason"
        EventLog.add(this, message)
        Scheduler.note(this, message)
        scope.launch {
            try {
                job?.join()
                releaseWakeLock()
                if (scheduledRun && !keepProbeAlarm) Scheduler.cancelProbe(this@RecordService)
                withTimeoutOrNull(DELIVERY_TIMEOUT_MS) {
                    flush()
                    if (chunks > 0) sendEnd(session, chunks)
                } ?: EventLog.add(this@RecordService, "error: stop delivery timed out")
            } finally {
                withContext(Dispatchers.Main) {
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                }
            }
        }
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
            } catch (e: CancellationException) {
                throw e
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
        }.onFailure {
            if (it is CancellationException) throw it
            Log.w(TAG, "end message failed", it)
        }
    }

    private suspend fun phoneNode(): String? = runCatching {
        Wearable.getCapabilityClient(this)
            .getCapability(RecapPaths.PHONE_CAPABILITY, CapabilityClient.FILTER_REACHABLE).await()
            .nodes.firstOrNull { it.isNearby }?.id
    }.onFailure { if (it is CancellationException) throw it }.getOrNull()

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
        destroyed = true
        scope.cancel()
        releaseWakeLock()
        if (!stopping) EventLog.add(this, "service destroyed")
        if (instance === this) instance = null
        super.onDestroy()
    }

    companion object {
        const val ACTION_START = "start"
        const val ACTION_STOP = "stop"
        private const val ACTION_WAKE = "wake"
        const val EXTRA_SCHEDULED = "scheduled"
        internal const val EXTRA_STOP_REASON = "stopReason"
        @Volatile private var instance: RecordService? = null
        val running: Boolean get() = instance?.loop?.isActive == true
        val scheduled: Boolean get() = instance?.scheduledRun == true
        internal val isStopping: Boolean get() = instance?.stopping == true

        internal fun deliverWake(ctx: Context) {
            val service = instance
            if (service?.loop?.isActive == true && service.scheduledRun) {
                if (!service.signalWake()) Scheduler.armProbe(ctx, Scheduler.gapMs(ctx))
                return
            }
            if (!Scheduler.insideWindow(ctx)) return
            val cooldown = LoopRestarts.cooldown(ctx)
            if (cooldown > 0 || service?.loop?.isActive == true || service?.stopping == true) {
                Scheduler.armProbe(ctx, maxOf(cooldown, Scheduler.gapMs(ctx)))
                return
            }
            Scheduler.armProbe(ctx, Scheduler.gapMs(ctx))
            try {
                ctx.startForegroundService(Intent(ctx, RecordService::class.java).setAction(ACTION_WAKE))
            } catch (e: ForegroundServiceStartNotAllowedException) {
                wakeDeliveryFailed(ctx, e)
            } catch (e: SecurityException) {
                wakeDeliveryFailed(ctx, e)
            }
        }

        private fun wakeDeliveryFailed(ctx: Context, error: Exception) {
            Log.w(TAG, "alarm woke a dead service; foreground start denied", error)
            EventLog.add(ctx, "alarm woke a dead service; foreground start denied")
            Scheduler.note(ctx, "alarm foreground start denied")
            Scheduler.start(ctx.applicationContext)
        }

        private const val DELIVERY_TIMEOUT_MS = 30_000L
        private const val ALARM_GRACE_MS = 5_000L
        private const val PAUSE_CHECK_MS = 2_000L
        private const val CHUNK_MS = 60_000L
        private const val MANUAL_SILENCE_MS = 10 * 60_000L
        private const val MANUAL_MAX_MS = 2 * 60 * 60_000L
        private const val MANUAL_WAKE_MARGIN_MS = 60_000L
        /** A conversation ends after this long without speech. */
        private const val CONFIRMATION_DELAY_MS = 5_000L
        private const val CONFIRMATION_MS = 15_000L
        private const val SILENCE_MS = 60_000L
        /** Longest single conversation before a forced pause and a fresh probe. */
        private const val MAX_CONVERSATION_MS = 30 * 60_000L
        private const val TAG = "RecapRecord"
    }
}
