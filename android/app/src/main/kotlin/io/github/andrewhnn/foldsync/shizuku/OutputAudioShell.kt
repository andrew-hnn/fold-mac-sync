package io.github.andrewhnn.foldsync.shizuku

import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.ParcelFileDescriptor
import android.util.Log
import java.io.IOException

/**
 * Shell side of AirPlay audio: records the whole audio output from REMOTE_SUBMIX (CAPTURE_AUDIO_OUTPUT, held by
 * shell) and writes 16-bit stereo PCM into a pipe the app reads. Like scrcpy's default audio source, playback
 * leaves the Fold's speaker while this runs, and the Fold's media volume still scales what is captured, so the
 * phone's own volume keys set the loudness on the receiver. One stream at a time; a new start replaces the old.
 */
internal object OutputAudioShell {
    private const val TAG = "FoldSyncAirPlay"
    /** About 23 ms of 44.1 kHz stereo: small enough to keep latency down. */
    private const val CHUNK_BYTES = 4096

    private val lock = Any()
    private var worker: Thread? = null
    @Volatile private var running = false

    /** Starts capture at [sampleRate] Hz; returns the pipe's read end, or null with the reason logged. */
    fun start(sampleRate: Int): ParcelFileDescriptor? = synchronized(lock) {
        stopLocked()
        val record = try {
            open(sampleRate)
        } catch (t: Throwable) {
            Log.w(TAG, "output audio: ${CallAudioProbe.describe(t)}")
            return null
        }
        val pipe = ParcelFileDescriptor.createPipe()
        running = true
        worker = Thread({ pump(record, pipe[1]) }, "foldsync-output-audio").apply { start() }
        Log.i(TAG, "output audio: capturing ${sampleRate}Hz stereo from REMOTE_SUBMIX")
        pipe[0]
    }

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
    private fun pump(record: AudioRecord, sink: ParcelFileDescriptor) {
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
            running = false
            Log.i(TAG, "output audio: stopped")
        }
    }
}
