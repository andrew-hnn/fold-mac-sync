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

    suspend fun say(ctx: Context, line: String): Sound = one.withLock {
        currentCoroutineContext().ensureActive()
        open(ctx).generateWithConfigAndCallback(line, GenerationConfig(sid = VOICE, speed = SPEED, numSteps = STEPS, extra = mapOf("lang" to Language.of(line)))) { 1 }
            .let { Sound(it.samples, it.sampleRate) }
    }

    suspend fun release() = one.withLock { model?.release(); model = null }

    private fun open(ctx: Context) = model ?: OfflineTts(config = OfflineTtsConfig(model = OfflineTtsModelConfig(
        supertonic = VoiceModel.files(ctx).let { file ->
            OfflineTtsSupertonicModelConfig(
                durationPredictor = file("duration_predictor.int8.onnx"), textEncoder = file("text_encoder.int8.onnx"), vectorEstimator = file("vector_estimator.int8.onnx"),
                vocoder = file("vocoder.int8.onnx"), ttsJson = file("tts.json"), unicodeIndexer = file("unicode_indexer.bin"), voiceStyle = file("voice.bin"),
            )
        },
        numThreads = THREADS,
    ))).also { model = it }

    private const val VOICE = 0
    private const val SPEED = 1.05f
    private const val STEPS = 8
    private const val THREADS = 4
}
