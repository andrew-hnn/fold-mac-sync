package io.github.andrewhnn.foldsync.shizuku

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.os.SystemClock
import android.util.Log
import io.github.andrewhnn.foldsync.protocol.AudioFrames
import io.github.andrewhnn.foldsync.protocol.CaptureSourcePolicy
import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket

/**
 * Call audio to the Mac over Wi-Fi (docs/protocol.md, "Call audio (v5)"), running in the shell UserService
 * (uid 2000: CAPTURE_AUDIO_OUTPUT, CALL_AUDIO_INTERCEPTION, MODIFY_AUDIO_ROUTING).
 *
 * One session at a time. The Fold connects out to the Mac (never listens), sends the far end's voice as
 * 20 ms PCM16 frames, and, if the Mac sends its mic ("Use Mac mic in calls"), plays it on an AudioTrack routed
 * to the TELEPHONY sink (experimental uplink injection). The session ends on [stop], when the socket closes, on
 * an end frame, or when the phone has not been in a call for 5 s. While it streams, the Fold's voice-call volume is
 * silenced ([CallVolumeGuard]) and restored when it ends.
 *
 * Logs (tag FoldSyncCallAudio) carry counts, levels and outcomes only: never audio, numbers or addresses.
 */
internal object CallAudioStream {

    private const val TAG = "FoldSyncCallAudio"
    private const val CONNECT_TIMEOUT_MS = 1_500
    private const val NOT_IN_CALL_STOP_MS = 5_000L
    private const val STATS_EVERY_MS = 10_000L
    private const val MODE_IN_CALL = 2

    /** Remembered for this process: the downlink source was silent on this phone, start on VOICE_CALL. */
    @Volatile private var preferVoiceCall = false

    private val lock = Any()
    private var session: Session? = null

    fun start(addrs: List<String>, port: Int, callId: String, sendKey: ByteArray, recvKey: ByteArray, mic: Boolean): String {
        synchronized(lock) {
            val old = session
            if (old != null && old.alive && old.callId == callId) return "busy same call"
            old?.stop("replaced")
            val s = Session(addrs, port, callId, sendKey.copyOf(), recvKey.copyOf(), mic)
            session = s
            s.begin()
            return "started addrs=${addrs.size} mic=$mic"
        }
    }

    fun stop(reason: String): String {
        synchronized(lock) {
            val s = session ?: return "idle"
            session = null
            s.stop(reason)
            return "stopping"
        }
    }

    private class Session(
        val addrs: List<String>,
        val port: Int,
        val callId: String,
        val sendKey: ByteArray,
        val recvKey: ByteArray,
        val mic: Boolean,
    ) {
        @Volatile var alive = true
        @Volatile private var socket: Socket? = null
        private val outLock = Any()
        private var out: OutputStream? = null
        private var sent = 0L
        @Volatile private var received = 0L
        @Volatile private var played = 0L

        fun begin() {
            Thread({ runCapture() }, "FoldSyncCallAudioTx").start()
        }

        fun stop(reason: String) {
            if (!alive) return
            alive = false
            Log.i(TAG, "stop: $reason")
            // Closing the socket unblocks the reader; the capture loop sees !alive within one frame.
            Thread({
                SystemClock.sleep(200)
                runCatching { socket?.close() }
            }, "FoldSyncCallAudioClose").start()
        }

        private fun connect(): Socket? {
            for ((i, a) in addrs.withIndex()) {
                if (!alive) return null
                val s = Socket()
                try {
                    s.tcpNoDelay = true
                    s.connect(InetSocketAddress(a, port), CONNECT_TIMEOUT_MS)
                    Log.i(TAG, "connected via address #$i of ${addrs.size}")
                    return s
                } catch (t: Throwable) {
                    Log.i(TAG, "connect address #$i failed: ${t.javaClass.simpleName}")
                    runCatching { s.close() }
                }
            }
            return null
        }

        private fun send(type: Int, payload: ByteArray = ByteArray(0)): Boolean {
            val o = out ?: return false
            return try {
                val frame = AudioFrames.encode(sendKey, type, payload)
                synchronized(outLock) { o.write(frame); o.flush() }
                true
            } catch (t: Throwable) {
                if (alive) Log.i(TAG, "send failed: ${t.javaClass.simpleName}")
                alive = false
                false
            }
        }

        @SuppressLint("MissingPermission")
        private fun runCapture() {
            val startAt = SystemClock.elapsedRealtime()
            var record: AudioRecord? = null
            var monitor: AudioRecord? = null
            try {
                val ctx = CallAudioProbe.shellContext()
                val am = CallAudioProbe.shellAudioManager(ctx)
                Log.i(TAG, "session begin context=${ctx != null} audioManager=${am != null} mode=${am?.mode} mic=$mic")
                val s = connect() ?: run { Log.i(TAG, "no Mac address reachable"); return }
                socket = s
                out = s.getOutputStream()
                if (!send(AudioFrames.TYPE_START, callId.toByteArray(Charsets.UTF_8))) return
                // The Mac has the call now: silence the Fold's earpiece (voice-call stream) until the session ends.
                Log.i(TAG, "earpiece silence: ${CallVolumeGuard.silence(this, am)}")

                val reader = Thread({ runReceive(s, am) }, "FoldSyncCallAudioRx")
                reader.start()

                // Capture source: VOICE_DOWNLINK (plus an uplink monitor to judge it), or VOICE_CALL.
                val policy = CaptureSourcePolicy()
                var source = if (preferVoiceCall) MediaRecorder.AudioSource.VOICE_CALL else MediaRecorder.AudioSource.VOICE_DOWNLINK
                record = openRecord(ctx, source)
                if (record == null && source == MediaRecorder.AudioSource.VOICE_DOWNLINK) {
                    source = MediaRecorder.AudioSource.VOICE_CALL
                    record = openRecord(ctx, source)
                }
                if (record == null) { Log.i(TAG, "no capture source could be opened"); return }
                if (source == MediaRecorder.AudioSource.VOICE_DOWNLINK) {
                    monitor = openRecord(ctx, MediaRecorder.AudioSource.VOICE_UPLINK)
                    Log.i(TAG, "uplink monitor: ${if (monitor != null) "ok" else "unavailable"}")
                }

                val buf = ShortArray(AudioFrames.FRAME_SAMPLES)
                val monBuf = ShortArray(AudioFrames.FRAME_SAMPLES * 4)
                var winStart = SystemClock.elapsedRealtime()
                var winDownSq = 0.0; var winDownN = 0L
                var winUpSq = 0.0; var winUpN = 0L
                var statsAt = winStart
                var statsSq = 0.0; var statsN = 0L
                var notInCallSince = 0L
                var lastModeCheck = 0L
                var readErrors = 0

                while (alive) {
                    val n = record!!.read(buf, 0, buf.size, AudioRecord.READ_BLOCKING)
                    if (n <= 0) {
                        if (++readErrors > 50) { Log.i(TAG, "capture: too many read errors ($n)"); break }
                        SystemClock.sleep(10)
                        continue
                    }
                    if (!send(AudioFrames.TYPE_PCM, AudioFrames.pcmBytes(buf, n))) break
                    sent++
                    val r = AudioFrames.rms(buf, n).toDouble()
                    statsSq += r * r; statsN++
                    val now = SystemClock.elapsedRealtime()

                    if (!policy.settled && source == MediaRecorder.AudioSource.VOICE_DOWNLINK) {
                        winDownSq += r * r; winDownN++
                        monitor?.let { m ->
                            val k = m.read(monBuf, 0, monBuf.size, AudioRecord.READ_NON_BLOCKING)
                            if (k > 0) { val u = AudioFrames.rms(monBuf, k).toDouble(); winUpSq += u * u; winUpN++ }
                        }
                        if (now - winStart >= policy.windowMs) {
                            val down = if (winDownN > 0) kotlin.math.sqrt(winDownSq / winDownN).toInt() else 0
                            val up = if (monitor != null && winUpN > 0) kotlin.math.sqrt(winUpSq / winUpN).toInt() else null
                            val d = policy.onWindow(down, up)
                            Log.i(TAG, "source window: downlink rms=$down uplink rms=${up ?: "-"} -> $d")
                            when (d) {
                                CaptureSourcePolicy.Decision.TRUST_DOWNLINK -> {
                                    monitor?.let { releaseRecord(it) }; monitor = null
                                }
                                CaptureSourcePolicy.Decision.SWITCH_TO_CALL -> {
                                    monitor?.let { releaseRecord(it) }; monitor = null
                                    val next = openRecord(ctx, MediaRecorder.AudioSource.VOICE_CALL)
                                    if (next != null) {
                                        releaseRecord(record!!)
                                        record = next
                                        source = MediaRecorder.AudioSource.VOICE_CALL
                                        preferVoiceCall = true
                                        Log.i(TAG, "switched capture to VOICE_CALL")
                                    } else {
                                        Log.i(TAG, "VOICE_CALL unavailable, staying on VOICE_DOWNLINK")
                                    }
                                }
                                CaptureSourcePolicy.Decision.KEEP -> Unit
                            }
                            winStart = now; winDownSq = 0.0; winDownN = 0; winUpSq = 0.0; winUpN = 0
                        }
                    }

                    if (now - lastModeCheck >= 1_000 && am != null) {
                        lastModeCheck = now
                        val mode = runCatching { am.mode }.getOrDefault(MODE_IN_CALL)
                        if (mode != MODE_IN_CALL) {
                            if (notInCallSince == 0L) notInCallSince = now
                            else if (now - notInCallSince >= NOT_IN_CALL_STOP_MS) { Log.i(TAG, "phone left the call (mode=$mode)"); break }
                        } else {
                            notInCallSince = 0L
                        }
                    }
                    if (now - statsAt >= STATS_EVERY_MS) {
                        val lvl = if (statsN > 0) kotlin.math.sqrt(statsSq / statsN).toInt() else 0
                        Log.i(TAG, "stats: source=${sourceName(source)} sent=$sent rms=$lvl rx=$received played=$played")
                        statsAt = now; statsSq = 0.0; statsN = 0
                    }
                }
            } catch (t: Throwable) {
                Log.w(TAG, "session failed: ${CallAudioProbe.describe(t)}")
            } finally {
                val wasAlive = alive
                alive = false
                if (wasAlive || out != null) runCatching { send(AudioFrames.TYPE_END) }
                monitor?.let { releaseRecord(it) }
                record?.let { releaseRecord(it) }
                runCatching { socket?.close() }
                runCatching { Log.i(TAG, "earpiece restore: ${CallVolumeGuard.restore(this, "session end", am)}") }
                sendKey.fill(0)
                val secs = (SystemClock.elapsedRealtime() - startAt) / 1000
                Log.i(TAG, "session end after ${secs}s sent=$sent rx=$received played=$played")
                synchronized(lock) { if (session === this) session = null }
            }
        }

        /** Mac -> Fold frames. The injection track is created on the first mic frame (the Mac sends them only with "Use Mac mic in calls"). */
        private fun runReceive(s: Socket, am: AudioManager?) {
            var track: AudioTrack? = null
            var trackTried = false
            try {
                val input = DataInputStream(BufferedInputStream(s.getInputStream()))
                var bad = 0
                while (alive) {
                    val env = AudioFrames.readEnvelope(input) ?: break
                    val f = AudioFrames.open(recvKey, env)
                    if (f == null) {
                        if (++bad > 5) { Log.i(TAG, "rx: frames fail to decrypt, closing"); break }
                        continue
                    }
                    when (f.type) {
                        AudioFrames.TYPE_PCM -> {
                            received++
                            if (!trackTried) {
                                trackTried = true
                                track = buildInjectionTrack(am)
                            }
                            val t = track
                            if (t != null && f.payload.isNotEmpty()) {
                                val w = t.write(f.payload, 0, f.payload.size and 1.inv(), AudioTrack.WRITE_NON_BLOCKING)
                                if (w > 0) played++
                            }
                        }
                        AudioFrames.TYPE_END -> { Log.i(TAG, "rx: end from Mac"); break }
                        else -> Unit
                    }
                }
            } catch (t: Throwable) {
                if (alive) Log.i(TAG, "rx closed: ${t.javaClass.simpleName}")
            } finally {
                track?.let { t -> runCatching { t.stop() }; runCatching { t.release() } }
                recvKey.fill(0)
                if (alive) stop("Mac closed the stream")
            }
        }

        /**
         * Experimental uplink injection: a voice-communication AudioTrack whose preferred device is the
         * TELEPHONY sink. Logs whether each step works. The Fold's own mic is not muted: on most HALs
         * setMicrophoneMute mutes the whole uplink, injected audio included, so the far end hears both.
         */
        private fun buildInjectionTrack(am: AudioManager?): AudioTrack? = try {
            val min = AudioTrack.getMinBufferSize(AudioFrames.SAMPLE_RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
            val track = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build(),
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setSampleRate(AudioFrames.SAMPLE_RATE)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .build(),
                )
                .setTransferMode(AudioTrack.MODE_STREAM)
                .setBufferSizeInBytes(maxOf(min, AudioFrames.FRAME_BYTES * 8))
                .build()
            val sink = am?.getDevices(AudioManager.GET_DEVICES_OUTPUTS)?.firstOrNull { it.type == AudioDeviceInfo.TYPE_TELEPHONY }
            val preferred = sink?.let { track.setPreferredDevice(it) }
            track.play()
            Log.i(
                TAG,
                "inject: track state=${track.state} playState=${track.playState} telephonySink=${sink != null} " +
                    "setPreferredDevice=$preferred routed=${track.routedDevice?.type}",
            )
            track
        } catch (t: Throwable) {
            Log.w(TAG, "inject: track failed ${CallAudioProbe.describe(t)}")
            null
        }
    }

    private fun openRecord(ctx: Context?, source: Int): AudioRecord? {
        val r = try {
            CallAudioProbe.buildCallRecord(ctx, source)
        } catch (t: Throwable) {
            Log.i(TAG, "open ${sourceName(source)}: ${CallAudioProbe.describe(t)}")
            return null
        }
        return try {
            if (r.state != AudioRecord.STATE_INITIALIZED) throw IllegalStateException("state=${r.state}")
            r.startRecording()
            if (r.recordingState != AudioRecord.RECORDSTATE_RECORDING) throw IllegalStateException("recordingState=${r.recordingState}")
            Log.i(TAG, "open ${sourceName(source)}: ok")
            r
        } catch (t: Throwable) {
            Log.i(TAG, "open ${sourceName(source)}: ${CallAudioProbe.describe(t)}")
            runCatching { r.release() }
            null
        }
    }

    private fun releaseRecord(r: AudioRecord) {
        runCatching { r.stop() }
        runCatching { r.release() }
    }

    private fun sourceName(source: Int) = when (source) {
        MediaRecorder.AudioSource.VOICE_DOWNLINK -> "VOICE_DOWNLINK"
        MediaRecorder.AudioSource.VOICE_UPLINK -> "VOICE_UPLINK"
        MediaRecorder.AudioSource.VOICE_CALL -> "VOICE_CALL"
        else -> "source$source"
    }
}
