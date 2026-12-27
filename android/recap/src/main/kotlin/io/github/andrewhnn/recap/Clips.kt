package io.github.andrewhnn.recap

import android.util.Log
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Turns a recording's Ogg chunks into the 30 s, 16 kHz mono 16-bit WAV clips the model service takes. */
object Clips {
    private const val TAG = "RecapClips"
    const val CLIP_SEC = 30

    /** Clips for these chunks only, so a long recording is never decoded all at once. */
    fun wavs(chunks: List<File>): List<ByteArray> {
        val pcm = ByteArrayOutputStream()
        for (f in chunks) runCatching { OpusDecoder.decodeTo(f, pcm) }.onFailure { Log.w(TAG, "decode ${f.name}", it) }
        val all = pcm.toByteArray()
        val step = OpusDecoder.RATE * 2 * CLIP_SEC
        return (all.indices step step).map { wav(all, it, minOf(step, all.size - it)) }
            .filter { it.size > 44 + OpusDecoder.RATE } // skip a tail under half a second
    }

    private fun wav(pcm: ByteArray, off: Int, len: Int): ByteArray {
        val b = ByteBuffer.allocate(44 + len).order(ByteOrder.LITTLE_ENDIAN)
        b.put("RIFF".toByteArray()).putInt(36 + len).put("WAVE".toByteArray())
        b.put("fmt ".toByteArray()).putInt(16).putShort(1).putShort(1)
            .putInt(OpusDecoder.RATE).putInt(OpusDecoder.RATE * 2).putShort(2).putShort(16)
        b.put("data".toByteArray()).putInt(len).put(pcm, off, len)
        return b.array()
    }
}
