package io.github.andrewhnn.recap

import android.app.DownloadManager
import android.content.Context
import android.net.Uri
import android.util.Log
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Content
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Gemma 4 E2B through LiteRT-LM: an open, audio-native model that runs on any phone (no AICore), so the
 * Fold6 can listen to the watch's audio and write the recap with nothing leaving the phone.
 * The model (~2.6 GB) is downloaded on demand into the app's external files dir.
 */
object Gemma {
    private const val TAG = "RecapGemma"
    const val FILE = "gemma-4-E2B-it.litertlm"
    private const val URL = "https://huggingface.co/litert-community/gemma-4-E2B-it-litert-lm/resolve/main/$FILE"
    private const val MIN_BYTES = 2_000_000_000L
    /** Audio per request. Gemma's audio encoder is meant for short clips; 30 s keeps us inside it. */
    private const val SEGMENT_SEC = 30

    fun model(ctx: Context) = File(ctx.getExternalFilesDir(null), FILE)
    fun available(ctx: Context) = model(ctx).length() >= MIN_BYTES

    fun status(ctx: Context): String {
        val f = model(ctx)
        val partial = File(f.path + ".part")
        return when {
            available(ctx) -> "Gemma 4 E2B: ready (${f.length() / 1_000_000} MB)"
            partial.exists() -> "Gemma 4 E2B: downloading (${partial.length() / 1_000_000} MB so far)"
            else -> "Gemma 4 E2B: not downloaded (~2.6 GB)"
        }
    }

    /** Starts the model download with the system download manager (survives the app closing; shows progress). */
    fun download(ctx: Context) {
        if (available(ctx)) return
        val dm = ctx.getSystemService(DownloadManager::class.java)
        val part = File(model(ctx).path + ".part").apply { delete() }
        val id = dm.enqueue(DownloadManager.Request(Uri.parse(URL))
            .setTitle("Gemma 4 for Recap")
            .setDestinationUri(Uri.fromFile(part))
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED))
        RecapProcessor.prefs(ctx).edit().putLong("gemma_download", id).apply()
        Log.i(TAG, "download $id started")
    }

    /** Renames the finished download into place. Called when the app opens and before processing. */
    fun finishDownload(ctx: Context) {
        val part = File(model(ctx).path + ".part")
        val id = RecapProcessor.prefs(ctx).getLong("gemma_download", -1)
        if (id < 0 || !part.exists()) return
        val dm = ctx.getSystemService(DownloadManager::class.java)
        dm.query(DownloadManager.Query().setFilterById(id)).use { c ->
            if (c.moveToFirst() && c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS)) == DownloadManager.STATUS_SUCCESSFUL) {
                part.renameTo(model(ctx))
                RecapProcessor.prefs(ctx).edit().remove("gemma_download").apply()
                Log.i(TAG, "model ready: ${model(ctx).length()} bytes")
            }
        }
    }

    /** Text on the GPU (Adreno, OpenCL), audio encoder on the CPU; all-CPU if the GPU can't be used. */
    private fun engine(ctx: Context): Engine {
        fun make(gpu: Boolean) = Engine(EngineConfig(
            modelPath = model(ctx).path,
            backend = if (gpu) Backend.GPU() else Backend.CPU(),
            audioBackend = Backend.CPU(),
            cacheDir = ctx.cacheDir.path,
        )).also { it.initialize() }
        return runCatching { make(gpu = true) }.onSuccess { Log.i(TAG, "engine on GPU") }
            .getOrElse { Log.w(TAG, "GPU engine failed, using CPU", it); make(gpu = false) }
    }

    class Result(val transcript: String, val summary: String, val continuation: String? = null)

    /** One text-only decision; does not load or send any audio or transcript. */
    suspend fun decide(ctx: Context, prompt: String): String = withEngine(ctx) { engine ->
        engine.createConversation().use { it.sendMessage(prompt).toString().trim() }
    }

    /** Summarises supplied text, falling back to audio only when no transcript was supplied. */
    suspend fun process(ctx: Context, chunks: List<File>, language: String, system: String,
        supplied: String? = null,
        decisionPrompt: ((String) -> String?)? = null): Result = withEngine(ctx) { engine ->
        val transcript = supplied ?: Speech.checked(transcribe(engine, chunks, language))
        val t = System.currentTimeMillis()
        val summary = if (transcript.isBlank()) "No speech recognised." else
            engine.createConversation().use { it.sendMessage("$system\n\nTranscript:\n$transcript").toString().trim() }
        Log.i(TAG, "summary in ${System.currentTimeMillis() - t} ms")
        val continuation = if (summary.isBlank() || Summariser.rejected(summary)) null else
            decisionPrompt?.invoke(summary)?.let { prompt ->
                try {
                    engine.createConversation().use { it.sendMessage(prompt).toString().trim() }
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "continuation decision failed", e)
                    null
                }
            }
        Result(transcript, summary, continuation)
    }

    /** Listens to the chunks (audio in) and writes what was said, 30 s at a time. */
    private fun transcribe(engine: Engine, chunks: List<File>, language: String): String {
        val parts = mutableListOf<String>()
        for (wav in segments(chunks)) {
            val t = System.currentTimeMillis()
            // A fresh conversation per segment keeps the context small.
            val text = engine.createConversation().use { conv ->
                conv.sendMessage(Contents.of(
                    Content.AudioBytes(wav),
                    Content.Text("Transcribe this audio exactly as spoken. People may speak Vietnamese, English or both; " +
                        "write each part in the language actually spoken and never translate. Output only the transcript. " +
                        "If nobody speaks, output nothing."),
                )).toString().trim()
            }
            Log.i(TAG, "segment ${parts.size}: ${text.length} chars in ${System.currentTimeMillis() - t} ms")
            if (text.isNotBlank()) parts += text
        }
        return parts.joinToString("\n")
    }

    private suspend fun <T> withEngine(ctx: Context, block: (Engine) -> T): T = withContext(Dispatchers.Default) {
        val t0 = System.currentTimeMillis()
        val engine = engine(ctx)
        try {
            Log.i(TAG, "engine ready in ${System.currentTimeMillis() - t0} ms")
            block(engine).also { Log.i(TAG, "done in ${System.currentTimeMillis() - t0} ms") }
        } finally { engine.close() }
    }

    /** Decodes the Ogg chunks to 16 kHz mono PCM and cuts it into WAV segments of [SEGMENT_SEC]. */
    internal fun segments(chunks: List<File>): List<ByteArray> {
        val pcm = ByteArrayOutputStream()
        for (f in chunks) runCatching { OpusDecoder.decodeTo(f, pcm) }.onFailure { Log.w(TAG, "decode ${f.name}", it) }
        val all = pcm.toByteArray()
        val step = OpusDecoder.RATE * 2 * SEGMENT_SEC
        return (all.indices step step).map { wav(all, it, minOf(step, all.size - it)) }
            .filter { it.size > 44 + OpusDecoder.RATE } // skip a tail under half a second
    }

    private fun wav(pcm: ByteArray, off: Int, len: Int): ByteArray {
        val b = ByteBuffer.allocate(44 + len).order(ByteOrder.LITTLE_ENDIAN)
        b.put("RIFF".toByteArray()).putInt(36 + len).put("WAVE".toByteArray())
        b.put("fmt ".toByteArray()).putInt(16).putShort(1).putShort(1)
            .putInt(OpusDecoder.RATE).putInt(OpusDecoder.RATE * 2).putShort(2).putShort(16)
        b.put("data".toByteArray()).putInt(len).put(pcm, off, len)
        return b.array()
    }
}
