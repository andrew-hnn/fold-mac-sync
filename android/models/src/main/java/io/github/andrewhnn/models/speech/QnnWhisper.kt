package io.github.andrewhnn.models.speech

import ai.onnxruntime.*
import android.util.Half
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONObject
import java.nio.*
import kotlin.math.exp

/**
 * Whisper-Large-V3-Turbo as exported by Qualcomm AI Hub (precompiled QAIRT context binaries wrapped in ONNX, fp16 I/O).
 * The encoder returns the cross-attention caches directly. The decoder is a fixed 200-slot, one-token-per-call graph:
 * the self-attention caches are rolled inside the graph (oldest dropped, new key/value appended) and the attention
 * mask enables one more trailing slot per step. Prompt tokens are fed one at a time.
 */
internal class QnnDecoder(config: JSONObject, private val tokenizer: WhisperTokenizer) {
    data class Result(val output: WhisperDecoder.Output, val encoderMs: Long, val decodeMs: Long)

    private companion object {
        const val SLOTS = 200
        const val START = 50258
        const val TRANSCRIBE = 50360
        const val NO_TIMESTAMPS = 50364
        const val EOS = 50257
        const val VOCAB = 51866
        const val LAYERS = 4
        const val HEADS = 20
        const val DIM = 64
        const val CROSS = 1500
        const val MASK_NEG = -100f
        val crossNames = (0 until LAYERS).flatMap { listOf("k_cache_cross_$it", "v_cache_cross_$it") }
    }

    private val env = OrtEnvironment.getEnvironment()
    private val languages = config.getJSONObject("lang_to_id").let { obj ->
        obj.keys().asSequence().associate { it.removePrefix("<|").removeSuffix("|>") to obj.getInt(it) }
    }
    private val rules = Suppression(config)
    private val scores = FloatBuffer.allocate(VOCAB)

    private fun fp16(shape: LongArray, count: Int, fill: (ShortBuffer) -> Unit = {}): OnnxTensor {
        val bytes = ByteBuffer.allocateDirect(count * 2).order(ByteOrder.nativeOrder())
        fill(bytes.asShortBuffer())
        return OnnxTensor.createTensor(env, bytes, shape, OnnxJavaType.FLOAT16)
    }

    private fun int32(shape: LongArray, vararg values: Int): OnnxTensor {
        val bytes = ByteBuffer.allocateDirect(values.size * 4).order(ByteOrder.nativeOrder())
        bytes.asIntBuffer().put(values)
        return OnnxTensor.createTensor(env, bytes.asIntBuffer(), shape)
    }

    private fun readLogits(t: OnnxTensor) {
        val h = t.byteBuffer.order(ByteOrder.nativeOrder()).asShortBuffer()
        for (i in 0 until VOCAB) scores.put(i, Half.toFloat(h.get(i)))
    }

    suspend fun run(encoder: OrtSession, decoder: OrtSession, features: FloatBuffer, lang: String): Result {
        val t0 = System.nanoTime()
        val half = fp16(longArrayOf(1, LogMel.BINS.toLong(), LogMel.FRAMES.toLong()), features.limit()) { out ->
            for (i in 0 until features.limit()) out.put(i, Half.toHalf(features.get(i)))
        }
        half.use {
            encoder.run(mapOf("input_features" to half)).use { enc ->
                val t1 = System.nanoTime()
                val output = decode(decoder, enc, lang)
                return Result(output, (t1 - t0) / 1000000, (System.nanoTime() - t1) / 1000000)
            }
        }
    }

    private suspend fun decode(decoder: OrtSession, enc: OrtSession.Result, lang: String): WhisperDecoder.Output {
        val cross = crossNames.associateWith { enc.get(it).get() as OnnxTensor }
        val mask = ShortBuffer.allocate(SLOTS).also { m -> for (i in 0 until SLOTS) m.put(i, Half.toHalf(MASK_NEG)) }
        val zeroK = fp16(longArrayOf(HEADS.toLong(), 1, DIM.toLong(), (SLOTS - 1).toLong()), HEADS * DIM * (SLOTS - 1))
        val zeroV = fp16(longArrayOf(HEADS.toLong(), 1, (SLOTS - 1).toLong(), DIM.toLong()), HEADS * DIM * (SLOTS - 1))
        var caches: Map<String, OnnxTensor> = (0 until LAYERS).flatMap {
            listOf("k_cache_self_${it}_in" to zeroK, "v_cache_self_${it}_in" to zeroV)
        }.toMap()
        var previous: OrtSession.Result? = null
        var step = 0

        // Runs one decoder step and leaves the logits in `scores`.
        fun feed(token: Int) {
            mask.put(SLOTS - 1 - step, Half.toHalf(0f))
            val maskTensor = fp16(longArrayOf(1, 1, 1, SLOTS.toLong()), SLOTS) { it.put(mask.duplicate().apply { rewind() }) }
            int32(longArrayOf(1, 1), token).use { ids ->
                int32(longArrayOf(1), step).use { pos ->
                    maskTensor.use {
                        val inputs = HashMap<String, OnnxTensor>(cross)
                        inputs.putAll(caches)
                        inputs["input_ids"] = ids
                        inputs["position_ids"] = pos
                        inputs["attention_mask"] = maskTensor
                        val result = decoder.run(inputs)
                        previous?.close()
                        previous = result
                        readLogits(result.get("logits").get() as OnnxTensor)
                        caches = (0 until LAYERS).flatMap {
                            listOf("k_cache_self_${it}_in" to result.get("k_cache_self_${it}_out").get() as OnnxTensor,
                                "v_cache_self_${it}_in" to result.get("v_cache_self_${it}_out").get() as OnnxTensor)
                        }.toMap()
                    }
                }
            }
            step++
        }

        try {
            var label = lang
            var probability: Double? = null
            if (lang == "auto") {
                feed(START)
                val ranked = languages.keys.sortedByDescending { scores.get(languages.getValue(it)) }
                val winner = ranked[0]
                val peak = scores.get(languages.getValue(winner))
                fun weight(code: String) = exp((scores.get(languages.getValue(code)) - peak).toDouble())
                val sum = ranked.sumOf { weight(it) }
                val mixed = ranked.take(2).toSet() == setOf("vi", "en") && weight(ranked[1]) / sum > 0.25
                label = if (mixed) "vi+en" else winner
                probability = 1 / sum
                feed(languages.getValue(winner))
            } else {
                feed(START)
                feed(languages.getValue(lang))
            }
            feed(TRANSCRIBE)
            feed(NO_TIMESTAMPS)
            val tokens = IntArray(WhisperDecoder.LIMIT)
            var count = 0
            var token = rules.best(FloatBuffer.wrap(scores.array()), true)
            while (token != EOS) {
                currentCoroutineContext().ensureActive()
                tokens[count++] = token
                if (WhisperDecoder.repeated(tokens, count)) return WhisperDecoder.Output("", label, probability, count, true)
                // The graph holds 199 steps including the 4 prompt tokens; report the cap so the engine can split the window.
                if (step >= SLOTS - 1) return WhisperDecoder.Output(tokenizer.decode(tokens, count), label, probability,
                    WhisperDecoder.LIMIT, false)
                feed(token)
                token = rules.best(FloatBuffer.wrap(scores.array()), false)
            }
            return WhisperDecoder.Output(tokenizer.decode(tokens, count), label, probability, count, false)
        } finally {
            previous?.close()
            zeroK.close()
            zeroV.close()
        }
    }
}
