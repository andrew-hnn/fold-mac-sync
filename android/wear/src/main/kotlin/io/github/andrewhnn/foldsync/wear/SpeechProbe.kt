package io.github.andrewhnn.foldsync.wear

import com.konovalov.vad.webrtc.Vad
import com.konovalov.vad.webrtc.VadWebRTC
import com.konovalov.vad.webrtc.config.FrameSize
import com.konovalov.vad.webrtc.config.Mode
import com.konovalov.vad.webrtc.config.SampleRate
import java.io.Closeable
import kotlin.math.sqrt

/** Scores the last three seconds of 16 kHz PCM once a second. */
internal class SpeechProbe(
    useWebRtc: Boolean,
    private val onVadFailure: (Throwable) -> Unit,
) : Closeable {
    data class Result(val speech: Boolean, val frames: Int, val speechFrames: Int)

    private class Frame {
        var voiced = false
        var energy = 0.0
        var crossings = 0.0
        var pitchPeriod = 0
    }

    private val frames = Array(WINDOW_FRAMES) { Frame() }
    private val downsampled = DoubleArray(FRAME_SAMPLES / 4)
    private val energies = DoubleArray(WINDOW_FRAMES)
    private val pitchPeriods = IntArray(WINDOW_FRAMES)
    private var nextFrame = 0
    private var untilCheck = WINDOW_FRAMES

    private var vad: VadWebRTC? = if (useWebRtc) tryVad {
        Vad.builder()
            .setSampleRate(SampleRate.SAMPLE_RATE_16K)
            .setFrameSize(FrameSize.FRAME_SIZE_320)
            .setMode(Mode.VERY_AGGRESSIVE)
            .setSpeechDurationMs(0)
            .setSilenceDurationMs(0)
            .build()
    } else null

    fun add(pcm: ShortArray): Result? {
        val frame = frames[nextFrame]
        nextFrame = (nextFrame + 1) % WINDOW_FRAMES
        vad?.let { engine ->
            val voiced = tryVad { engine.isSpeech(pcm) }
            if (voiced == null) close() else frame.voiced = voiced
        }
        // Keep a full heuristic window ready if WebRTC fails mid-probe.
        updateHeuristic(frame, pcm)

        if (--untilCheck > 0) return null
        untilCheck = FRAMES_PER_SECOND
        if (vad == null) return heuristicResult()
        val speechFrames = frames.count { it.voiced }
        return Result(meetsSpeechThreshold(speechFrames), WINDOW_FRAMES, speechFrames)
    }

    private inline fun <T> tryVad(block: () -> T): T? = try {
        block()
    } catch (e: LinkageError) {
        onVadFailure(e)
        null
    } catch (e: Exception) {
        onVadFailure(e)
        null
    }

    override fun close() {
        val engine = vad ?: return
        vad = null
        tryVad { engine.close() }
    }

    private fun updateHeuristic(frame: Frame, pcm: ShortArray) {
        var power = 0.0
        var crossings = 0
        for (i in 1 until FRAME_SAMPLES) {
            val previous = pcm[i - 1].toInt()
            val sample = pcm[i].toInt()
            val difference = (sample - previous).toDouble()
            power += difference * difference
            if ((sample >= 0) != (previous >= 0)) crossings++
        }
        frame.energy = sqrt(power / FRAME_SAMPLES)
        frame.crossings = crossings.toDouble() / FRAME_SAMPLES
        frame.pitchPeriod = if (frame.energy > 60 && frame.crossings in 0.02..0.30) pitchPeriod(pcm) else 0
    }

    private fun heuristicResult(): Result {
        for (i in frames.indices) energies[i] = frames[i].energy
        energies.sort()
        val floor = energies[WINDOW_FRAMES / 5].coerceAtLeast(20.0)
        val mean = frames.sumOf { it.energy } / WINDOW_FRAMES
        val modulation = if (mean > 0) {
            sqrt(frames.sumOf { (it.energy - mean) * (it.energy - mean) } / WINDOW_FRAMES) / mean
        } else 0.0
        var speechFrames = 0
        var pitchedFrames = 0
        for (frame in frames) {
            if (frame.energy > floor * 3 && frame.crossings in 0.02..0.30) {
                speechFrames++
                if (frame.pitchPeriod > 0) pitchPeriods[pitchedFrames++] = frame.pitchPeriod
            }
        }
        val speech = meetsSpeechThreshold(speechFrames) &&
            pitchedFrames * 100 >= WINDOW_FRAMES * 8 && modulation > 0.45 &&
            hasVariablePitch(pitchedFrames)
        return Result(speech, WINDOW_FRAMES, speechFrames)
    }

    private fun meetsSpeechThreshold(speechFrames: Int) =
        speechFrames * 100 >= WINDOW_FRAMES * MIN_SPEECH_PERCENT

    /** Rejects fixed-pitch sources even if their volume pulses. */
    private fun hasVariablePitch(pitchedFrames: Int): Boolean {
        pitchPeriods.sort(toIndex = pitchedFrames)
        val edge = pitchedFrames / 10
        return pitchPeriods[pitchedFrames - 1 - edge] - pitchPeriods[edge] >= 2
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
        private const val WINDOW_FRAMES = 3 * FRAMES_PER_SECOND
        private const val MIN_SPEECH_PERCENT = 20
    }
}
