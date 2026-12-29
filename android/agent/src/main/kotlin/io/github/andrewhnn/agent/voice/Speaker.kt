package io.github.andrewhnn.agent.voice

import android.content.Context
import com.k2fsa.sherpa.onnx.GenerationConfig
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsSupertonicModelConfig
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** One sentence as sound: mono, from -1 to 1. */
class Sound(val samples: FloatArray, val rate: Int)

/** The model that turns a sentence into sound, on the phone's processor. */
object Speaker {
    private var model: OfflineTts? = null
    /** The model does one sentence at a time, and isn't taken away during one. */
    private val one = Mutex()

    suspend fun load(ctx: Context) = one.withLock { open(ctx); Unit }

    /** [line] has its numbers in words, see [Numbers]. */
    suspend fun say(ctx: Context, line: String): Sound = one.withLock {
        currentCoroutineContext().ensureActive()
        // It reads English and mixed sentences best as Vietnamese too.
        val how = GenerationConfig(sid = VOICE, speed = SPEED, numSteps = STEPS, extra = mapOf("lang" to "vi"))
        open(ctx).generateWithConfigAndCallback(line, how) { 1 }.let { Sound(it.samples, it.sampleRate) }
    }

    suspend fun release() = one.withLock { model?.release(); model = null }

    private fun open(ctx: Context) = model ?: OfflineTts(config = OfflineTtsConfig(model = OfflineTtsModelConfig(
        // KorvaTTS is built like Supertonic 3, so sherpa-onnx runs it as one.
        supertonic = OfflineTtsSupertonicModelConfig(
            durationPredictor = path(ctx, VoiceModel.DURATION), textEncoder = path(ctx, VoiceModel.TEXT), vectorEstimator = path(ctx, VoiceModel.VECTOR), vocoder = path(ctx, VoiceModel.VOCODER),
            ttsJson = path(ctx, VoiceModel.SETTINGS), unicodeIndexer = path(ctx, VoiceModel.LETTERS), voiceStyle = path(ctx, VoiceModel.VOICES),
        ),
        numThreads = THREADS,
    ))).also { model = it }

    private fun path(ctx: Context, name: String) = VoiceModel.file(ctx, name).path

    /** Gia Bảo. */
    private const val VOICE = 1
    private const val SPEED = 1.05f
    private const val STEPS = 5
    /** More didn't make it faster on a computer. */
    private const val THREADS = 2
}
