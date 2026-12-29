package io.github.andrewhnn.agent.voice

import android.content.Context
import java.io.File

/**
 * The files of the voice: KorvaTTS, made smaller and put into the form that sherpa-onnx reads. Nobody hosts them in that form, and it isn't clear
 * whether they may be passed on, so they are pushed over adb into the app's external files dir, like the NPU builds of Gemma.
 */
object VoiceModel {
    const val DURATION = "duration_predictor.int8.onnx"
    const val TEXT = "text_encoder.int8.onnx"
    const val VECTOR = "vector_estimator.int8.onnx"
    const val VOCODER = "vocoder.int8.onnx"
    const val SETTINGS = "tts.json"
    const val LETTERS = "unicode_indexer.bin"
    const val VOICES = "voice.bin"

    fun file(ctx: Context, name: String) = File(ctx.getExternalFilesDir("voice"), name)
    fun ready(ctx: Context) = listOf(DURATION, TEXT, VECTOR, VOCODER, SETTINGS, LETTERS, VOICES).all { file(ctx, it).length() > 0 }
}
