package io.github.andrewhnn.foldsync.wear

import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaFormat
import android.media.MediaMuxer
import android.os.SystemClock
import java.io.Closeable
import java.io.File
import java.nio.ByteOrder

/** Encodes mono PCM as a standalone Ogg/Opus chunk. */
internal class OpusChunk(file: File) : Closeable {
    private val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_OPUS)
    private val muxer: MediaMuxer
    private val info = MediaCodec.BufferInfo()
    private var track = -1
    private var samples = 0L
    private var wroteAudio = false

    init {
        try {
            val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_OPUS, SpeechProbe.SAMPLE_RATE, 1)
            format.setInteger(MediaFormat.KEY_BIT_RATE, 16_000)
            format.setInteger(MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()
            muxer = MediaMuxer(file.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_OGG)
        } catch (e: Exception) {
            codec.release()
            throw e
        }
    }

    fun write(pcm: ShortArray) {
        val slot = inputSlot()
        checkNotNull(codec.getInputBuffer(slot)).order(ByteOrder.nativeOrder()).asShortBuffer().put(pcm)
        codec.queueInputBuffer(slot, 0, pcm.size * Short.SIZE_BYTES, timestamp(), 0)
        samples += pcm.size
        while (drain(0) != MediaCodec.INFO_TRY_AGAIN_LATER) { /* Drain available output. */ }
    }

    fun finish(): Boolean {
        if (samples == 0L) return false
        codec.queueInputBuffer(inputSlot(), 0, 0, timestamp(), MediaCodec.BUFFER_FLAG_END_OF_STREAM)
        val deadline = SystemClock.elapsedRealtime() + TIMEOUT_MS
        while (drain(WAIT_US) != MediaCodec.BUFFER_FLAG_END_OF_STREAM) {
            check(SystemClock.elapsedRealtime() < deadline) { "Opus encoder did not finish" }
        }
        if (!wroteAudio) return false
        muxer.stop()
        return true
    }

    private fun timestamp() = samples * 1_000_000 / SpeechProbe.SAMPLE_RATE

    private fun inputSlot(): Int {
        val deadline = SystemClock.elapsedRealtime() + TIMEOUT_MS
        while (true) {
            val slot = codec.dequeueInputBuffer(WAIT_US)
            if (slot >= 0) return slot
            drain(0)
            check(SystemClock.elapsedRealtime() < deadline) { "Opus encoder did not accept input" }
        }
    }

    private fun drain(waitUs: Long): Int {
        val slot = codec.dequeueOutputBuffer(info, waitUs)
        if (slot == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
            track = muxer.addTrack(codec.outputFormat)
            muxer.start()
        }
        if (slot < 0) return slot
        val flags = info.flags
        try {
            if (info.size > 0 && flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                muxer.writeSampleData(track, checkNotNull(codec.getOutputBuffer(slot)), info)
                wroteAudio = true
            }
        } finally {
            codec.releaseOutputBuffer(slot, false)
        }
        return if (flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0
    }

    override fun close() {
        try {
            codec.release()
        } finally {
            muxer.release()
        }
    }

    private companion object {
        const val WAIT_US = 10_000L
        const val TIMEOUT_MS = 2_000L
    }
}
