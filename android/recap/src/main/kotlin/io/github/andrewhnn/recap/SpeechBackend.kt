package io.github.andrewhnn.recap

import android.content.Context
import android.util.Log
import io.github.andrewhnn.models.speech.*
import java.io.File
import kotlinx.coroutines.CancellationException

// A bound service in another app can expose AIDL transcribe/generate using the same Segment JSON.
interface SpeechBackend {
    suspend fun transcribe(wav: ByteArray, lang: String): List<Segment>
    val status: EngineStatus
}

class LocalWhisperBackend(private val engine: WhisperEngine) : SpeechBackend {
    override val status get() = engine.status
    override suspend fun transcribe(wav: ByteArray, lang: String) = engine.transcribeSegments(wav, lang)
}

internal object Speech {
    const val VARIANT = "whisper_variant"
    const val LANGUAGE = "whisper_language"
    const val TIMING = "whisper_timing"
    private val stores = mutableMapOf<ModelStore.Variant, ModelStore>()

    @Synchronized fun store(ctx: Context, name: String?): ModelStore {
        val variant = when (name) {
            "q4" -> ModelStore.Variant.Q4
            "qnn" -> ModelStore.Variant.QNN
            "qnn-w8a16" -> ModelStore.Variant.QNN_W8A16
            else -> ModelStore.Variant.INT8
        }
        return stores.getOrPut(variant) { ModelStore(ctx, variant) }
    }

    fun checked(text: String, segments: List<Segment> = emptyList()): String {
        val reason = TranscriptCheck.verdict(text, segments)
        Log.i("Recap", "Transcript verdict: ${reason ?: "accepted"}")
        return if (reason == null) text else ""
    }

    /** Null allows fallback. An empty result is a final no-speech verdict. */
    suspend fun transcript(ctx: Context, chunks: List<File>): String? {
        val chosen = store(ctx, RecapProcessor.prefs(ctx).getString(VARIANT, null))
        // QNN (NPU) assets, when pushed to the phone, are tried first; the chosen CPU variant is the fallback.
        // The quantized graphs come first when both are installed.
        val npus = listOf("qnn-w8a16", "qnn").map { store(ctx, it) }.filter { it !== chosen && it.sizeBytes() > 0 }
        val order = npus + chosen
        for (store in order) {
            val text = transcript(ctx, chunks, store)
            if (text != null || store === order.last()) return text
            Log.w("Recap", "Whisper ${store.variant} unavailable, trying next")
        }
        return null
    }

    private suspend fun transcript(ctx: Context, chunks: List<File>, store: ModelStore): String? = try {
        val prefs = RecapProcessor.prefs(ctx)
        val timings = mutableListOf<String>()
        WhisperEngine(store) { enc, dec, tokens, lang, p ->
            val line = "$lang${p?.let { " ${(it * 100).toInt()}%" }.orEmpty()} · encoder $enc ms · decode $dec ms · $tokens tokens"
            Log.i("Whisper", line)
            timings += line
        }.use { engine ->
            val backend: SpeechBackend = LocalWhisperBackend(engine)
            if (backend.status !is EngineStatus.Ready) null else {
                val language = prefs.getString(LANGUAGE, null) ?: "auto"
                val parts = Gemma.segments(chunks).flatMap { backend.transcribe(it, language) }
                prefs.edit().putString(TIMING, timings.joinToString("  /  ")).apply()
                checked(parts.joinToString("\n") { it.text }.trim(), parts)
            }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w("Recap", "Whisper failed, using fallback", e)
        null
    } catch (e: LinkageError) {
        Log.w("Recap", "Whisper runtime unavailable", e)
        null
    }
}
