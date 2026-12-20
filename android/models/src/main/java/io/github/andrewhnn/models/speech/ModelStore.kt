package io.github.andrewhnn.models.speech

import android.content.Context
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

class ModelStore(ctx: Context, val variant: Variant = Variant.INT8) {
    internal val libDir: String = ctx.applicationInfo.nativeLibraryDir
    internal val appContext: Context = ctx.applicationContext
    enum class Variant(val suffix: String, val encoderMB: Int, val decoderMB: Int) {
        INT8("int8", 615, 420), Q4("q4", 405, 319),
        /** Qualcomm AI Hub QNN context binaries for SM8650, installed manually (adb push); never downloaded. */
        QNN("qnn", 1672, 431),
        /** Same, quantized (w8a16 Turbo, ~650 MB encoder + ~270 MB decoder): qnn/encoder.bin and qnn/decoder.bin, no ONNX wrappers. */
        QNN_W8A16("qnn-w8a16", 654, 270)
    }

    val dir = File(checkNotNull(ctx.getExternalFilesDir(null)) { "External storage unavailable" }, "Recap/models/whisper-large-v3-turbo-${variant.suffix}")
    private val qnn = variant == Variant.QNN || variant == Variant.QNN_W8A16
    private val quantized = variant == Variant.QNN_W8A16
    internal val encoder = if (quantized) "qnn/encoder.bin" else if (qnn) "qnn/encoder_onnx/encoder.onnx" else "onnx/encoder_model_${variant.suffix}.onnx"
    internal val decoder = if (quantized) "qnn/decoder.bin" else if (qnn) "qnn/decoder_onnx/decoder.onnx" else "onnx/decoder_model_merged_${variant.suffix}.onnx"
    private val files = linkedMapOf(encoder to variant.encoderMB, decoder to variant.decoderMB,
        "tokenizer.json" to 1, "generation_config.json" to 1, "preprocessor_config.json" to 1).also {
        if (qnn && !quantized) { it["qnn/encoder_onnx/encoder.bin"] = 1; it["qnn/decoder_onnx/decoder.bin"] = 1 }
    }
    internal val lock = Mutex()
    @Volatile internal var state: EngineStatus? = null
    @Volatile private var transfer: Job? = null
    val status: EngineStatus get() = state ?: if (installed()) EngineStatus.Ready(Backend.CPU)
        else EngineStatus.NotDownloaded

    internal fun installed() = files.keys.all { File(dir, it).length() > 0 }
    fun sizeBytes() = dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
    fun cancel() { transfer?.cancel() }

    suspend fun delete() = withContext(Dispatchers.IO) {
        cancel()
        lock.withLock {
            state = if (dir.deleteRecursively()) null else EngineStatus.Failed("Could not delete model")
        }
    }

    suspend fun download(progress: (Int) -> Unit = {}) = withContext(Dispatchers.IO) {
        check(!qnn) { "QNN files are installed manually into $dir" }
        lock.withLock {
            transfer = coroutineContext.job
            try {
                var done = 0
                val total = files.values.sum()
                state = EngineStatus.Downloading(0)
                for ((path, weight) in files) {
                    ensureActive()
                    val target = File(dir, path)
                    if (target.length() == 0L) fetch(path, target) { fraction ->
                        val percent = ((done + weight * fraction) * 100 / total).toInt().coerceAtMost(99)
                        if ((state as? EngineStatus.Downloading)?.progress != percent) {
                            state = EngineStatus.Downloading(percent)
                            progress(percent)
                        }
                    }
                    done += weight
                }
                state = null
                progress(100)
            } catch (e: CancellationException) {
                state = null
                throw e
            } catch (e: Exception) {
                state = EngineStatus.Failed(e.message ?: e.toString())
                throw e
            } finally {
                transfer = null
            }
        }
    }

    private suspend fun fetch(path: String, target: File, report: (Double) -> Unit) {
        target.parentFile!!.mkdirs()
        val part = File(target.path + ".part")
        val base = "https://huggingface.co/onnx-community/whisper-large-v3-turbo/resolve/main/"
        val http = URL(base + path).openConnection() as HttpURLConnection
        try {
            http.connectTimeout = 20000
            http.readTimeout = 30000
            http.setRequestProperty("Accept-Encoding", "identity")
            val offset = part.length()
            if (offset > 0) http.setRequestProperty("Range", "bytes=$offset-")
            val code = http.responseCode
            if (code == 416 && offset > 0) {
                check(part.delete())
                return fetch(path, target, report)
            }
            check(code == 200 || code == 206) { "HTTP $code for $path" }
            val append = code == 206
            val length = http.contentLengthLong
            check(length > 0) { "Missing Content-Length for $path" }
            var written = if (append) offset else 0L
            val total = written + length
            if (append) check(http.getHeaderField("Content-Range") == "bytes $offset-${total - 1}/$total")
            val buffer = ByteArray(128 * 1024)
            http.inputStream.use { input ->
                java.io.FileOutputStream(part, append).use { output ->
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val n = input.read(buffer)
                        if (n < 0) break
                        output.write(buffer, 0, n)
                        written += n
                        report(written.toDouble() / total)
                    }
                }
            }
            check(part.length() == total && part.renameTo(target)) { "Incomplete $path" }
        } finally {
            http.disconnect()
        }
    }
}
