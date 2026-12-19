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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Gemma 4 E2B through LiteRT-LM: an open, audio-native model that runs on any phone (no AICore), so the
 * Fold6 can listen to the watch's audio and write the recap with nothing leaving the phone.
 * The model (~2.6 GB) is downloaded on demand into the app's external files dir.
 */
object Gemma {
    private const val TAG = "AgentGemma"
    const val FILE = "gemma-4-E2B-it.litertlm"
    private const val URL = "https://huggingface.co/litert-community/gemma-4-E2B-it-litert-lm/resolve/main/$FILE"
    private const val MIN_BYTES = 2_000_000_000L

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

    /** One audio clip in, one answer out; reports load and answer times so the probe can show them. */
    class Timed(val text: String, val loadMs: Long, val answerMs: Long, val backend: String)

    suspend fun ask(ctx: Context, wav: ByteArray, system: String): Timed = withContext(Dispatchers.Default) {
        val t0 = System.currentTimeMillis()
        var backend = "GPU"
        val engine = runCatching { make(ctx, gpu = true) }.getOrElse { Log.w(TAG, "GPU engine failed", it); backend = "CPU"; make(ctx, gpu = false) }
        val loadMs = System.currentTimeMillis() - t0
        try {
            val t1 = System.currentTimeMillis()
            val text = engine.createConversation().use { conv ->
                conv.sendMessage(Contents.of(Content.AudioBytes(wav), Content.Text(system))).toString().trim()
            }
            Timed(text, loadMs, System.currentTimeMillis() - t1, backend)
        } finally { engine.close() }
    }

    /** A loaded engine (GPU, else CPU) for callers that keep it warm. The caller closes it. */
    fun open(ctx: Context): Engine = runCatching { make(ctx, gpu = true) }.getOrElse { Log.w(TAG, "GPU engine failed", it); make(ctx, gpu = false) }

    private fun make(ctx: Context, gpu: Boolean) = Engine(EngineConfig(
        modelPath = model(ctx).path,
        backend = if (gpu) Backend.GPU() else Backend.CPU(),
        audioBackend = Backend.CPU(),
        cacheDir = ctx.cacheDir.path,
    )).also { it.initialize() }
}
