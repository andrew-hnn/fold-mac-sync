package io.github.andrewhnn.agent

import android.content.Context
import android.util.AtomicFile
import io.github.andrewhnn.agent.task.Work
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import java.io.File

/** What Agent did, newest first. It can name places and people, so it stays on the phone and is never logged. */
object History {
    private const val MOST = 100
    private val mutable = MutableStateFlow<List<Entry>?>(null)
    /** Null until [load]. */
    val entries: StateFlow<List<Entry>?> = mutable.asStateFlow()

    @Synchronized fun load(ctx: Context): List<Entry> = mutable.value ?: read(ctx).also { mutable.value = it }

    @Synchronized fun add(ctx: Context, work: Work) {
        val before = load(ctx)
        // The time is the id, so two in the same millisecond must differ.
        val time = maxOf(System.currentTimeMillis(), (before.firstOrNull()?.time ?: 0) + 1)
        save(ctx, (listOf(Entry(time, work)) + before).take(MOST))
    }

    @Synchronized fun remove(ctx: Context, time: Long) = save(ctx, load(ctx).filter { it.time != time })
    @Synchronized fun clear(ctx: Context) = save(ctx, emptyList())

    /** A file that can't be read counts as empty. */
    private fun read(ctx: Context): List<Entry> = runCatching {
        val all = JSONArray(file(ctx).readFully().decodeToString())
        List(all.length()) { Entry.of(all.getJSONObject(it)) }
    }.getOrDefault(emptyList())

    private fun save(ctx: Context, entries: List<Entry>) {
        mutable.value = entries
        val file = file(ctx)
        val out = file.startWrite()
        try {
            out.write(JSONArray(entries.map { it.json() }).toString().toByteArray())
            file.finishWrite(out)
        } catch (e: java.io.IOException) { file.failWrite(out) }
    }

    private fun file(ctx: Context) = AtomicFile(File(ctx.filesDir, "history.json"))
}
