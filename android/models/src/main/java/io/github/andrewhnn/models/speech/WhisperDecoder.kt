package io.github.andrewhnn.models.speech

import ai.onnxruntime.*
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONObject
import java.nio.*
import kotlin.math.exp

internal class WhisperDecoder(private val session: OrtSession, config: JSONObject, private val tokenizer: WhisperTokenizer) {
    companion object {
        const val LIMIT = 200
        private const val START = 50258
        private const val TRANSCRIBE = 50360
        private const val NO_TIMESTAMPS = 50364
        private const val GRAM = 3
        private const val REPEATS = 6
        private val suffixes = (0..3).flatMap { layer ->
            listOf("decoder.key", "decoder.value", "encoder.key", "encoder.value").map { "$layer.$it" }
        }
        private val past = suffixes.map { "past_key_values.$it" }
        private val present = suffixes.map { "present.$it" }
        private val self = suffixes.indices.filter { ".decoder." in suffixes[it] }.toIntArray()
        private val cachedOutputs = self.map { present[it] }.toSet()

        fun validate(s: OrtSession) {
            require(s.inputNames.containsAll(past + listOf("input_ids", "encoder_hidden_states", "use_cache_branch")))
            require(s.outputNames.containsAll(present + "logits"))
        }

        internal fun repeated(ids: IntArray, size: Int): Boolean {
            if (size < GRAM * REPEATS) return false
            for (i in size - GRAM * REPEATS until size - GRAM) if (ids[i] != ids[i + GRAM]) return false
            return true
        }
    }

    data class Output(val text: String, val lang: String, val probability: Double?, val count: Int, val suspect: Boolean)
    private val env = OrtEnvironment.getEnvironment()
    private val languages = config.getJSONObject("lang_to_id").let { obj ->
        obj.keys().asSequence().associate { it.removePrefix("<|").removeSuffix("|>") to obj.getInt(it) }
    }
    private val rules = Suppression(config)
    private val scores = ByteBuffer.allocateDirect(VOCAB * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
    private val id = ByteBuffer.allocateDirect(8).order(ByteOrder.nativeOrder()).asLongBuffer()

    private data class Detection(val winner: String, val label: String, val probability: Double)

    private fun detect(logits: FloatBuffer): Detection {
        val ranked = languages.keys.sortedByDescending { logits[languages.getValue(it)] }
        val winner = ranked[0]
        val peak = logits[languages.getValue(winner)]
        fun weight(code: String) = exp((logits[languages.getValue(code)] - peak).toDouble())
        val sum = ranked.sumOf { weight(it) }
        // Keep the winning prompt even if the two languages are close.
        val mixed = ranked.take(2).toSet() == setOf("vi", "en") && weight(ranked[1]) / sum > 0.25
        return Detection(winner, if (mixed) "vi+en" else winner, 1 / sum)
    }

    private fun ids(vararg tokens: Long) =
        OnnxTensor.createTensor(env, LongBuffer.wrap(tokens), longArrayOf(1, tokens.size.toLong()))

    suspend fun decode(hidden: OnnxTensor, lang: String): Output {
        val inputs = HashMap<String, OnnxTensor>()
        inputs["encoder_hidden_states"] = hidden
        val empty = OnnxTensor.createTensor(env, ByteBuffer.allocateDirect(0).asFloatBuffer(), longArrayOf(1, 20, 0, 64))
        empty.use {
            for (name in past) inputs[name] = empty
            OnnxTensor.createTensor(env, booleanArrayOf(false)).use { off ->
                inputs["use_cache_branch"] = off
                val detected = if (lang == "auto") ids(START.toLong()).use { start ->
                    inputs["input_ids"] = start
                    session.run(inputs, setOf("logits")).use { detect((it[0] as OnnxTensor).floatBuffer) }
                } else null
                val code = detected?.winner ?: lang
                val prompt = ids(START.toLong(), languages.getValue(code).toLong(),
                    TRANSCRIBE.toLong(), NO_TIMESTAMPS.toLong())
                prompt.use {
                    inputs["input_ids"] = prompt
                    session.run(inputs).use { initial ->
                        val label = detected?.label ?: code
                        return generate(inputs, initial, label, detected?.probability)
                    }
                }
            }
        }
    }

    private suspend fun generate(inputs: MutableMap<String, OnnxTensor>, initial: OrtSession.Result,
                                 label: String, probability: Double?): Output {
        val tokens = IntArray(LIMIT)
        var count = 0
        var token = rules.best((initial.get("logits").get() as OnnxTensor).floatBuffer, true)
        // Initial result owns cross-attention tensors for the entire window.
        for (i in past.indices) inputs[past[i]] = initial.get(present[i]).get() as OnnxTensor
        OnnxTensor.createTensor(env, booleanArrayOf(true)).use { on ->
            inputs["use_cache_branch"] = on
            OnnxTensor.createTensor(env, id, longArrayOf(1, 1)).use { next ->
                inputs["input_ids"] = next
                OnnxTensor.createTensor(env, scores, longArrayOf(1, 1, VOCAB.toLong())).use { logits ->
                    val pinned = mapOf("logits" to logits)
                    var previous: OrtSession.Result? = null
                    try {
                        while (token != EOS) {
                            currentCoroutineContext().ensureActive()
                            tokens[count++] = token
                            if (repeated(tokens, count)) return Output("", label, probability, count, true)
                            if (count == LIMIT) break
                            id.put(0, token.toLong())
                            val result = session.run(inputs, cachedOutputs, pinned)
                            previous?.close()
                            previous = result
                            for (i in self) inputs[past[i]] = result.get(present[i]).get() as OnnxTensor
                            token = rules.best(scores, false)
                        }
                    } finally {
                        previous?.close()
                    }
                }
            }
        }
        return Output(tokenizer.decode(tokens, count), label, probability, count, false)
    }
}

private const val VOCAB = 51866

internal class Suppression(config: JSONObject) {
    private fun mask(config: JSONObject, key: String) = BooleanArray(VOCAB).also { mask ->
        val ids = config.getJSONArray(key)
        for (i in 0 until ids.length()) mask[ids.getInt(i)] = true
    }
    private val suppress = mask(config, "suppress_tokens")
    private val begin = mask(config, "begin_suppress_tokens")
    fun best(logits: FloatBuffer, first: Boolean): Int {
        var max = Float.NEGATIVE_INFINITY
        var token = EOS
        val offset = logits.limit() - VOCAB
        for (i in 0 until VOCAB) {
            if (suppress[i] || (first && begin[i])) continue
            val v = logits[offset + i]
            if (v > max) {
                max = v
                token = i
            }
        }
        return token
    }
}
