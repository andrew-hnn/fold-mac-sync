package io.github.andrewhnn.agent

import android.app.DownloadManager
import android.content.Context
import android.net.Uri
import android.util.Log
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Content
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import java.io.File

/**
 * Gemma 4 E4B through LiteRT-LM: takes audio directly and runs without AICore, so nothing leaves the phone.
 * The model (~3.5 GB) is downloaded on demand into the app's external files dir.
 */
object Gemma {
    private const val TAG = "AgentGemma"
    const val FILE = "gemma-4-E4B-it.litertlm"
    private const val URL = "https://huggingface.co/litert-community/gemma-4-E4B-it-litert-lm/resolve/main/$FILE"
    private const val MIN_BYTES = 3_400_000_000L

    /** Audio costs about 26 tokens per second, so 4096 holds about 2.5 minutes. 16384 crashed the Fold. */
    const val DEFAULT_TOKENS = 4096
    const val MAX_TOKENS = 8192

    fun model(ctx: Context) = File(ctx.getExternalFilesDir(null), FILE)
    fun available(ctx: Context) = model(ctx).length() >= MIN_BYTES

    fun status(ctx: Context): String {
        val f = model(ctx)
        val partial = File(f.path + ".part")
        return when {
            available(ctx) -> "Gemma 4 E4B: ready (${f.length() / 1_000_000} MB)"
            partial.exists() -> "Gemma 4 E4B: downloading (${partial.length() / 1_000_000} MB so far)"
            else -> "Gemma 4 E4B: not downloaded (~3.5 GB)"
        }
    }

    /** Starts the model download with the system download manager (survives the app closing; shows progress). */
    fun download(ctx: Context) {
        if (available(ctx)) return
        val dm = ctx.getSystemService(DownloadManager::class.java)
        val part = File(model(ctx).path + ".part").apply { delete() }
        val id = dm.enqueue(DownloadManager.Request(Uri.parse(URL))
            .setTitle("Gemma 4 for Agent")
            .setDestinationUri(Uri.fromFile(part))
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED))
        prefs(ctx).edit().putLong("gemma_download", id).apply()
        Log.i(TAG, "download $id started")
    }

    /** Renames the finished download into place. Called when the app opens and before processing. */
    fun finishDownload(ctx: Context) {
        val part = File(model(ctx).path + ".part")
        val id = prefs(ctx).getLong("gemma_download", -1)
        if (id < 0 || !part.exists()) return
        val dm = ctx.getSystemService(DownloadManager::class.java)
        dm.query(DownloadManager.Query().setFilterById(id)).use { c ->
            if (c.moveToFirst() && c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS)) == DownloadManager.STATUS_SUCCESSFUL) {
                part.renameTo(model(ctx))
                prefs(ctx).edit().remove("gemma_download").apply()
                Log.i(TAG, "model ready: ${model(ctx).length()} bytes")
            }
        }
    }

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("agent", Context.MODE_PRIVATE)

    class Loaded(val engine: Engine, val backend: String, val loadMs: Long)

    /** Loads the model: text on the GPU, else the CPU; audio always on the CPU. The caller closes the engine. */
    fun open(ctx: Context, tokens: Int = DEFAULT_TOKENS): Loaded {
        val t0 = System.currentTimeMillis()
        fun make(gpu: Boolean) = Engine(EngineConfig(
            modelPath = model(ctx).path,
            backend = if (gpu) Backend.GPU() else Backend.CPU(),
            audioBackend = Backend.CPU(),
            maxNumTokens = tokens.coerceIn(512, MAX_TOKENS),
            cacheDir = ctx.cacheDir.path,
        )).also { it.initialize() }
        var backend = "GPU"
        val engine = runCatching { make(gpu = true) }.getOrElse {
            Log.w(TAG, "GPU engine failed, using CPU", it)
            backend = "CPU"
            make(gpu = false)
        }
        return Loaded(engine, backend, System.currentTimeMillis() - t0)
    }

    /** One answer in a fresh conversation, from WAV clips (may be empty) followed by the prompt. */
    fun answer(engine: Engine, clips: List<ByteArray>, prompt: String): String {
        val parts: List<Content> = clips.map { Content.AudioBytes(it) } + Content.Text(prompt)
        return engine.createConversation().use { it.sendMessage(Contents.of(*parts.toTypedArray())).toString().trim() }
    }
}
