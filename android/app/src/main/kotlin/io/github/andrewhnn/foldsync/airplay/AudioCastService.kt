package io.github.andrewhnn.foldsync.airplay

import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.net.wifi.WifiManager
import android.os.IBinder
import android.util.Log
import android.view.WindowManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.henry.kite.airplay.discovery.AirPlayReceiver
import io.github.andrewhnn.foldsync.R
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
import com.henry.kite.capture.ScreenEncoder
import com.henry.kite.capture.VideoFormat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.Closeable

/** Captures app playback or the screen and sends it over a Kite AirPlay session. */
class AudioCastService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var job: Job? = null
    private var projection: MediaProjection? = null
    private var session: Closeable? = null
    private var source: Closeable? = null
    private var audioEncoder: Closeable? = null
    private var audioJob: Job? = null
    private var wifiLock: WifiManager.WifiLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == STOP) {
            stopSelf()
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
        val mode = intent.getStringExtra(MODE) ?: MODE_AUDIO
        val video = mode != MODE_AUDIO
        val audio = mode != MODE_VIDEO
        CastStatus.message.value = null
        CastStatus.mode.value = mode
        CastStatus.connecting.value = receiver.name
        AirPlayTileService.refresh(this)
        ServiceCompat.startForeground(
            this, 2201, notification(receiver.name, mode),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION or
                if (audio) ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0,
        )
        holdLowLatencyWifi()
        job = scope.launch {
            val target = receiver.receiver()
            val cm = getSystemService(android.net.ConnectivityManager::class.java)
            val wifi = WifiNetworkResolver.find(this@AudioCastService).network
            try {
                if (wifi != null) cm.bindProcessToNetwork(wifi)
                projection = getSystemService(MediaProjectionManager::class.java)
                    .getMediaProjection(intent.getIntExtra(RESULT_CODE, 0), grant)
                val capture = checkNotNull(projection) { "Projection grant expired" }
                if (video) {
                    check(target.supportsMirroring) { "Receiver does not support screen mirroring" }
                    playMirrorVideo(target, capture, audio)
                } else if (target.supportsMirroring && target.pairingPath == PairingPath.HAP) {
                    playMirrorAudio(target, capture)
                } else if (target.features.supportsBufferedAudio || target.features.supportsPtp) {
                    playAirPlay2(target, capture)
                } else {
                    playRaop(target, capture)
                }
            } catch (_: CancellationException) {
                // Stop or receiver disconnect; cleanup runs below.
            } catch (e: Exception) {
                Log.e(TAG, "Audio cast failed: ${target.name}", e)
                CastStatus.message.value = e.message ?: "AirPlay connection failed"
            } finally {
                audioJob?.cancel()
                runCatching { audioEncoder?.close() }
                runCatching { source?.close() }
                runCatching { session?.close() }
                runCatching { projection?.stop() }
                cm.bindProcessToNetwork(null)
                releaseWifi()
                source = null
                audioEncoder = null
                audioJob = null
                session = null
                projection = null
                setCastingReceiver(null)
                stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    private suspend fun playAirPlay2(target: AirPlayReceiver, capture: MediaProjection) {
        val airplay = AirPlay2Session(target, credentials, android.os.Build.MODEL)
        session = airplay
        val stream = airplay.connect { CastStatus.requestPin(target.name) }
        val pcm = AudioPcmSource(capture, chunkBytes = AirPlay2AudioStream.FRAME_BYTES)
        source = pcm
        setCastingReceiver(target.name)
        pcm.frames().collect { stream.send(it) }
    }

    private suspend fun playMirrorAudio(target: AirPlayReceiver, capture: MediaProjection) {
        val mirror = MirrorSession(target, credentials, android.os.Build.MODEL)
        session = mirror
        mirror.connect(
            1920, 1080, 30,
            pinProvider = { CastStatus.requestPin(target.name) },
            passwordProvider = { CastStatus.requestPassword(target.name) },
            videoEnabled = false,
        )
        setCastingReceiver(target.name)
        pumpMirrorAudio(mirror, capture)
    }

    private suspend fun pumpMirrorAudio(mirror: MirrorSession, capture: MediaProjection) {
        val modern = mirror.modernAudio
        val legacy = mirror.audioStream
        check(modern != null || legacy != null) { "Receiver declined audio" }
        val encoder = AlacAudioEncoder(capture)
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

    private suspend fun playMirrorVideo(target: AirPlayReceiver, capture: MediaProjection, withAudio: Boolean) {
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
            CastStatus.message.value = error.message ?: "Receiver disconnected"
            job?.cancel()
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
            audioJob = scope.launch {
                try {
                    pumpMirrorAudio(mirror, capture)
                } catch (e: Exception) {
                    if (e !is CancellationException) {
                        Log.e(TAG, "Mirror audio stopped", e)
                        CastStatus.message.value = "Mirror audio stopped: ${e.message ?: "capture failed"}"
                    }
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

    private suspend fun playRaop(target: AirPlayReceiver, capture: MediaProjection) {
        val raop = RaopSession(target, credentials)
        session = raop
        val stream = raop.connect { CastStatus.requestPassword(target.name) }
        setCastingReceiver(target.name)
        if (raop.audioCodec == RaopAudioCodec.ALAC) {
            val encoder = AlacAudioEncoder(capture)
            source = encoder
            encoder.frames().collect { if (!it.isCodecConfig) stream.sendAlac(it.data) }
        } else {
            val pcm = AudioPcmSource(capture, chunkBytes = RaopAudioStream.FRAME_BYTES)
            source = pcm
            pcm.frames().collect { stream.send(it) }
        }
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
        return NotificationCompat.Builder(this, "airplay")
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

    /**
     * Asks Wi-Fi to skip power-save and background scans while casting, the
     * main cause of AirPlay dropouts. Android only honours it while FoldSync
     * is in the foreground with the screen on, so it mostly helps mirroring.
     */
    private fun holdLowLatencyWifi() {
        if (wifiLock?.isHeld == true) return
        runCatching {
            wifiLock = getSystemService(WifiManager::class.java)
                .createWifiLock(WifiManager.WIFI_MODE_FULL_LOW_LATENCY, "FoldSync:airplay")
                .apply { setReferenceCounted(false); acquire() }
        }.onFailure { Log.w(TAG, "No low-latency Wi-Fi lock", it) }
    }

    private fun releaseWifi() {
        runCatching { wifiLock?.takeIf { it.isHeld }?.release() }
        wifiLock = null
    }

    private fun setCastingReceiver(name: String?) {
        CastStatus.receiver.value = name
        CastStatus.connecting.value = null
        if (name == null) CastStatus.mode.value = null
        AirPlayTileService.refresh(this)
    }

    override fun onDestroy() {
        setCastingReceiver(null)
        job?.cancel()
        audioJob?.cancel()
        runCatching { audioEncoder?.close() }
        runCatching { source?.close() }
        runCatching { session?.close() }
        runCatching { projection?.stop() }
        releaseWifi()
        scope.cancel()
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

        fun stop(context: android.content.Context) {
            context.stopService(Intent(context, AudioCastService::class.java))
            CastStatus.receiver.value = null
            CastStatus.connecting.value = null
            CastStatus.mode.value = null
            AirPlayTileService.refresh(context)
        }
    }
}
