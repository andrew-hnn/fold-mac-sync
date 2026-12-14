package com.henry.kite.capture

import android.media.projection.MediaProjection
import android.util.Log
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlin.concurrent.thread

/**
 * Captures playback audio and emits ALAC frames (ct=2, 352 samples per frame).
 *
 * The legacy AirPlay receivers this app targets validate each ELD frame against
 * the header Apple's encoder emits (first byte 0x8c-0x8e/0x80-0x82) and drop
 * frames produced by other encoders — Android's AAC encoder fails that check.
 * ALAC frames start with the channel-pair element (0x20), which every receiver
 * accepts, and the encoder here is pure software (see [AlacEncoder]), so no
 * device codec capability is involved.
 *
 * PCM comes from [input]: the projection's playback capture, or a pipe from a
 * shell-side output capture. Reading is synchronous: ALAC encodes in tens of
 * microseconds per frame, well within the 8 ms a 352-sample frame allows.
 */
class AlacAudioEncoder(private val input: PcmInputOpener) : AudioFrameSource {

    constructor(projection: MediaProjection) : this(projectionPcmInput(projection, SAMPLE_RATE, CHANNELS))

    private val encoder = AlacEncoder()
    private var opened: PcmInput? = null

    @Volatile
    private var isCapturing = false

    override fun frames(): Flow<EncodedAudioFrame> = callbackFlow {
        isCapturing = true
        val pcmInput = input.open()
        opened = pcmInput

        val reader = thread(name = "kite-alac-reader") {
            val frameBytes = FRAME_SAMPLES * CHANNELS * 2
            val pcm = ByteArray(frameBytes)
            val frame = ByteArray(AlacEncoder.MAX_FRAME_BYTES)
            var samplesSubmitted = 0L
            var filled = 0
            while (isCapturing) {
                val read = try {
                    pcmInput.read(pcm, filled, frameBytes - filled)
                } catch (e: Exception) {
                    Log.w(TAG, "PCM read failed", e)
                    break
                }
                if (read < 0) break
                // Pipes return short reads; only whole 352-sample frames are encoded.
                filled += read
                if (filled < frameBytes) continue
                filled = 0

                val encoded = encoder.encode(frame, pcm)
                val data = frame.copyOf(encoded)
                val timestampUs = samplesSubmitted * 1_000_000L / SAMPLE_RATE
                samplesSubmitted += FRAME_SAMPLES
                if (trySend(EncodedAudioFrame(data, timestampUs, false)).isClosed) break
            }
            close()
        }

        awaitClose {
            isCapturing = false
            runCatching { pcmInput.close() }
            opened = null
            runCatching { reader.join(500) }
        }
    }

    override fun close() {
        isCapturing = false
        runCatching { opened?.close() }
        opened = null
    }

    private companion object {
        const val TAG = "AlacAudioEncoder"
        const val SAMPLE_RATE = 44_100
        const val CHANNELS = 2
        const val FRAME_SAMPLES = AlacEncoder.FRAME_SAMPLES
    }
}
