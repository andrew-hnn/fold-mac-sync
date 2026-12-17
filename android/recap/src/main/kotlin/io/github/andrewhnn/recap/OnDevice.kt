package io.github.andrewhnn.recap

import android.content.Context
import android.util.Log
import com.google.mlkit.genai.common.DownloadStatus
import com.google.mlkit.genai.common.FeatureStatus
import com.google.mlkit.genai.prompt.Generation
import com.google.mlkit.genai.speechrecognition.AudioSource
import com.google.mlkit.genai.speechrecognition.SpeechRecognition
import com.google.mlkit.genai.speechrecognition.SpeechRecognizerOptions
import com.google.mlkit.genai.speechrecognition.SpeechRecognizerResponse
import com.google.mlkit.genai.speechrecognition.speechRecognizerOptions
import com.google.mlkit.genai.speechrecognition.speechRecognizerRequest
import java.io.File
import java.util.Locale

/**
 * ML Kit GenAI on the Fold: Gemini Nano through AICore (Prompt API) for the summary, and ML Kit speech
 * recognition (basic mode, any API 31+ phone, reads Ogg files directly) for the transcript.
 * The Fold6 isn't on Google's Nano device list, so [status] tells us what this phone really has.
 */
object OnDevice {
    private const val TAG = "RecapOnDevice"

    fun name(s: Int) = when (s) {
        FeatureStatus.AVAILABLE -> "available"
        FeatureStatus.DOWNLOADABLE -> "downloadable"
        FeatureStatus.DOWNLOADING -> "downloading"
        else -> "unavailable"
    }

    private fun speechClient(language: String, advanced: Boolean) = SpeechRecognition.getClient(speechRecognizerOptions {
        locale = Locale.forLanguageTag(language)
        preferredMode = if (advanced) SpeechRecognizerOptions.Mode.MODE_ADVANCED else SpeechRecognizerOptions.Mode.MODE_BASIC
    })

    /** One line per feature, for the Recaps screen. */
    suspend fun status(language: String): String {
        val nano = runCatching { name(Generation.getClient().checkStatus()) }.getOrElse { "error: ${it.message}" }
        val basic = runCatching { speechClient(language, false).use { name(it.checkStatus()) } }.getOrElse { "error: ${it.message}" }
        val adv = runCatching { speechClient(language, true).use { name(it.checkStatus()) } }.getOrElse { "error: ${it.message}" }
        return "Gemini Nano: $nano\nSpeech ($language, basic): $basic\nSpeech ($language, advanced): $adv"
    }

    /** Downloads whatever is downloadable; returns a log of what happened. */
    suspend fun download(language: String): String {
        val out = StringBuilder()
        runCatching {
            val g = Generation.getClient()
            if (g.checkStatus() == FeatureStatus.DOWNLOADABLE) g.download().collect { out.appendLine("Nano: $it") }
        }.onFailure { out.appendLine("Nano: ${it.message}") }
        runCatching {
            speechClient(language, false).use { c ->
                if (c.checkStatus() == FeatureStatus.DOWNLOADABLE) c.download.collect { out.appendLine("Speech: $it") }
            }
        }.onFailure { out.appendLine("Speech: ${it.message}") }
        return out.toString().ifBlank { "Nothing to download" }
    }

    suspend fun nanoAvailable() = runCatching { Generation.getClient().checkStatus() == FeatureStatus.AVAILABLE }.getOrDefault(false)

    /** Summary with Gemini Nano. */
    suspend fun summarise(system: String, transcript: String): String {
        val r = Generation.getClient().generateContent("$system\n\nTranscript:\n$transcript")
        return r.candidates.firstOrNull()?.text?.trim().orEmpty()
    }

    /** Transcript with ML Kit speech recognition, chunk by chunk (each chunk is an Ogg file from the watch). */
    suspend fun transcribe(chunks: List<File>, language: String): String? {
        val client = speechClient(language, advanced = false)
        try {
            if (client.checkStatus() != FeatureStatus.AVAILABLE) return null
            val parts = mutableListOf<String>()
            for (f in chunks) {
                val src = AudioSource.fromFile(f)
                try {
                    client.startRecognition(speechRecognizerRequest { audioSource = src }).collect { r ->
                        when (r) {
                            is SpeechRecognizerResponse.FinalTextResponse -> parts += r.text
                            is SpeechRecognizerResponse.ErrorResponse -> Log.w(TAG, "chunk ${f.name}: ${r.e}")
                            else -> {}
                        }
                    }
                } finally { src.close() }
            }
            return parts.joinToString(" ").trim()
        } finally { client.close() }
    }
}
