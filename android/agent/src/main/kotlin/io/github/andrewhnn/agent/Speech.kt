package io.github.andrewhnn.agent

import android.content.Context
import android.content.Intent
import android.media.AudioFormat
import android.os.Build
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.speech.ModelDownloadListener
import android.speech.RecognitionListener
import android.speech.RecognitionSupport
import android.speech.RecognitionSupportCallback
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlin.concurrent.thread
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Short commands to text with a recogniser that has the language on the phone. Needs the microphone permission. */
object Speech {
    const val VIETNAMESE = "vi-VN"
    /** Any regional pack of these will do: the Fold comes with British English only. */
    private val LANGUAGES = listOf("vi", "en")
    private const val WAV_HEADER = 44

    private fun request(language: String) = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
        .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        .putExtra(RecognizerIntent.EXTRA_LANGUAGE, language)
        .putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)

    /** A recogniser that has [language] on the phone: Android's on-device one, or the default one told to stay offline. */
    data class Voice(val language: String, val onDevice: Boolean)

    private fun create(ctx: Context, onDevice: Boolean) =
        if (onDevice) SpeechRecognizer.createOnDeviceSpeechRecognizer(ctx) else SpeechRecognizer.createSpeechRecognizer(ctx)

    /** One voice per language already on the phone. Reports what each recogniser offers. */
    suspend fun voices(ctx: Context, say: (String) -> Unit): List<Voice> {
        val found = listOf(true, false).flatMap { onDevice ->
            val name = if (onDevice) "On-device recogniser" else "Default recogniser"
            val support = runCatching { support(ctx, onDevice) }.getOrElse { say("$name: ${it.message ?: it}"); null } ?: return@flatMap emptyList()
            fun ours(all: List<String>) = all.filter { it.substringBefore('-') in LANGUAGES }
            say("$name: on the phone ${ours(support.installedOnDeviceLanguages)}, downloading ${ours(support.pendingOnDeviceLanguages)}, " +
                "can download ${ours(support.supportedOnDeviceLanguages)}, online ${ours(support.onlineLanguages)}")
            LANGUAGES.mapNotNull { l -> support.installedOnDeviceLanguages.firstOrNull { it.substringBefore('-') == l } }.map { Voice(it, onDevice) }
        }
        return found.distinctBy { it.language.substringBefore('-') }
    }

    private suspend fun support(ctx: Context, onDevice: Boolean): RecognitionSupport? = withContext(Dispatchers.Main) {
        if (onDevice && !SpeechRecognizer.isOnDeviceRecognitionAvailable(ctx)) return@withContext null
        val recognizer = create(ctx, onDevice)
        try {
            withTimeout(10_000) {
                suspendCancellableCoroutine { cont ->
                    recognizer.checkRecognitionSupport(request(VIETNAMESE), ctx.mainExecutor, object : RecognitionSupportCallback {
                        override fun onSupportResult(support: RecognitionSupport) { if (cont.isActive) cont.resume(support) }
                        override fun onError(error: Int) { if (cont.isActive) cont.resumeWithException(IllegalStateException("support check failed ($error)")) }
                    })
                }
            }
        } finally { recognizer.destroy() }
    }

    /** Downloads [language] for on-device recognition, and says how it goes. Call on the main thread. */
    fun download(ctx: Context, language: String, say: (String) -> Unit) {
        if (Build.VERSION.SDK_INT < 34 || !SpeechRecognizer.isOnDeviceRecognitionAvailable(ctx)) return say("This phone can't download speech to text from here.")
        val recognizer = SpeechRecognizer.createOnDeviceSpeechRecognizer(ctx)
        say("Asking Android…")
        recognizer.triggerModelDownload(request(language), ctx.mainExecutor, object : ModelDownloadListener {
            override fun onProgress(completedPercent: Int) = say("Downloading: $completedPercent%")
            override fun onSuccess() { say("Vietnamese speech to text is ready."); recognizer.destroy() }
            override fun onScheduled() { say("Android will download it later, usually on Wi-Fi."); recognizer.destroy() }
            override fun onError(error: Int) { say("The download failed (error $error)."); recognizer.destroy() }
        })
    }

    /**
     * What was said in a 16 kHz mono 16-bit WAV clip, best guess first. Empty when nothing was recognised.
     * [hints] are names to listen for, such as apps and contacts.
     */
    suspend fun recognize(ctx: Context, wav: ByteArray, voice: Voice, hints: List<String> = emptyList()): List<String> = withContext(Dispatchers.Main) {
        val (read, write) = ParcelFileDescriptor.createPipe()
        val recognizer = create(ctx, voice.onDevice)
        // The Fold sends the final text as a partial result, followed by empty results.
        var partial = emptyList<String>()
        try {
            withTimeout(20_000) {
                suspendCancellableCoroutine { cont ->
                    fun texts(b: Bundle?) = b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty().filter { it.isNotBlank() }
                    fun finish(best: List<String>) { if (cont.isActive) cont.resume(best.ifEmpty { partial }) }
                    recognizer.setRecognitionListener(object : RecognitionListener {
                        override fun onResults(b: Bundle?) = finish(texts(b))
                        override fun onPartialResults(b: Bundle?) { texts(b).ifEmpty { null }?.let { partial = it } }
                        override fun onError(error: Int) {
                            if (error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT) finish(emptyList())
                            else if (cont.isActive) cont.resumeWithException(IllegalStateException("Speech recogniser error $error"))
                        }
                        override fun onReadyForSpeech(p: Bundle?) {}
                        override fun onBeginningOfSpeech() {}
                        override fun onRmsChanged(v: Float) {}
                        override fun onBufferReceived(b: ByteArray?) {}
                        override fun onEndOfSpeech() {}
                        override fun onEvent(t: Int, b: Bundle?) {}
                    })
                    val intent = request(voice.language)
                        .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                        .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, read)
                        .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1)
                        .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
                        .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, 16_000)
                    if (hints.isNotEmpty()) intent.putStringArrayListExtra(RecognizerIntent.EXTRA_BIASING_STRINGS, ArrayList(hints))
                    recognizer.startListening(intent)
                    thread(name = "agent-pcm") {
                        runCatching {
                            ParcelFileDescriptor.AutoCloseOutputStream(write).use {
                                it.write(wav, WAV_HEADER, wav.size - WAV_HEADER)
                                it.write(ByteArray(16_000)) // half a second of silence ends the command
                            }
                        }
                    }
                }
            }
        } finally {
            recognizer.destroy()
            read.close()
        }
    }
}
