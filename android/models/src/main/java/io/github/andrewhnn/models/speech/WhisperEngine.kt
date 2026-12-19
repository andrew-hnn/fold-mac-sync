package io.github.andrewhnn.models.speech

import ai.onnxruntime.*
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import java.io.File
import java.nio.*

class WhisperEngine(private val store: ModelStore, private val listener: TimingListener? = null) : SpeechEngine {
    override val status get() = store.status
    private var sessions: Sessions? = null
    private lateinit var decoder: WhisperDecoder
    private var qnn: QnnDecoder? = null
    private val mel by lazy { LogMel() }
    private val features by lazy {
        ByteBuffer.allocateDirect(LogMel.BINS * LogMel.FRAMES * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
    }

    private fun open(): Sessions {
        sessions?.let { return it }
        check(store.installed()) { "Whisper not downloaded" }
        fun json(name: String) = JSONObject(File(store.dir, name).readText())
        val tokenizer = WhisperTokenizer(json("tokenizer.json"))
        val config = json("generation_config.json")
        return SessionFactory.open(store).also {
            sessions = it
            if (it.native != null) Unit
            else if (it.backend == Backend.QNN_HTP) qnn = QnnDecoder(config, tokenizer)
            else decoder = WhisperDecoder(it.decoder!!, config, tokenizer)
            store.state = EngineStatus.Ready(it.backend)
        }
    }

    private suspend fun <T> locked(block: suspend (Sessions) -> T) = withContext(Dispatchers.Default) {
        store.lock.withLock {
            try {
                block(open())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                close()
                if (store.installed()) store.state = EngineStatus.Failed(e.message ?: e.toString())
                throw e
            }
        }
    }

    override suspend fun load() = locked { Unit }
    override suspend fun transcribe(wav: ByteArray, lang: String) =
        transcribeSegments(wav, lang).joinToString("\n") { it.text }.trim()

    override suspend fun transcribeSegments(wav: ByteArray, lang: String): List<Segment> {
        require(lang in listOf("auto", "vi", "en"))
        val header = ByteBuffer.wrap(wav).order(ByteOrder.LITTLE_ENDIAN)
        require(wav.size >= 44 && header.getInt(20) == 65537 && header.getInt(24) == 16000 &&
            header.getShort(34).toInt() == 16 && header.getInt(40) == wav.size - 44 && wav.size % 2 == 0)
        header.position(44)
        val pcm = header.asShortBuffer()
        return locked { sessions ->
            val segments = mutableListOf<Segment>()
            suspend fun window(start: Int, length: Int, retry: Boolean) {
                currentCoroutineContext().ensureActive()
                mel.compute(pcm, start, length, features)
                val output = (sessions.native?.run(features, lang) ?: qnn?.run(sessions.encoder!!, sessions.decoder!!, features, lang))?.let {
                    listener?.onWindow(it.encoderMs, it.decodeMs, it.output.count, it.output.lang, it.output.probability)
                    it.output
                } ?: run {
                val t = System.nanoTime()
                OnnxTensor.createTensor(OrtEnvironment.getEnvironment(), features,
                    longArrayOf(1, LogMel.BINS.toLong(), LogMel.FRAMES.toLong())).use { tensor ->
                    sessions.encoder!!.run(mapOf("input_features" to tensor)).use { result ->
                        val encoded = System.nanoTime()
                        decoder.decode(result.get("last_hidden_state").get() as OnnxTensor, lang).also {
                            listener?.onWindow((encoded - t) / 1000000, (System.nanoTime() - encoded) / 1000000,
                                it.count, it.lang, it.probability)
                        }
                    }
                }
                }
                if (retry && length > 1 && !output.suspect && output.count == WhisperDecoder.LIMIT) {
                    window(start, length / 2, false)
                    window(start + length / 2, length - length / 2, false)
                } else {
                    segments += Segment(output.text, if (output.suspect) "suspect" else output.lang,
                        start / 16L, (start + length) / 16L)
                }
            }
            for (start in 0 until pcm.limit() step LogMel.SAMPLES)
                window(start, minOf(LogMel.SAMPLES, pcm.limit() - start), true)
            segments
        }
    }

    override fun close() {
        sessions?.close()
        sessions = null
        qnn = null
    }
}
