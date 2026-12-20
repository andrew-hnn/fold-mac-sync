package io.github.andrewhnn.models.speech

import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.app.ActivityManager
import android.os.Build
import android.os.Debug
import android.system.Os
import android.util.Log
import java.io.File

internal class Sessions(val encoder: OrtSession?, val decoder: OrtSession?, val backend: Backend,
                        val native: NativeQnn? = null) : AutoCloseable {
    override fun close() {
        try { native?.close() } finally { try { decoder?.close() } finally { encoder?.close() } }
    }
}

internal object SessionFactory {
    private const val MIN_FREE_MB = 3072L
    /** w8a16 maps ~1 GB of context binaries (AI Hub peak ~140 MB per graph), so it needs less headroom than fp16. */
    private const val MIN_FREE_MB_W8A16 = 2048L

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

        if (store.variant == ModelStore.Variant.QNN || store.variant == ModelStore.Variant.QNN_W8A16) return openQnn(store, env).also { Log.i("Whisper", "Using ${it.backend}") }
        return pair(File(store.dir, store.encoder), File(store.dir, store.decoder), Backend.CPU)
            .also { Log.i("Whisper", "Using ${it.backend}") }
    }

    /** AI Hub context binaries need libQnnHtp.so, its V75 stub and the unsigned V75 skel (from the qnn-runtime AAR) in nativeLibraryDir. */
    private fun openQnn(store: ModelStore, env: OrtEnvironment): Sessions {
        require(Build.SOC_MODEL.startsWith("SM8650", true)) { "QNN assets are built for SM8650 only (this is ${Build.SOC_MODEL})" }
        // The 1.75 GB encoder context is mapped by both the app and the DSP; low-memory kills hit other apps too, so refuse early.
        val am = store.appContext.getSystemService(ActivityManager::class.java)
        fun availMb() = ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }.availMem shr 20
        fun log(stage: String) = Log.i("Whisper", "QNN memory $stage: avail ${availMb()} MB, app PSS ${Debug.getPss() / 1024} MB")
        log("before load")
        val minFree = if (store.variant == ModelStore.Variant.QNN_W8A16) MIN_FREE_MB_W8A16 else MIN_FREE_MB
        check(availMb() >= minFree) { "Only ${availMb()} MB free; QNN Whisper needs $minFree MB" }
        Os.setenv("ADSP_LIBRARY_PATH", "${store.libDir};/vendor/dsp/cdsp;/vendor/lib/rfsa/adsp", true)
        System.loadLibrary("QnnHtp")
        val quantized = store.variant == ModelStore.Variant.QNN_W8A16
        check(QnnNative.available || !quantized) { "w8a16 needs libqnnwhisper.so (build with -PqnnInclude)" }
        if (QnnNative.available) {
            // Direct QNN C API: context binaries are mmap'd, not read into anonymous memory like ORT's provider does.
            fun json(name: String) = org.json.JSONObject(File(store.dir, name).readText())
            val native = NativeQnn(store.libDir, store.dir, json("generation_config.json"), WhisperTokenizer(json("tokenizer.json")), quantized = quantized)
            log("after native load")
            return Sessions(null, null, Backend.QNN_HTP, native)
        }
        fun session(file: File) = OrtSession.SessionOptions().use { options ->
            options.addConfigEntry("session.disable_cpu_ep_fallback", "1")
            options.addQnn(mapOf("backend_path" to "libQnnHtp.so", "htp_performance_mode" to "burst"))
            env.createSession(file.path, options)
        }
        val encoder = session(File(store.dir, store.encoder))
        log("after encoder")
        try {
            require("input_features" in encoder.inputNames && "k_cache_cross_0" in encoder.outputNames)
            val decoder = session(File(store.dir, store.decoder))
            log("after decoder")
            require("attention_mask" in decoder.inputNames && "logits" in decoder.outputNames)
            return Sessions(encoder, decoder, Backend.QNN_HTP)
        } catch (e: Throwable) {
            encoder.close()
            throw e
        }
    }
}
