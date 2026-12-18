package io.github.andrewhnn.recap

import android.content.Context
import org.json.JSONObject
import java.io.File

data class Recap(
    val id: String,
    val endedAt: Long,
    val minutes: Int,
    val summary: String,
    val transcript: String,
    val error: String? = null,
    val parts: List<RecapPart> = emptyList(),
)

data class RecapPart(val id: String, val endedAt: Long, val minutes: Int, val summary: String, val transcript: String)

fun Recap.allParts(): List<RecapPart> = parts.ifEmpty { listOf(RecapPart(id, endedAt, minutes, summary, transcript)) }

/** Recaps as small JSON files in filesDir/recaps. Audio lives in filesDir/recap-audio/<session> until transcribed. */
object RecapStore {
    fun audioDir(ctx: Context, session: String) = File(ctx.filesDir, "recap-audio/$session")
    private fun dir(ctx: Context) = File(ctx.filesDir, "recaps").apply { mkdirs() }

    fun save(ctx: Context, r: Recap) {
        val json = JSONObject()
            .put("id", r.id).put("endedAt", r.endedAt).put("minutes", r.minutes)
            .put("summary", r.summary).put("transcript", r.transcript).put("error", r.error)
            .put("parts", org.json.JSONArray().apply { r.parts.forEach { p -> put(JSONObject()
                .put("id", p.id).put("endedAt", p.endedAt).put("minutes", p.minutes)
                .put("summary", p.summary).put("transcript", p.transcript)) } })
        File(dir(ctx), "${r.id}.json").writeText(json.toString())
        WatchSync.push(ctx, r)
    }

    fun all(ctx: Context): List<Recap> = dir(ctx).listFiles().orEmpty()
        .mapNotNull { f -> runCatching { parse(JSONObject(f.readText())) }.getOrNull() }
        .sortedByDescending { it.endedAt }

    fun get(ctx: Context, id: String): Recap? = runCatching {
        parse(JSONObject(File(dir(ctx), "$id.json").readText()))
    }.getOrNull()

    fun delete(ctx: Context, id: String) {
        val recap = get(ctx, id)
        File(dir(ctx), "$id.json").delete()
        (recap?.allParts()?.map { it.id } ?: listOf(id)).forEach { audioDir(ctx, it).deleteRecursively() }
        WatchSync.delete(ctx, id)
    }

    /** Restores the exact original records; their audio directories never moved. */
    fun undoMerge(ctx: Context, r: Recap) {
        if (r.allParts().size < 2) return
        r.allParts().forEach { p -> save(ctx, Recap(p.id, p.endedAt, p.minutes, p.summary, p.transcript)) }
    }

    /** The recording's 60 s chunks, in order (empty if none arrived or they were deleted). */
    fun audio(ctx: Context, id: String): List<File> = get(ctx, id)?.allParts()
        ?.flatMap { audioPart(ctx, it.id) } ?: audioPart(ctx, id)

    fun audioPart(ctx: Context, id: String): List<File> =
        audioDir(ctx, id).listFiles { f -> f.name.endsWith(".ogg") }.orEmpty().sortedBy { it.name }

    private fun parse(o: JSONObject) = Recap(
        id = o.getString("id"),
        endedAt = o.getLong("endedAt"),
        minutes = o.optInt("minutes"),
        summary = o.optString("summary"),
        transcript = o.optString("transcript"),
        error = if (o.isNull("error")) null else o.optString("error"),
        parts = o.optJSONArray("parts")?.let { array -> (0 until array.length()).mapNotNull { i ->
            array.optJSONObject(i)?.let { p -> RecapPart(p.getString("id"), p.getLong("endedAt"), p.getInt("minutes"),
                p.optString("summary"), p.optString("transcript")) }
        } } ?: emptyList(),
    )
}
