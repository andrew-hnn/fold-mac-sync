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
    data class Result(
        val speech: Boolean,
        val frames: Int,
        val speechFrames: Int,
        val level: Int,
        val rejectedMusic: Boolean = false,
    )

    private class Frame {
        var voiced = false
        var rms = 0.0
        var energy = 0.0
        var crossings = 0.0
        var pitchPeriod = 0
    }

    private val frames = Array(WINDOW_FRAMES) { Frame() }
    private val pcmWindow = ShortArray(WINDOW_FRAMES * FRAME_SAMPLES)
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

    fun add(pcm: ShortArray, capture: Boolean = false): Result? {
        val frame = frames[nextFrame]
        if (capture || vad != null) pcm.copyInto(pcmWindow, nextFrame * FRAME_SAMPLES)
        nextFrame = (nextFrame + 1) % WINDOW_FRAMES
        vad?.let { engine ->
            val voiced = tryVad { engine.isSpeech(pcm) }
            if (voiced == null) close() else frame.voiced = voiced
        }
        // Keep a full heuristic window ready if WebRTC fails mid-probe.
        updateHeuristic(frame, pcm)

        if (--untilCheck > 0) return null
        untilCheck = FRAMES_PER_SECOND
        return evaluate()
    }

    fun snapshotPcm(): ShortArray = ShortArray(pcmWindow.size).also { snapshot ->
        val offset = nextFrame * FRAME_SAMPLES
        pcmWindow.copyInto(snapshot, startIndex = offset)
        pcmWindow.copyInto(snapshot, pcmWindow.size - offset, endIndex = offset)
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
        var pcmPower = pcm[0].toDouble() * pcm[0]
        var crossings = 0
        for (i in 1 until FRAME_SAMPLES) {
            val previous = pcm[i - 1].toInt()
            val sample = pcm[i].toInt()
            val difference = (sample - previous).toDouble()
            power += difference * difference
            pcmPower += sample.toDouble() * sample
            if ((sample >= 0) != (previous >= 0)) crossings++
        }
        frame.energy = sqrt(power / FRAME_SAMPLES)
        frame.rms = sqrt(pcmPower / FRAME_SAMPLES)
        frame.crossings = crossings.toDouble() / FRAME_SAMPLES
        frame.pitchPeriod = if (vad == null && frame.energy > 60 && frame.crossings in 0.02..0.30) pitchPeriod(pcm) else 0
    }

    private fun evaluate(): Result {
        for (i in frames.indices) energies[i] = frames[i].rms
        energies.sort()
        val minLevel = maxOf(MIN_SPEECH_RMS, energies[WINDOW_FRAMES / 5] * ROOM_FLOOR_MULTIPLIER)
        val useHeuristic = vad == null
        val heuristicFloor = if (useHeuristic) heuristicFloor() else 0.0
        var speechFrames = 0
        var pitchedFrames = 0
        for (frame in frames) {
            if (frame.rms < minLevel) continue
            val voiced = if (useHeuristic) {
                frame.energy > heuristicFloor * 3 && frame.crossings in 0.02..0.30
            } else frame.voiced
            if (!voiced) continue
            energies[speechFrames++] = frame.rms
            if (frame.pitchPeriod > 0) pitchPeriods[pitchedFrames++] = frame.pitchPeriod
        }
        energies.sort(toIndex = speechFrames)
        val level = if (speechFrames == 0) 0 else
            ((energies[(speechFrames - 1) / 2] + energies[speechFrames / 2]) / 2).toInt()
        val speech = meetsSpeechThreshold(speechFrames) && (!useHeuristic ||
            (pitchedFrames * 100 >= WINDOW_FRAMES * 8 && hasVariablePitch(pitchedFrames) && hasModulation()))
        val music = speech && !useHeuristic && isMusicLike(minLevel)
        return Result(speech && !music, WINDOW_FRAMES, speechFrames, level, music)
    }

    /** Walk the ring oldest first. Count a trough only after RMS rebounds from a substantial drop. */
    private fun isMusicLike(minLevel: Double): Boolean {
        val mean = frames.sumOf { it.rms } / WINDOW_FRAMES
        var variance = 0.0
        var peak = frames[nextFrame].rms
        var trough = peak
        var falling = false
        var dips = 0
        var lastDip = -1
        var shortest = WINDOW_FRAMES
        var longest = 0
        var pairs = 0
        var steadyPairs = 0
        var run = 0
        var stablePairs = 0
        var previous = 0
        for (i in frames.indices) {
            val index = (nextFrame + i) % WINDOW_FRAMES
            val frame = frames[index]
            val rms = frame.rms
            variance += (rms - mean) * (rms - mean)
            if (!falling) {
                peak = maxOf(peak, rms)
                if (peak - rms >= mean * DIP_DEPTH) {
                    falling = true
                    trough = rms
                }
            } else {
                trough = minOf(trough, rms)
                if (rms - trough >= mean * DIP_DEPTH) {
                    if (lastDip >= 0) {
                        shortest = minOf(shortest, i - lastDip)
                        longest = maxOf(longest, i - lastDip)
                    }
                    lastDip = i
                    dips++
                    falling = false
                    peak = rms
                }
            }

            val period = if (frame.voiced && rms >= minLevel) pitchPeriod(pcmWindow, index * FRAME_SAMPLES) else 0
            if (previous > 0 && period > 0) {
                pairs++
                if (kotlin.math.abs(period - previous) < previous * PITCH_TOLERANCE) {
                    steadyPairs++
                    run++
                } else run = 0
                // Credit the entire run once it reaches the duration threshold.
                if (run == STABLE_PAIRS) stablePairs += run
                if (run > STABLE_PAIRS) stablePairs++
            } else run = 0
            previous = period
        }
        if (pairs < MIN_PITCH_PAIRS) return false
        val modulation = sqrt(variance / WINDOW_FRAMES) / mean
        val rate = dips.toDouble() * FRAMES_PER_SECOND / WINDOW_FRAMES
        if (modulation < MIN_RMS_CV || rate !in MIN_DIP_HZ..MAX_DIP_HZ) return true
        val regular = longest - shortest <= DIP_JITTER_FRAMES
        return stablePairs > pairs * STABLE_SHARE || (regular && steadyPairs > pairs * FIXED_SHARE)
    }

    private fun heuristicFloor(): Double {
        for (i in frames.indices) energies[i] = frames[i].energy
        energies.sort()
        return energies[WINDOW_FRAMES / 5].coerceAtLeast(20.0)
    }

    private fun hasModulation(): Boolean {
        val mean = frames.sumOf { it.energy } / WINDOW_FRAMES
        val modulation = if (mean > 0) {
            sqrt(frames.sumOf { (it.energy - mean) * (it.energy - mean) } / WINDOW_FRAMES) / mean
        } else 0.0
        return modulation > 0.45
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
    private fun pitchPeriod(pcm: ShortArray, offset: Int = 0): Int {
        for (i in downsampled.indices) {
            val j = offset + i * 4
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
        // Speech has a bursty RMS envelope.
        private const val MIN_RMS_CV = 0.35
        // Require a drop and rebound of this fraction of mean RMS to ignore small ripples.
        private const val DIP_DEPTH = 0.4
        // Syllable-rate troughs distinguish speech from slow swells and rapid tremolo.
        private const val MIN_DIP_HZ = 2.0
        private const val MAX_DIP_HZ = 8.0
        // A regular beat can alternate between two adjacent frame counts due to sampling.
        private const val DIP_JITTER_FRAMES = 1
        // Regular pulses are suspect only when pitch is nearly fixed between dips.
        private const val FIXED_SHARE = 0.9
        // Fail open when too few adjacent voiced frames have measurable pitch.
        private const val MIN_PITCH_PAIRS = 10
        // Sustained notes have little frame-to-frame period drift.
        private const val PITCH_TOLERANCE = 0.03
        // Only count stable pitch runs spanning at least 400 ms.
        private const val STABLE_PAIRS = 400 / FRAME_MS
        // Long runs must dominate the measurable voiced pairs.
        private const val STABLE_SHARE = 0.6
        // Speech must rise above the room's 20th-percentile RMS by this factor.
        private const val ROOM_FLOOR_MULTIPLIER = 2.5
        // Reject quiet frames even when the room floor is near zero (16-bit PCM units).
        private const val MIN_SPEECH_RMS = 200.0
    }
}
