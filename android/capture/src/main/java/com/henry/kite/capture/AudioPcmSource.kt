package com.henry.kite.capture

import android.media.projection.MediaProjection
import android.os.Process
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.isActive
import java.io.Closeable

/**
 * Emits raw playback-audio PCM chunks (little-endian 16-bit, stereo).
 *
 * The RAOP (classic AirPlay) path needs uncompressed L16 audio rather than the
 * AAC-ELD the mirroring path encodes, so this is [AudioEncoder]'s capture half
 * without the codec. Chunks come out at exactly [chunkBytes] so the packetiser
 * downstream never has to re-buffer.
 *
 * PCM comes from [input]: a MediaProjection playback capture (only
 * USAGE_MEDIA/GAME, apps that forbid capture stay silent) or a pipe from
 * a shell-side output capture.
 */
class AudioPcmSource(
    private val input: PcmInputOpener,
    private val format: AudioFormat = AudioFormat(),
    private val chunkBytes: Int,
) : Closeable {

    constructor(projection: MediaProjection, format: AudioFormat = AudioFormat(), chunkBytes: Int) :
        this(projectionPcmInput(projection, format.sampleRate, format.channelCount), format, chunkBytes)

    private var opened: PcmInput? = null

    @Volatile
    private var isCapturing = false

    fun frames(): Flow<ByteArray> = callbackFlow {
        val pcm = input.open()
        opened = pcm
        // Real-time audio: keep this pooled IO thread ahead of the app's other work while it reads.
        val previousPriority = runCatching { Process.getThreadPriority(Process.myTid()) }.getOrNull()
        runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO) }
        try {
            isCapturing = true
            Log.i(
                TAG,
                "Capturing PCM ${format.sampleRate}Hz x${format.channelCount}, $chunkBytes-byte chunks",
            )
            val buffer = ByteArray(chunkBytes)
            var offset = 0
            // isActive, because a receiver that leaves only cancels the collector, which waits for this loop.
            while (isCapturing && isActive) {
                val read = pcm.read(buffer, offset, buffer.size - offset)
                if (read < 0) break
                offset += read
                if (offset == buffer.size) {
                    trySend(buffer.copyOf())
                    offset = 0
                }
            }
            close()
        } catch (e: Exception) {
            Log.e(TAG, "PCM capture failed", e)
            close(e)
        } finally {
            previousPriority?.let { runCatching { Process.setThreadPriority(it) } }
        }

        awaitClose {
            isCapturing = false
            runCatching { pcm.close() }
            opened = null
        }
    }.flowOn(Dispatchers.IO)

    override fun close() {
        isCapturing = false
        runCatching { opened?.close() }
        opened = null
    }

    private companion object {
        const val TAG = "AudioPcmSource"
    }
}
