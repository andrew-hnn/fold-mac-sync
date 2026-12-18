package io.github.andrewhnn.foldsync.wear

import kotlin.math.sqrt

/** Scores the last three seconds of 16 kHz PCM once a second. */
internal class SpeechProbe {
    data class Result(val speech: Boolean, val frames: Int, val speechFrames: Int, val modulation: Double)

    private data class Frame(val energy: Double, val crossings: Double, val pitchPeriod: Int)

    private val frames = ArrayDeque<Frame>()
    private val downsampled = DoubleArray(FRAME_SAMPLES / 4)
    private var untilCheck = 3 * FRAMES_PER_SECOND

    fun add(pcm: ShortArray): Result? {
        var power = 0.0
        var crossings = 0
        for (i in 1 until FRAME_SAMPLES) {
            val previous = pcm[i - 1].toInt()
            val sample = pcm[i].toInt()
            val difference = (sample - previous).toDouble()
            power += difference * difference
            if ((sample >= 0) != (previous >= 0)) crossings++
        }
        val energy = sqrt(power / FRAME_SAMPLES)
        val rate = crossings.toDouble() / FRAME_SAMPLES
        val pitchPeriod = if (energy > 60 && rate in 0.02..0.30) pitchPeriod(pcm) else 0
        if (frames.size == 3 * FRAMES_PER_SECOND) frames.removeFirst()
        frames.addLast(Frame(energy, rate, pitchPeriod))

        if (--untilCheck > 0) return null
        untilCheck = FRAMES_PER_SECOND
        val floor = frames.map { it.energy }.sorted()[frames.size / 5].coerceAtLeast(20.0)
        val mean = frames.sumOf { it.energy } / frames.size
        val modulation = if (mean > 0) {
            sqrt(frames.sumOf { (it.energy - mean) * (it.energy - mean) } / frames.size) / mean
        } else 0.0
        var speechFrames = 0
        val pitchPeriods = ArrayList<Int>()
        for (frame in frames) {
            if (frame.energy > floor * 3 && frame.crossings in 0.02..0.30) {
                speechFrames++
                if (frame.pitchPeriod > 0) pitchPeriods.add(frame.pitchPeriod)
            }
        }
        val speech = speechFrames * 100 >= frames.size * 20 &&
            pitchPeriods.size * 100 >= frames.size * 8 && modulation > 0.45 &&
            hasVariablePitch(pitchPeriods)
        return Result(speech, frames.size, speechFrames, modulation)
    }

    /** Rejects fixed-pitch sources even if their volume pulses. */
    private fun hasVariablePitch(periods: MutableList<Int>): Boolean {
        periods.sort()
        val edge = periods.size / 10
        return periods[periods.lastIndex - edge] - periods[edge] >= 2
    }

    /** Finds a vocal pitch period (80–400 Hz) in 4 kHz samples, or zero if none is clear. */
    private fun pitchPeriod(pcm: ShortArray): Int {
        for (i in downsampled.indices) {
            val j = i * 4
            downsampled[i] = (pcm[j] + pcm[j + 1] + pcm[j + 2] + pcm[j + 3]) / 4.0
        }
        val mean = downsampled.average()
        var previous = 0.0
        var beforePrevious = 0.0
        for (lag in 9..51) {
            var dot = 0.0
            var power = 0.0
            for (i in 0 until downsampled.size - lag) {
                val a = downsampled[i] - mean
                val b = downsampled[i + lag] - mean
                dot += a * b
                power += a * a + b * b
            }
            val correlation = if (power > 0) 2 * dot / power else 0.0
            if (lag >= 11 && previous >= 0.72 && previous > beforePrevious && previous >= correlation) {
                return lag - 1
            }
            beforePrevious = previous
            previous = correlation
        }
        return 0
    }

    companion object {
        const val SAMPLE_RATE = 16_000
        const val FRAME_MS = 20
        const val FRAME_SAMPLES = SAMPLE_RATE * FRAME_MS / 1000
        private const val FRAMES_PER_SECOND = 1000 / FRAME_MS
    }
}
