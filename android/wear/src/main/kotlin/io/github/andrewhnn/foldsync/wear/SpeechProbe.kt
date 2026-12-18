package io.github.andrewhnn.foldsync.wear

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Listens for [ms] on raw 16 kHz PCM (no encoder, no file) and decides whether it sounds like speech.
 * Per 20 ms frame: RMS of the high-passed signal (cuts rumble and hum) against a floor learnt from the quietest
 * frames of the probe itself, and the zero-crossing rate (voice 0.02..0.3; hiss is higher, hum lower).
 * Speech then needs enough speech-like frames AND a bursty energy envelope (words and pauses), not a steady drone.
 */
object SpeechProbe {
    data class Result(val speech: Boolean, val frames: Int, val speechFrames: Int, val modulation: Double)

    private const val RATE = 16_000
    private const val FRAME = 320 // 20 ms

    @SuppressLint("MissingPermission")
    fun run(ms: Long, shouldStop: () -> Boolean = { false }): Result {
        val min = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val rec = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, RATE, AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT, maxOf(min, FRAME * 2 * 8))
        val energy = ArrayList<Double>(); val zcr = ArrayList<Double>()
        try {
            rec.startRecording()
            val buf = ShortArray(FRAME)
            val end = System.currentTimeMillis() + ms
            while (System.currentTimeMillis() < end && !shouldStop()) {
                var n = 0
                while (n < FRAME) { val r = rec.read(buf, n, FRAME - n); if (r <= 0) return Result(false, energy.size, 0, 0.0); n += r }
                var prev = buf[0].toInt(); var sum = 0.0; var cross = 0
                for (i in 1 until FRAME) {
                    val x = buf[i].toInt(); val d = (x - prev).toDouble() // first difference = high-pass
                    sum += d * d
                    if ((x >= 0) != (prev >= 0)) cross++
                    prev = x
                }
                energy += sqrt(sum / FRAME); zcr += cross.toDouble() / FRAME
            }
        } finally { runCatching { rec.stop() }; rec.release() }
        return decide(energy, zcr)
    }

    internal fun decide(energy: List<Double>, zcr: List<Double>): Result {
        if (energy.size < 20) return Result(false, energy.size, 0, 0.0)
        val sorted = energy.sorted()
        val floor = sorted[energy.size / 5].coerceAtLeast(20.0) // 20th percentile = the room
        val bar = floor * 3.0
        var speech = 0
        for (i in energy.indices) if (energy[i] > bar && zcr[i] in 0.02..0.30) speech++
        val mean = energy.average()
        val sd = sqrt(energy.sumOf { (it - mean) * (it - mean) } / energy.size)
        val mod = if (mean > 0) sd / mean else 0.0
        // A steady fan or TV bed has small modulation; speech and pauses give a spread-out envelope.
        val ok = speech * 100 >= energy.size * 20 && mod > 0.45 && mean > 40
        return Result(ok, energy.size, speech, mod)
    }
}
