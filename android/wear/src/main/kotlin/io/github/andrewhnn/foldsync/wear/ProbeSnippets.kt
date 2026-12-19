package io.github.andrewhnn.foldsync.wear

import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder.LITTLE_ENDIAN
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

internal class ProbeSnippets {
    @Synchronized
    fun save(dir: File, capturedAt: Long, result: SpeechProbe.Result, pcm: ShortArray): File {
        val timestamp = TIMESTAMP.format(Instant.ofEpochMilli(capturedAt))
        val decision = when {
            result.speech -> "accepted"
            result.rejectedMusic -> "rejected-music"
            else -> "rejected"
        }
        val dest = File(dir, "${timestamp}_${decision}_f${result.speechFrames}of${result.frames}_rms${result.level}.wav")
        dir.mkdirs()
        val temp = File.createTempFile("snippet-", ".part", dir)
        try {
            temp.writeBytes(wav(pcm))
            if (!temp.renameTo(dest)) throw IOException("Could not publish ${dest.name}")
            dir.listFiles { file -> file.isFile && file.extension == "wav" }.orEmpty()
                .sortedByDescending { it.name }.drop(40).forEach { it.delete() }
            return dest
        } finally {
            temp.delete()
        }
    }

    private fun wav(pcm: ShortArray): ByteArray {
        val dataSize = pcm.size * Short.SIZE_BYTES
        val buffer = ByteBuffer.allocate(44 + dataSize).order(LITTLE_ENDIAN)
        buffer.put("RIFF".toByteArray()).putInt(36 + dataSize)
        buffer.put("WAVEfmt ".toByteArray()).putInt(16)
        buffer.putShort(1).putShort(1)
        buffer.putInt(SpeechProbe.SAMPLE_RATE).putInt(SpeechProbe.SAMPLE_RATE * Short.SIZE_BYTES)
        buffer.putShort(Short.SIZE_BYTES.toShort()).putShort(16)
        buffer.put("data".toByteArray()).putInt(dataSize)
        buffer.asShortBuffer().put(pcm)
        return buffer.array()
    }

    private companion object {
        val TIMESTAMP = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss", Locale.US).withZone(ZoneOffset.UTC)
    }
}
