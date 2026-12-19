package io.github.andrewhnn.models.speech

import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.os.Build
import android.util.Log
import java.io.File

internal class Sessions(val encoder: OrtSession, val decoder: OrtSession, val backend: Backend) : AutoCloseable {
    override fun close() {
        try { decoder.close() } finally { encoder.close() }
    }
}

internal object SessionFactory {
    private fun threads(): Int {
        val cores = Runtime.getRuntime().availableProcessors()
        val speeds = (0 until cores).mapNotNull {
            runCatching { File("/sys/devices/system/cpu/cpu$it/cpufreq/cpuinfo_max_freq").readText().trim().toInt() }.getOrNull()
        }
        val slow = speeds.minOrNull() ?: 0
        return (speeds.count { it > slow }.takeIf { it > 0 } ?: cores).coerceIn(1, 4)
    }

    fun open(store: ModelStore): Sessions {
        val env = OrtEnvironment.getEnvironment()
        fun pair(enc: File, dec: File, backend: Backend) = OrtSession.SessionOptions().use { options ->
            options.setIntraOpNumThreads(threads())
            options.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
            if (backend == Backend.QNN_HTP) options.addQnn(mapOf("backend_path" to "libQnnHtp.so"))
            val encoder = env.createSession(enc.path, options)
            try {
                require("input_features" in encoder.inputNames && "last_hidden_state" in encoder.outputNames)
                val decoder = env.createSession(dec.path, options)
                try {
                    WhisperDecoder.validate(decoder)
                    Sessions(encoder, decoder, backend)
                } catch (e: Throwable) {
                    decoder.close()
                    throw e
                }
            } catch (e: Throwable) {
                encoder.close()
                throw e
            }
        }

        // Reserved for a matched SM8650 EPContext pair and its QAIRT runtime.
        val enc = File(store.dir, "qnn/encoder.epcontext.onnx")
        val dec = File(store.dir, "qnn/decoder.epcontext.onnx")
        val htp = if (enc.isFile && dec.isFile && Build.SOC_MODEL.startsWith("SM8650", true)) runCatching {
            System.loadLibrary("QnnHtp")
            pair(enc, dec, Backend.QNN_HTP)
        }.getOrNull() else null
        return (htp ?: pair(File(store.dir, store.encoder), File(store.dir, store.decoder), Backend.CPU))
            .also { Log.i("Whisper", "Using ${it.backend}") }
    }
}
