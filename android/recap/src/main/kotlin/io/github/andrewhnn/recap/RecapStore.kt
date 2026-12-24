package io.github.andrewhnn.recap

import android.content.Context
import org.json.JSONObject
import java.io.File

data class Recap(
    val id: String,
    val endedAt: Long,
    val minutes: Int,
    val summary: String,
    val error: String? = null,
    /** Audio is saved but not summarised yet; it waits for the phone to charge, or for "Summarise now". */
    val pending: Boolean = false,
)

/** Recaps as small JSON files in filesDir/recaps. Audio lives in filesDir/recap-audio/<session> with the recap. */
object RecapStore {
    fun audioDir(ctx: Context, session: String) = File(ctx.filesDir, "recap-audio/$session")
    private fun dir(ctx: Context) = File(ctx.filesDir, "recaps").apply { mkdirs() }

    fun save(ctx: Context, r: Recap) {
        val json = JSONObject()
            .put("id", r.id).put("endedAt", r.endedAt).put("minutes", r.minutes)
            .put("summary", r.summary).put("error", r.error).put("pending", r.pending)
        File(dir(ctx), "${r.id}.json").writeText(json.toString())
        WatchSync.push(ctx, r)
    }

    fun all(ctx: Context): List<Recap> = dir(ctx).listFiles().orEmpty()
        .mapNotNull { f -> runCatching { parse(JSONObject(f.readText())) }.getOrNull() }
        .sortedByDescending { it.endedAt }

    fun get(ctx: Context, id: String): Recap? = all(ctx).firstOrNull { it.id == id }

    fun pending(ctx: Context): List<Recap> = all(ctx).filter { it.pending }.sortedBy { it.endedAt }

    fun delete(ctx: Context, id: String) {
        File(dir(ctx), "$id.json").delete()
        audioDir(ctx, id).deleteRecursively()
        WatchSync.delete(ctx, id)
    }

    /** The recording's 60 s chunks, in order (empty if none arrived or they were deleted). */
    fun audio(ctx: Context, id: String): List<File> =
        audioDir(ctx, id).listFiles { f -> f.name.endsWith(".ogg") }.orEmpty().sortedBy { it.name }

    private fun parse(o: JSONObject) = Recap(
        id = o.getString("id"),
        endedAt = o.getLong("endedAt"),
        minutes = o.optInt("minutes"),
        summary = o.optString("summary"),
        error = if (o.isNull("error")) null else o.optString("error"),
        pending = o.optBoolean("pending", false),
    )
}
