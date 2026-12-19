package io.github.andrewhnn.models.speech

import android.util.Half
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONObject
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlin.math.exp

/** JNI bridge to libqnnwhisper.so (built only when the Gradle property qnnInclude points at the QAIRT headers). */
internal object QnnNative {
    val available: Boolean = runCatching { System.loadLibrary("qnnwhisper") }.isSuccess
    @JvmStatic external fun load(libDir: String, path: String, keepMapped: Boolean): Long
    @JvmStatic external fun inputNames(h: Long): Array<String>
    @JvmStatic external fun outputNames(h: Long): Array<String>
    @JvmStatic external fun inputBytes(h: Long): IntArray
    @JvmStatic external fun outputBytes(h: Long): IntArray
    @JvmStatic external fun execute(h: Long, ins: Array<ByteBuffer>, outs: Array<ByteBuffer>)
    @JvmStatic external fun free(h: Long)
}

private fun direct(bytes: Int): ByteBuffer = ByteBuffer.allocateDirect(bytes).order(ByteOrder.nativeOrder())

/** One context binary, with buffers bound by tensor name. */
internal class QnnGraphRunner(libDir: String, path: String, keepMapped: Boolean) : AutoCloseable {
    private val handle = QnnNative.load(libDir, path, keepMapped)
    val inputNames = QnnNative.inputNames(handle).toList()
    val outputNames = QnnNative.outputNames(handle).toList()
    private val inputBytes = QnnNative.inputBytes(handle)
    private val outputBytes = QnnNative.outputBytes(handle)
    fun newInput(name: String): ByteBuffer = direct(inputBytes[inputNames.indexOf(name)])
    fun newOutput(name: String): ByteBuffer = direct(outputBytes[outputNames.indexOf(name)])
    fun run(inputs: Map<String, ByteBuffer>, outputs: Map<String, ByteBuffer>) = QnnNative.execute(handle,
        Array(inputNames.size) { inputs.getValue(inputNames[it]) }, Array(outputNames.size) { outputs.getValue(outputNames[it]) })
    override fun close() = QnnNative.free(handle)
}

/** Whisper on HTP through the QNN C API. Same decoding loop as [QnnDecoder], with plain native buffers. */
internal class NativeQnn(libDir: String, dir: File, config: JSONObject, private val tokenizer: WhisperTokenizer,
                         keepMapped: Boolean = true) : AutoCloseable {
    private companion object {
        const val SLOTS = 200
        const val START = 50258
        const val TRANSCRIBE = 50360
        const val NO_TIMESTAMPS = 50364
        const val VOCAB = 51866
        const val LAYERS = 4
        const val MASK_NEG = -100f
    }

    private val encoder = QnnGraphRunner(libDir, File(dir, "qnn/encoder_onnx/encoder.bin").path, keepMapped)
    private val decoder = QnnGraphRunner(libDir, File(dir, "qnn/decoder_onnx/decoder.bin").path, keepMapped)
    private val languages = config.getJSONObject("lang_to_id").let { obj ->
        obj.keys().asSequence().associate { it.removePrefix("<|").removeSuffix("|>") to obj.getInt(it) }
    }
    private val rules = Suppression(config)
    private val scores = FloatArray(VOCAB)

    private val featuresIn = encoder.newInput("input_features")
    private val crossNames = (0 until LAYERS).flatMap { listOf("k_cache_cross_$it", "v_cache_cross_$it") }
    private val cross = crossNames.associateWith { encoder.newOutput(it) }
    private val selfIn = (0 until LAYERS).flatMap { listOf("k_cache_self_${it}_in", "v_cache_self_${it}_in") }
    private val selfOut = (0 until LAYERS).flatMap { listOf("k_cache_self_${it}_out", "v_cache_self_${it}_out") }
    private val cacheA = selfIn.associateWith { decoder.newInput(it) }
    private val cacheB = selfIn.associateWith { decoder.newInput(it) }
    private val idBuf = decoder.newInput("input_ids")
    private val posBuf = decoder.newInput("position_ids")
    private val maskBuf = decoder.newInput("attention_mask")
    private val logitsBuf = decoder.newOutput("logits")

    private fun readLogits() {
        val h = logitsBuf.asShortBuffer()
        for (i in 0 until VOCAB) scores[i] = Half.toFloat(h.get(i))
    }

    suspend fun run(features: FloatBuffer, lang: String): QnnDecoder.Result {
        val t0 = System.nanoTime()
        val half = featuresIn.asShortBuffer()
        for (i in 0 until features.limit()) half.put(i, Half.toHalf(features.get(i)))
        encoder.run(mapOf("input_features" to featuresIn), cross)
        val t1 = System.nanoTime()
        val out = decode(lang)
        return QnnDecoder.Result(out, (t1 - t0) / 1000000, (System.nanoTime() - t1) / 1000000)
    }

    private suspend fun decode(lang: String): WhisperDecoder.Output {
        var cur = cacheA
        var next = cacheB
        for (b in cacheA.values + cacheB.values) zero(b)
        val mask = maskBuf.asShortBuffer()
        for (i in 0 until SLOTS) mask.put(i, Half.toHalf(MASK_NEG))
        var step = 0
        fun feed(token: Int) {
            mask.put(SLOTS - 1 - step, Half.toHalf(0f))
            idBuf.putInt(0, token)
            posBuf.putInt(0, step)
            val outputs = HashMap<String, ByteBuffer>()
            for (i in selfOut.indices) outputs[selfOut[i]] = next.getValue(selfIn[i])
            outputs["logits"] = logitsBuf
            val inputs = HashMap<String, ByteBuffer>(cross)
            inputs.putAll(cur)
            inputs["input_ids"] = idBuf
            inputs["position_ids"] = posBuf
            inputs["attention_mask"] = maskBuf
            decoder.run(inputs, outputs)
            readLogits()
            cur = next.also { next = cur }
            step++
        }
        var label = lang
        var probability: Double? = null
        feed(START)
        val code = if (lang == "auto") {
            val ranked = languages.keys.sortedByDescending { scores[languages.getValue(it)] }
            val winner = ranked[0]
            val peak = scores[languages.getValue(winner)]
            fun weight(c: String) = exp((scores[languages.getValue(c)] - peak).toDouble())
            val sum = ranked.sumOf { weight(it) }
            label = if (ranked.take(2).toSet() == setOf("vi", "en") && weight(ranked[1]) / sum > 0.25) "vi+en" else winner
            probability = 1 / sum
            winner
        } else lang
        feed(languages.getValue(code))
        feed(TRANSCRIBE)
        feed(NO_TIMESTAMPS)
        val tokens = IntArray(WhisperDecoder.LIMIT)
        var count = 0
        var token = rules.best(FloatBuffer.wrap(scores), true)
        while (token != EOS) {
            currentCoroutineContext().ensureActive()
            tokens[count++] = token
            if (WhisperDecoder.repeated(tokens, count)) return WhisperDecoder.Output("", label, probability, count, true)
            if (step >= SLOTS - 1) return WhisperDecoder.Output(tokenizer.decode(tokens, count), label, probability, WhisperDecoder.LIMIT, false)
            feed(token)
            token = rules.best(FloatBuffer.wrap(scores), false)
        }
        return WhisperDecoder.Output(tokenizer.decode(tokens, count), label, probability, count, false)
    }

    override fun close() {
        try { decoder.close() } finally { encoder.close() }
    }
}

private val zeros = ByteArray(1 shl 16)
private fun zero(b: ByteBuffer) {
    b.clear()
    while (b.remaining() > 0) b.put(zeros, 0, minOf(zeros.size, b.remaining()))
    b.clear()
}
