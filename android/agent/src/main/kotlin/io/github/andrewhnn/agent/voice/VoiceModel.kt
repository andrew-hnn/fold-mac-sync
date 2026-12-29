package io.github.andrewhnn.agent.voice

import android.app.DownloadManager
import android.content.Context
import android.net.Uri
import java.io.File
import java.security.MessageDigest

/** The files of the voice, DongLao-TTS. They are downloaded once, when the user asks for them, and checked against what was tested. */
object VoiceModel {
    private class Part(val name: String, val from: String, val bytes: Long, val sha256: String)

    const val MODEL = "donglao.gguf"
    const val DICTIONARY = "sea_g2p.bin"
    private val PARTS = listOf(
        Part(MODEL, "https://huggingface.co/DongLao/DongLao-TTS-v1-f16-gguf/resolve/1c81f6bbb61989c5628219f395fa309d72d463e0/student-f16.gguf", 81_035_584, "c90f1b21cc49ce8622fcc01000d8c4740ab64ab3f16e8751aefe4be00fde8c40"),
        Part(DICTIONARY, "https://raw.githubusercontent.com/pnnbao97/sea-g2p/dae5ca83ea45f356c43bdb70a1bcd42e8729ff16/python/sea_g2p/sea_g2p.bin", 62_829_820, "4346e690d0711ebc5231e7a42c5c88aaf6e40377e894b4617c018fd81c6f4096"),
    )

    /** [news] is how the download stands, empty when there is none. */
    class State(val ready: Boolean, val news: String, val busy: Boolean = false)

    private fun folder(ctx: Context) = File(ctx.getExternalFilesDir(null), "voice")
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("voice", Context.MODE_PRIVATE)

    fun file(ctx: Context, name: String) = File(folder(ctx), name)
    fun ready(ctx: Context) = PARTS.all { file(ctx, it.name).length() == it.bytes }

    /** Fetches what is missing with Android's own downloader, which goes on when Agent is closed. */
    @Synchronized fun download(ctx: Context) {
        val dm = ctx.getSystemService(DownloadManager::class.java)
        if (ids(ctx).isNotEmpty()) dm.remove(*ids(ctx).values.toLongArray())
        folder(ctx).mkdirs()
        val ids = PARTS.filter { file(ctx, it.name).length() != it.bytes }.associate { part ->
            val file = partly(ctx, part).apply { delete() }
            part.name to dm.enqueue(DownloadManager.Request(Uri.parse(part.from)).setTitle("Voice for Agent").setDestinationUri(Uri.fromFile(file)))
        }
        save(ctx, ids, failed = false)
    }

    /** Puts the files that have arrived in their place, and says how it stands. Not for the main thread. */
    @Synchronized fun finish(ctx: Context): State {
        val ids = ids(ctx).toMutableMap()
        if (ids.isEmpty()) return State(ready(ctx), if (!ready(ctx) && prefs(ctx).getBoolean("failed", false)) FAILED else "")
        val dm = ctx.getSystemService(DownloadManager::class.java)
        var here = PARTS.filter { it.name !in ids }.sumOf { it.bytes }
        var failed = false
        for (part in PARTS) {
            val id = ids[part.name] ?: continue
            // One that is gone was cancelled in the notification.
            var status = DownloadManager.STATUS_FAILED
            var bytes = 0L
            dm.query(DownloadManager.Query().setFilterById(id)).use { c ->
                if (c.moveToFirst()) {
                    status = c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))
                    bytes = c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR))
                }
            }
            when (status) {
                DownloadManager.STATUS_SUCCESSFUL -> {
                    val file = partly(ctx, part)
                    if (file.length() == part.bytes && hash(file) == part.sha256 && file.renameTo(file(ctx, part.name))) { ids -= part.name; here += part.bytes; dm.remove(id) } else failed = true
                }
                DownloadManager.STATUS_FAILED -> failed = true
                else -> here += bytes
            }
        }
        if (failed) { if (ids.isNotEmpty()) dm.remove(*ids.values.toLongArray()); ids.clear() }
        save(ctx, ids, failed)
        return State(ready(ctx), if (failed) FAILED else if (ids.isEmpty()) "" else "Downloading, ${mb(here)} of ${mb(PARTS.sumOf { it.bytes })} MB", busy = ids.isNotEmpty())
    }

    private fun mb(bytes: Long) = (bytes + 500_000) / 1_000_000
    private fun partly(ctx: Context, part: Part) = File(folder(ctx), part.name + ".part")
    private fun ids(ctx: Context) = PARTS.mapNotNull { p -> prefs(ctx).getLong("download ${p.name}", -1).takeIf { it >= 0 }?.let { p.name to it } }.toMap()
    private fun save(ctx: Context, ids: Map<String, Long>, failed: Boolean) = prefs(ctx).edit().apply {
        for (p in PARTS) ids[p.name]?.let { putLong("download ${p.name}", it) } ?: remove("download ${p.name}")
        putBoolean("failed", failed)
    }.apply()

    private fun hash(file: File): String {
        val sha = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input -> val part = ByteArray(1 shl 16); while (true) { val n = input.read(part); if (n < 0) break; sha.update(part, 0, n) } }
        return sha.digest().joinToString("") { "%02x".format(it) }
    }

    private const val FAILED = "The download didn’t work. Try again on Wi-Fi."
}
