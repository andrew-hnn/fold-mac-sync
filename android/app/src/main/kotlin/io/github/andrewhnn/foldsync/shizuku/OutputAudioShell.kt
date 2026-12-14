package io.github.andrewhnn.foldsync.shizuku

import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.ParcelFileDescriptor
import android.util.Log
import java.io.IOException

/**
 * Shell side of AirPlay audio, written as 16-bit stereo PCM into a pipe the app reads. Two sources:
 *  - whole output: REMOTE_SUBMIX (CAPTURE_AUDIO_OUTPUT, held by shell). Like scrcpy's default audio source,
 *    playback leaves the Fold's speaker, and the Fold's media volume still scales what is captured.
 *  - one app: an AudioPolicy loopback mix matching its uid (MODIFY_AUDIO_ROUTING, held by shell). Only that
 *    app's playback leaves the speaker, captured before volume (fixed level), so the receiver sets loudness.
 * One stream at a time; a new start replaces the old.
 */
internal object OutputAudioShell {
    private const val TAG = "FoldSyncAirPlay"
    /** About 23 ms of 44.1 kHz stereo: small enough to keep latency down. */
    private const val CHUNK_BYTES = 4096

    private val lock = Any()
    private var worker: Thread? = null
    @Volatile private var running = false

    /**
     * Starts capture at [sampleRate] Hz of the whole output, or of [uid]'s playback alone when [uid] > 0.
     * Returns the pipe's read end, or null with the reason logged.
     */
    fun start(sampleRate: Int, uid: Int = -1): ParcelFileDescriptor? = synchronized(lock) {
        stopLocked()
        val source = try {
            if (uid > 0) AppAudioMix.open(sampleRate, uid) else Source(open(sampleRate)) {}
        } catch (t: Throwable) {
            Log.w(TAG, "output audio (uid=$uid): ${CallAudioProbe.describe(t)}")
            return null
        }
        val pipe = ParcelFileDescriptor.createPipe()
        running = true
        worker = Thread({ pump(source, pipe[1]) }, "foldsync-output-audio").apply { start() }
        Log.i(TAG, "output audio: capturing ${sampleRate}Hz stereo from ${if (uid > 0) "uid $uid" else "REMOTE_SUBMIX"}")
        pipe[0]
    }

    /** A started recorder and what to undo when it ends (the app mix's policy). */
    class Source(val record: AudioRecord, val release: () -> Unit)

    fun stop() = synchronized(lock) { stopLocked() }

    private fun stopLocked() {
        running = false
        worker?.let { runCatching { it.join(1_000) } }
        worker = null
    }

    private fun open(sampleRate: Int): AudioRecord {
        val ctx = CallAudioProbe.shellContext()
        val format = AudioFormat.Builder()
            .setSampleRate(sampleRate)
            .setChannelMask(AudioFormat.CHANNEL_IN_STEREO)
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .build()
        val min = AudioRecord.getMinBufferSize(sampleRate, AudioFormat.CHANNEL_IN_STEREO, AudioFormat.ENCODING_PCM_16BIT)
        val builder = AudioRecord.Builder()
            .setAudioSource(MediaRecorder.AudioSource.REMOTE_SUBMIX)
            .setAudioFormat(format)
            .setBufferSizeInBytes(maxOf(min, sampleRate * 4 / 5))
        if (ctx != null) builder.setContext(ctx)
        val record = builder.build()
        try {
            check(record.state == AudioRecord.STATE_INITIALIZED) { "state=${record.state}" }
            record.startRecording()
            check(record.recordingState == AudioRecord.RECORDSTATE_RECORDING) { "recordingState=${record.recordingState}" }
        } catch (t: Throwable) {
            runCatching { record.release() }
            throw t
        }
        return record
    }

    /** Copies PCM into the pipe until stopped or the app closes its end. */
    private fun pump(source: Source, sink: ParcelFileDescriptor) {
        val record = source.record
        runCatching { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_URGENT_AUDIO) }
        val buffer = ByteArray(CHUNK_BYTES)
        try {
            ParcelFileDescriptor.AutoCloseOutputStream(sink).use { out ->
                while (running) {
                    val n = record.read(buffer, 0, buffer.size, AudioRecord.READ_BLOCKING)
                    if (n < 0) {
                        Log.w(TAG, "output audio: read error $n")
                        break
                    }
                    if (n > 0) out.write(buffer, 0, n)
                }
            }
        } catch (e: IOException) {
            Log.i(TAG, "output audio: reader closed")
        } finally {
            runCatching { record.stop() }
            runCatching { record.release() }
            runCatching { source.release() }
            running = false
            Log.i(TAG, "output audio: stopped")
        }
    }
}
