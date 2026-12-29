package io.github.andrewhnn.agent

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.sqrt

/** Records a request until the user stops talking. */
object Mic {
    const val RATE = 16_000
    /** True while [listen] records, so that nothing else does. */
    val busy: StateFlow<Boolean> get() = recording
    private val recording = MutableStateFlow(false)
    /** A new recording waits until the one before has let go of the microphone. */
    private val one = Mutex()

    /**
     * A WAV clip, or null when nobody spoke. [level] gets the loudness, 0 to 1, about ten times a second. [enough] is true once the
     * user says they are done. Needs the microphone permission.
     */
    @SuppressLint("MissingPermission")
    suspend fun listen(level: (Float) -> Unit, enough: () -> Boolean): ByteArray? = one.withLock { withContext(Dispatchers.IO) {
        val size = maxOf(AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT), RATE * 2)
        val recorder = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, size)
        recording.value = true
        try {
            recorder.startRecording()
            val pcm = ByteArrayOutputStream()
            val part = ShortArray(RATE * PART_MS / 1_000)
            val pause = Pause()
            var over = false
            while (!over && !enough()) {
                ensureActive()
                val n = recorder.read(part, 0, part.size)
                if (n <= 0) error("Recording failed ($n)")
                val bytes = ByteBuffer.allocate(n * 2).order(ByteOrder.LITTLE_ENDIAN)
                var sum = 0.0
                for (i in 0 until n) { bytes.putShort(part[i]); sum += part[i].toDouble() * part[i] }
                pcm.write(bytes.array())
                val loud = sqrt(sum / n).toFloat()
                level((loud / 4_000f).coerceIn(0f, 1f))
                over = pause.after(loud)
            }
            if (pause.spoke || enough()) wav(pcm.toByteArray()) else null
        } finally {
            recorder.release()
            recording.value = false
        }
    } }

    /** [pcm] is mono and 16-bit. */
    fun wav(pcm: ByteArray, rate: Int = RATE): ByteArray {
        val b = ByteBuffer.allocate(44 + pcm.size).order(ByteOrder.LITTLE_ENDIAN)
        b.put("RIFF".toByteArray()).putInt(36 + pcm.size).put("WAVE".toByteArray())
        b.put("fmt ".toByteArray()).putInt(16).putShort(1).putShort(1).putInt(rate).putInt(rate * 2).putShort(2).putShort(16)
        b.put("data".toByteArray()).putInt(pcm.size).put(pcm)
        return b.array()
    }

    private const val PART_MS = 100
}
