package io.github.andrewhnn.foldsync.airplay

import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioManager
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.net.wifi.WifiManager
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import android.view.WindowManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.henry.kite.airplay.discovery.AirPlayReceiver
import io.github.andrewhnn.foldsync.FoldSyncApp
import io.github.andrewhnn.foldsync.R
import io.github.andrewhnn.foldsync.notif.QuietNotices
import com.henry.kite.airplay.discovery.PairingPath
import com.henry.kite.airplay.discovery.WifiNetworkResolver
import com.henry.kite.airplay.session.AirPlay2AudioStream
import com.henry.kite.airplay.session.AirPlay2Session
import com.henry.kite.airplay.session.InMemoryCredentialStore
import com.henry.kite.airplay.session.MirrorSession
import com.henry.kite.airplay.session.NaluRepacker
import com.henry.kite.airplay.session.RaopAudioCodec
import com.henry.kite.airplay.session.RaopAudioStream
import com.henry.kite.airplay.session.RaopSession
import com.henry.kite.capture.AlacAudioEncoder
import com.henry.kite.capture.AudioPcmSource
import com.henry.kite.capture.PcmInputOpener
import com.henry.kite.capture.projectionPcmInput
import com.henry.kite.capture.ScreenEncoder
import com.henry.kite.capture.VideoFormat
import io.github.andrewhnn.foldsync.shizuku.AppVolumeShell
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.Closeable

/** Captures app playback or the screen and sends it over a Kite AirPlay session. */
class AudioCastService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    /**
     * The cast job's own thread at urgent-audio priority: on the shared IO pool the sender was starved for about
     * a second at a time (the app process sits in a background cgroup), and a receiver that runs dry stays silent.
     */
    private val castDispatcher = java.util.concurrent.Executors.newSingleThreadExecutor { runnable ->
        Thread({
            runCatching { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_URGENT_AUDIO) }
            runnable.run()
        }, "foldsync-cast")
    }.asCoroutineDispatcher()
    private var job: Job? = null
    @Volatile private var ended = false
    /** Stopping with this id leaves a cast alone that was asked for meanwhile. */
    @Volatile private var lastStart = -1
    private val goodbye = Any()
    /** The phone's media volume before a whole-output cast, which moves it to the receiver's level. */
    private var savedMediaVolume: Int? = null
    private var onWifi = false
    private var postAgain: Job? = null
    private var projection: MediaProjection? = null
    private var session: Closeable? = null
    private var source: Closeable? = null
    private var audioEncoder: Closeable? = null
    private var audioJob: Job? = null
    private var receiverSlider: ReceiverSlider? = null
    private var volumeJob: Job? = null
    private var wifiLocks: List<WifiManager.WifiLock> = emptyList()
    private var wakeLock: PowerManager.WakeLock? = null
    private var mutedFold = false
    /** True while audio comes from the shell capture, which silences the Fold and keeps its volume keys. */
    private var shellAudio = false
    /** The shell capture, when [shellAudio]; its appUid > 0 means one app is captured before volume. */
    private var shellCapture: ShellOutputAudio.Started? = null
    /** The receiver's own volume (0..1) when the cast started, if it said. */
    private var receiverStartVolume: Double? = null
    /** The cast app's Samsung per-app volume before the cast, restored when it ends (one-app capture). */
    private var savedAppVolume: Int? = null
    /** Silence played so Sound Assistant shows FoldSync's slider (one-app capture). */
    private var silentChannel: java.io.Closeable? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Under end()'s lock, so that an ending counts this start either fully or not at all.
        val busy = synchronized(this) {
            lastStart = startId
            job?.takeIf { !it.isCompleted }
        }
        if (intent?.action == STOP) {
            end("stopped in the notification")
            return START_NOT_STICKY
        }
        @Suppress("DEPRECATION")
        val receiver = intent?.getSerializableExtra(RECEIVER) as? ReceiverParcel
        val grant = intent?.getParcelableExtra(GRANT, Intent::class.java)
        if (receiver == null || grant == null) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (job?.isActive == true) {
            CastStatus.message.value = "Stop the current cast before starting another"
            return START_NOT_STICKY
        }
        if (busy != null) {
            // Its thread is still letting go.
            busy.invokeOnCompletion { stopSelf(startId) }
            CastStatus.message.value = "The last cast is still ending. Try again in a moment."
            return START_NOT_STICKY
        }
        val mode = intent.getStringExtra(MODE) ?: MODE_AUDIO
        val video = mode != MODE_AUDIO
        val audio = mode != MODE_VIDEO
        synchronized(this) { ended = false }
        CastStatus.message.value = null
        CastStatus.mode.value = mode
        CastStatus.connecting.value = receiver.name
        AirPlayTileService.refresh(this)
        ServiceCompat.startForeground(
            this, 2201, notification(receiver.name, mode),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION or
                if (audio) ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0,
        )
        QuietNotices.apply(this)
        postAgain?.cancel()
        postAgain = scope.launch {
            QuietNotices.postAgain.collect {
                getSystemService(android.app.NotificationManager::class.java).notify(2201, notification(receiver.name, mode))
            }
        }
        acquireLocks()
        logSchedulingGroup()
        job = scope.launch(castDispatcher) {
            val target = receiver.receiver()
            val cm = getSystemService(android.net.ConnectivityManager::class.java)
            val wifi = WifiNetworkResolver.find(this@AudioCastService).network
            try {
                if (wifi != null) {
                    cm.bindProcessToNetwork(wifi)
                    onWifi = true
                }
                projection = getSystemService(MediaProjectionManager::class.java)
                    .getMediaProjection(intent.getIntExtra(RESULT_CODE, 0), grant)
                val capture = checkNotNull(projection) { "Projection grant expired" }
                capture.registerCallback(projectionStopped, android.os.Handler(mainLooper))
                val mediaVolume = getSystemService(AudioManager::class.java).getStreamVolume(AudioManager.STREAM_MUSIC)
                val shell = if (audio) ShellOutputAudio.start(SAMPLE_RATE) else null
                shellAudio = shell != null
                shellCapture = shell
                receiverStartVolume = if (audio) ReceiverVolume.fraction(target) else null
                // Whole-output capture follows the Fold's media volume, so start that where the receiver was.
                if (shell != null && shell.appUid <= 0) matchFoldVolumeTo(receiverStartVolume, mediaVolume)
                val pcm = shell?.input ?: projectionPcmInput(capture, SAMPLE_RATE)
                if (video) {
                    check(target.supportsMirroring) { "Receiver does not support screen mirroring" }
                    playMirrorVideo(target, capture, audio, pcm)
                } else if (target.supportsMirroring && target.pairingPath == PairingPath.HAP) {
                    playMirrorAudio(target, pcm)
                } else if (target.features.supportsBufferedAudio || target.features.supportsPtp) {
                    playAirPlay2(target, pcm)
                } else {
                    playRaop(target, pcm)
                }
            } catch (_: CancellationException) {
                // It was ended, see end().
            } catch (e: Exception) {
                if (!ended) Log.e(TAG, "Audio cast failed: ${target.name}", e)
                end("failed", e.message ?: "AirPlay connection failed")
            } finally {
                end("nothing left to send")
            }
        }
        return START_NOT_STICKY
    }

    private suspend fun playAirPlay2(target: AirPlayReceiver, input: PcmInputOpener) {
        val airplay = AirPlay2Session(target, credentials, android.os.Build.MODEL)
        session = airplay
        airplay.onConnectionLost = { error ->
            Log.w(TAG, "Receiver dropped the AirPlay 2 session: ${target.name}", error)
            end("receiver left", error.message ?: "Receiver disconnected")
        }
        val stream = airplay.connect { CastStatus.requestPin(target.name) }
        val pcm = AudioPcmSource(input, chunkBytes = AirPlay2AudioStream.FRAME_BYTES)
        source = pcm
        setCastingReceiver(target.name)
        startRemoteVolume(target.name, airplay::setVolume)
        pcm.frames().collect { stream.send(it) }
    }

    private suspend fun playMirrorAudio(target: AirPlayReceiver, input: PcmInputOpener) {
        val mirror = MirrorSession(target, credentials, android.os.Build.MODEL)
        session = mirror
        mirror.onConnectionLost = { error ->
            Log.w(TAG, "Receiver dropped the audio session: ${target.name}", error)
            end("receiver left", error.message ?: "Receiver disconnected")
        }
        mirror.connect(
            1920, 1080, 30,
            pinProvider = { CastStatus.requestPin(target.name) },
            passwordProvider = { CastStatus.requestPassword(target.name) },
            videoEnabled = false,
        )
        setCastingReceiver(target.name)
        startRemoteVolume(target.name, mirror::setVolume)
        pumpMirrorAudio(mirror, input)
    }

    private suspend fun pumpMirrorAudio(mirror: MirrorSession, input: PcmInputOpener) {
        val modern = mirror.modernAudio
        val legacy = mirror.audioStream
        check(modern != null || legacy != null) { "Receiver declined audio" }
        val encoder = AlacAudioEncoder(input)
        audioEncoder = encoder
        val sync = if (modern != null) scope.launch {
            while (isActive) {
                delay(1000)
                runCatching { modern.sendSyncPacket(false) }
            }
        } else null
        try {
            legacy?.sendPrimingPackets()
            encoder.frames().collect { frame ->
                if (!frame.isCodecConfig) {
                    if (modern != null) modern.sendDataFrame(frame.data)
                    else legacy?.sendAudioFrame(frame.data)
                }
            }
        } finally {
            sync?.cancel()
        }
    }

    private suspend fun playMirrorVideo(
        target: AirPlayReceiver,
        capture: MediaProjection,
        withAudio: Boolean,
        input: PcmInputOpener,
    ) {
        val bounds = getSystemService(WindowManager::class.java).currentWindowMetrics.bounds
        val format = VideoFormat.forDisplay(
            displayWidth = bounds.width(),
            displayHeight = bounds.height(),
            maxLongEdge = 1920,
            frameRate = 30,
        )
        val mirror = MirrorSession(target, credentials, android.os.Build.MODEL)
        session = mirror
        mirror.onConnectionLost = { error ->
            end("receiver left", error.message ?: "Receiver disconnected")
        }
        val stream = checkNotNull(mirror.connect(
            width = format.width,
            height = format.height,
            frameRate = format.frameRate,
            pinProvider = { CastStatus.requestPin(target.name) },
            passwordProvider = { CastStatus.requestPassword(target.name) },
            videoEnabled = true,
        )) { "Receiver declined screen video" }

        if (withAudio) {
            check(mirror.modernAudio != null || mirror.audioStream != null) { "Receiver declined audio" }
            startRemoteVolume(target.name, mirror::setVolume)
            audioJob = scope.launch {
                // The picture is worth keeping without its sound, which then belongs on the phone again.
                try {
                    pumpMirrorAudio(mirror, input)
                    mirrorAudioStopped("nothing left to send")
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.e(TAG, "Mirror audio stopped", e)
                    mirrorAudioStopped(e.message ?: "capture failed")
                }
            }
        }

        val encoder = ScreenEncoder(this, capture, format, 1920, null)
        source = encoder
        var liveWidth = format.width
        var liveHeight = format.height
        encoder.onDimensionsChanged = { width, height ->
            liveWidth = width
            liveHeight = height
        }
        setCastingReceiver(target.name)
        var sentConfig = false
        encoder.frames().collect { frame ->
            if (frame.isCodecConfig) {
                val sets = NaluRepacker.parseParameterSets(frame.data)
                if (sets != null) {
                    stream.sendCodecConfig(sets, liveWidth, liveHeight, frame.presentationTimeUs)
                    sentConfig = true
                }
            } else if (sentConfig) {
                stream.sendVideoFrame(frame.data, frame.presentationTimeUs)
            }
        }
    }

    private fun mirrorAudioStopped(why: String): Unit = synchronized(this) {
        if (ended) return@synchronized
        CastStatus.message.value = "Mirror audio stopped: $why"
        releaseSound()
    }

    /** Gives the sound back to the phone, at the level it had. */
    private fun releaseSound() {
        releaseRemoteVolume()
        shellCapture?.let(ShellOutputAudio::stop)
        savedMediaVolume?.let { getSystemService(AudioManager::class.java).setStreamVolume(AudioManager.STREAM_MUSIC, it, 0) }
        savedMediaVolume = null
        shellCapture = null
        shellAudio = false
    }

    private suspend fun playRaop(target: AirPlayReceiver, input: PcmInputOpener) {
        val raop = RaopSession(target, credentials)
        session = raop
        raop.onConnectionLost = { error ->
            Log.w(TAG, "Receiver dropped the RAOP session: ${target.name}", error)
            end("receiver left", error.message ?: "Receiver disconnected")
        }
        val stream = raop.connect { CastStatus.requestPassword(target.name) }
        setCastingReceiver(target.name)
        if (raop.audioCodec == RaopAudioCodec.ALAC) {
            val encoder = AlacAudioEncoder(input)
            source = encoder
            encoder.frames().collect { if (!it.isCodecConfig) stream.sendAlac(it.data) }
        } else {
            val pcm = AudioPcmSource(input, chunkBytes = RaopAudioStream.FRAME_BYTES)
            source = pcm
            pcm.frames().collect { stream.send(it) }
        }
    }

    /**
     * MediaProjection capture only: the Fold keeps playing through its
     * speaker, so it is muted (that capture records at fixed full volume),
     * and a remote-playback media session offers the receiver's AirPlay
     * volume (-30..0 dB, 0 mutes). Android only routes the volume keys to it
     * when no app is playing locally.
     */
    private fun startRemoteVolume(name: String, setVolume: suspend (Double) -> Boolean): Unit = synchronized(this) {
        if (ended) return@synchronized
        val shell = shellCapture
        if (shellAudio && shell != null && shell.appUid > 0) {
            startAppVolume(shell, name, setVolume)
            return@synchronized
        }
        // Shell capture already takes playback off the speaker, and the Fold's own volume keys scale it, so
        // the receiver goes to full volume (it otherwise keeps whatever level it last had).
        if (shellAudio) {
            volumeJob = scope.launch {
                if (!setVolume(0.0)) Log.w(TAG, "Receiver ignored full volume")
            }
            return@synchronized
        }
        muteFold()
        startReceiverSlider(name, setVolume)
    }

    /**
     * Puts up [ReceiverSlider] at the receiver's own level, or halfway if it didn't say, so an unknown level is
     * never turned up to full. The start level is sent too: mirror setup leaves the receiver at 0 dB. A receiver
     * that refuses it gets no slider.
     */
    private fun startReceiverSlider(name: String, setVolume: suspend (Double) -> Boolean) {
        val startStep = receiverStartVolume?.let(ReceiverSlider::stepFor) ?: (ReceiverSlider.STEPS / 2)
        Log.i(TAG, "Receiver slider starts at $startStep/${ReceiverSlider.STEPS}, receiver said $receiverStartVolume")
        val slider = ReceiverSlider(this, name, startStep) { end("stopped by its media session") }
        receiverSlider = slider
        CastStatus.slider.value = slider
        volumeJob = scope.launch {
            // collect, not collectLatest: a dragged slider must not cut off a volume request halfway.
            var accepted = false
            slider.level.collect { step ->
                if (setVolume(ReceiverSlider.dbFor(step))) {
                    accepted = true
                } else {
                    Log.w(TAG, "Receiver ignored volume $step/${ReceiverSlider.STEPS}")
                    if (!accepted) {
                        CastStatus.slider.value = null
                        slider.close()
                        cancel()
                    }
                }
            }
        }
    }

    /**
     * One-app capture is taken before the media volume, so the Fold's media bar keeps controlling the Fold's own
     * speaker. The receiver's volume follows FoldSync's own slider in Sound Assistant's individual app volume
     * (Samsung's per-app volume for our uid). Sound Assistant only shows sliders for apps that are playing, so
     * FoldSync holds a playing media session and plays silence for the cast ([SilentChannel]). 0..100 maps to AirPlay's -30..0 dB, 0 mutes; the
     * slider starts at the receiver's own level and is polled (One UI has no change callback).
     *
     * Samsung's per-app volume is applied before the capture, so the cast app's own slider is held at 100 for the
     * cast (it would otherwise scale what is sent on top of FoldSync's) and restored afterwards.
     *
     * Phones without Samsung's per-app volume (Pixel) get [ReceiverSlider] instead.
     */
    private fun startAppVolume(shell: ShellOutputAudio.Started, name: String, setVolume: suspend (Double) -> Boolean) {
        val own = android.os.Process.myUid()
        if (ShellOutputAudio.appVolume(shell, own) == AppVolumeShell.UNSUPPORTED) {
            startReceiverSlider(name, setVolume)
            return
        }
        val castApp = shell.appUid
        val before = ShellOutputAudio.appVolume(shell, castApp)
        if (before in 0..99 && ShellOutputAudio.setAppVolume(shell, castApp, 100)) savedAppVolume = before

        val start = receiverStartVolume?.let { Math.round(it * 100).toInt() }
        if (start != null) ShellOutputAudio.setAppVolume(shell, own, start)
        silentChannel = SilentChannel.start(this, "AirPlay · $name")
        volumeJob = scope.launch {
            var last = -1 // sends the start level too: mirror setup leaves the receiver at 0 dB
            while (isActive) {
                val volume = ShellOutputAudio.appVolume(shell, own)
                if (volume >= 0 && volume != last) {
                    last = volume
                    val db = if (volume == 0) MUTE_DB else MIN_DB * (1.0 - volume / 100.0)
                    if (!setVolume(db)) Log.w(TAG, "Receiver ignored volume $volume %")
                }
                delay(APP_VOLUME_POLL_MS)
            }
        }
    }

    private fun releaseRemoteVolume() {
        volumeJob?.cancel()
        volumeJob = null
        silentChannel?.close()
        silentChannel = null
        savedAppVolume?.let { saved ->
            shellCapture?.let { ShellOutputAudio.setAppVolume(it, it.appUid, saved) }
        }
        savedAppVolume = null
        receiverSlider?.let { slider ->
            CastStatus.slider.compareAndSet(slider, null)
            slider.close()
        }
        receiverSlider = null
        unmuteFold()
    }

    /**
     * Shell capture: the receiver is set to full volume and the Fold's media volume sets the loudness, so start
     * the Fold's slider where the receiver's own volume was, instead of jumping to whatever the Fold had.
     */
    private fun matchFoldVolumeTo(fraction: Double?, before: Int): Unit = synchronized(this) {
        if (ended || fraction == null) return@synchronized
        savedMediaVolume = before
        val audio = getSystemService(AudioManager::class.java)
        val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        val index = Math.round(fraction * max).toInt()
        audio.setStreamVolume(AudioManager.STREAM_MUSIC, index, 0)
        Log.i(TAG, "Fold media volume set to $index/$max to match the receiver (${Math.round(fraction * 100)} %)")
    }

    /** Mutes the Fold's media stream unless it was already muted, so stop restores it. */
    private fun muteFold() {
        val audio = getSystemService(AudioManager::class.java)
        if (mutedFold || audio.isStreamMute(AudioManager.STREAM_MUSIC)) return
        audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_MUTE, 0)
        mutedFold = true
    }

    private fun unmuteFold() {
        if (!mutedFold) return
        getSystemService(AudioManager::class.java)
            .adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_UNMUTE, 0)
        mutedFold = false
    }

    /**
     * Keeps Wi-Fi out of power save and the CPU awake while casting; with the
     * screen off Samsung otherwise batches packets (crackle, lag) and can stall
     * the stream until the receiver gives up.
     */
    @Suppress("DEPRECATION")
    private fun acquireLocks() {
        releaseLocks()
        val wifi = applicationContext.getSystemService(WifiManager::class.java)
        wifiLocks = listOf(WifiManager.WIFI_MODE_FULL_LOW_LATENCY, WifiManager.WIFI_MODE_FULL_HIGH_PERF).mapNotNull { mode ->
            runCatching {
                wifi.createWifiLock(mode, "FoldSync:airplay:$mode").apply {
                    setReferenceCounted(false)
                    acquire()
                }
            }.onFailure { Log.w(TAG, "Wi-Fi lock $mode unavailable", it) }.getOrNull()
        }
        wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "FoldSync:airplay")
            .apply {
                setReferenceCounted(false)
                acquire(WAKE_LOCK_MAX_MS)
            }
    }

    private fun releaseLocks() {
        wifiLocks.forEach { runCatching { if (it.isHeld) it.release() } }
        wifiLocks = emptyList()
        wakeLock?.let { runCatching { if (it.isHeld) it.release() } }
        wakeLock = null
    }

    private fun notification(name: String, mode: String): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, AirPlayActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val stop = PendingIntent.getService(
            this, 0, Intent(this, AudioCastService::class.java).setAction(STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, FoldSyncApp.CHANNEL_CAST)
            .setSmallIcon(R.drawable.ic_airplay)
            .setContentTitle("AirPlay · $name")
            .setContentText(when (mode) {
                MODE_AV -> "Mirroring screen and audio"
                MODE_VIDEO -> "Mirroring screen without audio"
                else -> "Sharing app audio"
            })
            .setContentIntent(open)
            .addAction(0, "Stop", stop)
            .setSilent(true)
            .setOngoing(true)
            .build()
    }

    /** Which cgroups this process is in when a cast starts (the app was seen in cpu:/background). */
    private fun logSchedulingGroup() {
        val groups = runCatching { java.io.File("/proc/self/cgroup").readLines().joinToString(" ") }.getOrNull()
        Log.i(TAG, "Cast starting; process cgroups: $groups")
    }

    private fun setCastingReceiver(name: String): Unit = synchronized(this) {
        if (ended) return@synchronized
        CastStatus.receiver.value = name
        CastStatus.connecting.value = null
        AirPlayTileService.refresh(this)
    }

    /**
     * Every way a cast ends comes here: Stop in Bridge, its tile or its notification, Android's own stop, the receiver
     * leaving, the end of the sound and errors. Ends all of it: Android's capture, the session with the receiver, and
     * what Bridge shows. Any thread, and more than once, because the cast's own thread may have set something up meanwhile.
     */
    private fun end(reason: String, message: String? = null) {
        synchronized(this) {
            if (!ended) {
                ended = true
                Log.i(TAG, "Cast ended: $reason")
                message?.let { CastStatus.message.value = it }
                CastStatus.receiver.value = null
                CastStatus.connecting.value = null
                CastStatus.mode.value = null
                AirPlayTileService.refresh(this)
            }
            job?.cancel()
            audioJob?.cancel()
            audioJob = null
            postAgain?.cancel()
            // First what the user sees. Android shows a cast for as long as the projection lives.
            projection?.let { p ->
                runCatching { p.unregisterCallback(projectionStopped) }
                runCatching { p.stop() }
            }
            projection = null
            runCatching { audioEncoder?.close() }
            audioEncoder = null
            runCatching { source?.close() }
            source = null
            releaseSound()
            releaseLocks()
            // Only once: when this cast's thread gets here late, another cast may have begun.
            if (onWifi) getSystemService(android.net.ConnectivityManager::class.java).bindProcessToNetwork(null)
            onWifi = false
            // Says goodbye over the network, which Android refuses on the main thread and a receiver that is gone holds up.
            // Kept, because one that was still connecting has to be closed again once the cast's thread is done.
            session?.let { s -> Thread({ synchronized(goodbye) { runCatching { s.close() } } }, "foldsync-cast-goodbye").start() }
            stopSelf(lastStart)
        }
    }

    /** Android ended the capture: the user stopped it in the status bar or the shade, or the phone was locked. */
    private val projectionStopped = object : MediaProjection.Callback() {
        override fun onStop() {
            // Sound from the shell doesn't need the projection, so it plays on while the phone is locked.
            // Before Android 15 locking didn't end it, so there it was the user.
            val locked = android.os.Build.VERSION.SDK_INT >= 35 && getSystemService(android.app.KeyguardManager::class.java).isKeyguardLocked
            if (locked && shellAudio && CastStatus.mode.value == MODE_AUDIO) Log.i(TAG, "Projection ended by the lock screen, sound goes on")
            else end("stopped by Android")
        }
    }

    override fun onDestroy() {
        end("stopped")
        scope.cancel()
        castDispatcher.close()
        super.onDestroy()
    }

    companion object {
        private const val TAG = "FoldSyncAirPlay"
        const val STOP = "io.github.andrewhnn.foldsync.airplay.STOP"
        const val RECEIVER = "receiver"
        const val RESULT_CODE = "resultCode"
        const val GRANT = "grant"
        const val MODE = "mode"
        const val MODE_AUDIO = "audio"
        const val MODE_VIDEO = "video"
        const val MODE_AV = "video_audio"
        private val credentials = InMemoryCredentialStore()
        private const val SAMPLE_RATE = 44_100
        private const val MIN_DB = -30.0
        private const val MUTE_DB = -144.0
        /** How often FoldSync's per-app volume is read during a one-app cast. */
        private const val APP_VOLUME_POLL_MS = 200L
        /** Safety net in case cleanup never runs. */
        private const val WAKE_LOCK_MAX_MS = 6 * 60 * 60 * 1000L

        fun stop(context: android.content.Context) {
            context.stopService(Intent(context, AudioCastService::class.java)) // and that comes to end()
        }
    }
}
