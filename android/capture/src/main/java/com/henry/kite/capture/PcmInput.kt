package com.henry.kite.capture

import android.annotation.SuppressLint
import android.media.AudioAttributes
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.projection.MediaProjection
import java.io.Closeable
import java.io.InputStream
import android.media.AudioFormat as AndroidAudioFormat

/** A blocking source of 16-bit little-endian stereo PCM; read returns the bytes read or -1 at the end. */
interface PcmInput : Closeable {
    fun read(buffer: ByteArray, offset: Int, length: Int): Int
}

/** Opens a fresh [PcmInput] each time capture starts. */
fun interface PcmInputOpener {
    fun open(): PcmInput
}

/** PCM from an already-running stream, such as a pipe from a capture process. */
class StreamPcmInput(private val stream: InputStream, private val onClose: () -> Unit = {}) : PcmInput {
    override fun read(buffer: ByteArray, offset: Int, length: Int): Int = stream.read(buffer, offset, length)

    override fun close() {
        runCatching { stream.close() }
        onClose()
    }
}

/**
 * Playback capture through a MediaProjection grant: only USAGE_MEDIA/GAME audio, apps that forbid capture stay
 * silent, and the phone keeps playing through its own speaker.
 */
fun projectionPcmInput(projection: MediaProjection, sampleRate: Int, channelCount: Int = 2): PcmInputOpener =
    PcmInputOpener { ProjectionPcmInput(projection, sampleRate, channelCount) }

private class ProjectionPcmInput(projection: MediaProjection, sampleRate: Int, channelCount: Int) : PcmInput {
    private val record: AudioRecord

    init {
        val channelMask = if (channelCount == 1) {
            AndroidAudioFormat.CHANNEL_IN_MONO
        } else {
            AndroidAudioFormat.CHANNEL_IN_STEREO
        }
        val config = AudioPlaybackCaptureConfiguration.Builder(projection)
            .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
            .addMatchingUsage(AudioAttributes.USAGE_GAME)
            .build()
        val format = AndroidAudioFormat.Builder()
            .setEncoding(AndroidAudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(sampleRate)
            .setChannelMask(channelMask)
            .build()
        val minBuffer = AudioRecord.getMinBufferSize(sampleRate, channelMask, AndroidAudioFormat.ENCODING_PCM_16BIT)
            .coerceAtLeast(MIN_BUFFER_FLOOR_BYTES)
        @SuppressLint("MissingPermission") // Playback capture is authorised by the projection.
        val built = AudioRecord.Builder()
            .setAudioPlaybackCaptureConfig(config)
            .setAudioFormat(format)
            .setBufferSizeInBytes(minBuffer * BUFFER_SLACK)
            .build()
        record = built
        record.startRecording()
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int = record.read(buffer, offset, length)

    override fun close() {
        runCatching { record.stop() }
        runCatching { record.release() }
    }

    private companion object {
        const val MIN_BUFFER_FLOOR_BYTES = 4 * 1024
        const val BUFFER_SLACK = 4
    }
}
