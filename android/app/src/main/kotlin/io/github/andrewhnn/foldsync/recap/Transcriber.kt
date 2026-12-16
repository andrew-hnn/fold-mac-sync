package io.github.andrewhnn.foldsync.recap

import android.content.Context
import android.content.Intent
import android.media.AudioFormat
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.concurrent.thread
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Transcribes on the Fold with Android's on-device recogniser, fed from the decoded watch audio
 * (EXTRA_AUDIO_SOURCE, API 33) as one segmented session. No audio leaves the phone.
 * Needs RECORD_AUDIO granted to FoldSync (the recogniser checks the caller) and the language pack
 * for [language] downloaded in the phone's speech settings.
 */
object Transcriber {
    suspend fun transcribe(ctx: Context, chunks: List<File>, language: String): String = withContext(Dispatchers.Main) {
        if (!SpeechRecognizer.isOnDeviceRecognitionAvailable(ctx)) error("On-device speech recognition isn't available on this phone")
        val (read, write) = ParcelFileDescriptor.createPipe()
        val recognizer = SpeechRecognizer.createOnDeviceSpeechRecognizer(ctx)
        val segments = mutableListOf<String>()
        try {
            suspendCancellableCoroutine { cont ->
                recognizer.setRecognitionListener(object : RecognitionListener {
                    private fun add(b: Bundle?) {
                        b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                            ?.takeIf { it.isNotBlank() }?.let(segments::add)
                    }
                    override fun onSegmentResults(b: Bundle) = add(b)
                    override fun onEndOfSegmentedSession() { if (cont.isActive) cont.resume(Unit) }
                    override fun onResults(b: Bundle?) { add(b); if (cont.isActive) cont.resume(Unit) }
                    override fun onError(error: Int) {
                        if (!cont.isActive) return
                        if (error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT) cont.resume(Unit)
                        else cont.resumeWithException(IllegalStateException("Speech recogniser error $error"))
                    }
                    override fun onReadyForSpeech(p: Bundle?) {}
                    override fun onBeginningOfSpeech() {}
                    override fun onRmsChanged(v: Float) {}
                    override fun onBufferReceived(b: ByteArray?) {}
                    override fun onEndOfSpeech() {}
                    override fun onPartialResults(b: Bundle?) {}
                    override fun onEvent(t: Int, b: Bundle?) {}
                })
                recognizer.startListening(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE, language)
                    putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
                    putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, read)
                    putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1)
                    putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
                    putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, OpusDecoder.RATE)
                    putExtra(RecognizerIntent.EXTRA_SEGMENTED_SESSION, RecognizerIntent.EXTRA_AUDIO_SOURCE)
                })
                thread(name = "recap-pcm") {
                    ParcelFileDescriptor.AutoCloseOutputStream(write).use { out ->
                        for (f in chunks) runCatching { OpusDecoder.decodeTo(f, out) }
                    }
                }
                cont.invokeOnCancellation { recognizer.cancel() }
            }
        } finally {
            recognizer.destroy()
            read.close()
        }
        segments.joinToString(" ")
    }
}
