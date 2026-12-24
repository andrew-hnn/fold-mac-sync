package io.github.andrewhnn.agent.assistant

import android.content.Intent
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognitionService
import android.speech.SpeechRecognizer

/**
 * An assistant app has to bring a speech service, and Android may then give it to every app that asks for the default one. So this
 * passes such requests on to Android's own recogniser on the phone.
 */
class SpeechRelay : RecognitionService() {
    private var recognizer: SpeechRecognizer? = null

    override fun onStartListening(intent: Intent, listener: Callback) {
        recognizer?.destroy()
        recognizer = null
        if (!SpeechRecognizer.isOnDeviceRecognitionAvailable(this)) return tell { listener.error(SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE) }
        recognizer = SpeechRecognizer.createOnDeviceSpeechRecognizer(this).apply {
            setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) = tell { listener.readyForSpeech(params) }
                override fun onBeginningOfSpeech() = tell { listener.beginningOfSpeech() }
                override fun onRmsChanged(rms: Float) = tell { listener.rmsChanged(rms) }
                override fun onBufferReceived(buffer: ByteArray?) = tell { listener.bufferReceived(buffer) }
                override fun onEndOfSpeech() = tell { listener.endOfSpeech() }
                override fun onError(error: Int) = tell { listener.error(error) }
                override fun onResults(results: Bundle?) = tell { listener.results(results) }
                override fun onPartialResults(results: Bundle?) = tell { listener.partialResults(results) }
                override fun onEvent(type: Int, params: Bundle?) {}
            })
            startListening(intent)
        }
    }

    override fun onStopListening(listener: Callback) { recognizer?.stopListening() }

    override fun onCancel(listener: Callback) {
        recognizer?.destroy()
        recognizer = null
    }

    override fun onDestroy() {
        recognizer?.destroy()
        super.onDestroy()
    }

    /** The app that asked can be gone already. */
    private fun tell(call: () -> Unit) { runCatching(call) }
}
