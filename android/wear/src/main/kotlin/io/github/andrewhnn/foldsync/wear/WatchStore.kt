package io.github.andrewhnn.foldsync.wear

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONObject
import java.io.File

data class WatchRecap(
    val id: String, val title: String, val summary: String, val transcript: String,
    val endedAt: Long, val minutes: Int, val error: String,
    val partChunks: List<Int> = emptyList(), val partTimes: List<Long> = emptyList(),
)

/** Recaps the phone published (RecapSync). JSON in filesDir/items, audio chunks in filesDir/audio/<id>/<n>.ogg. */
object WatchStore {
    val changes = MutableStateFlow(0)
    private fun items(ctx: Context) = File(ctx.filesDir, "items").apply { mkdirs() }
    fun audioDir(ctx: Context, id: String) = File(ctx.filesDir, "audio/$id")

    fun save(ctx: Context, r: WatchRecap) {
        File(items(ctx), "${r.id}.json").writeText(JSONObject().put("id", r.id).put("title", r.title).put("summary", r.summary)
            .put("transcript", r.transcript).put("endedAt", r.endedAt).put("minutes", r.minutes).put("error", r.error)
            .put("partChunks", org.json.JSONArray(r.partChunks)).put("partTimes", org.json.JSONArray(r.partTimes)).toString())
        changes.value++
    }

    fun delete(ctx: Context, id: String) {
        File(items(ctx), "$id.json").delete()
        audioDir(ctx, id).deleteRecursively()
        changes.value++
    }

    fun all(ctx: Context): List<WatchRecap> = items(ctx).listFiles().orEmpty()
        .mapNotNull { f -> runCatching { parse(JSONObject(f.readText())) }.getOrNull() }.sortedByDescending { it.endedAt }

    fun get(ctx: Context, id: String): WatchRecap? = all(ctx).firstOrNull { it.id == id }

    fun audio(ctx: Context, id: String): List<File> =
        audioDir(ctx, id).listFiles { f -> f.name.endsWith(".ogg") }.orEmpty().sortedBy { it.name.removeSuffix(".ogg").toIntOrNull() ?: 0 }

    private fun parse(o: JSONObject) = WatchRecap(o.getString("id"), o.optString("title"), o.optString("summary"),
        o.optString("transcript"), o.getLong("endedAt"), o.optInt("minutes"), o.optString("error"),
        o.optJSONArray("partChunks")?.let { a -> (0 until a.length()).map { a.getInt(it) } } ?: emptyList(),
        o.optJSONArray("partTimes")?.let { a -> (0 until a.length()).map { a.getLong(it) } } ?: emptyList())
}
