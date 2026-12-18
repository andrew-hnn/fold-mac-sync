package io.github.andrewhnn.foldsync.wear

import android.content.Context
import android.util.AtomicFile
import android.util.Log
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

internal object EventLog {
    private const val LIMIT = 30
    private const val PANEL_LIMIT = 8
    private val timeFormat = DateTimeFormatter.ofPattern("HH:mm:ss")

    @Synchronized
    fun add(ctx: Context, message: String) {
        val file = file(ctx)
        try {
            val line = "${time(System.currentTimeMillis())} ${message.replace('\n', ' ')}"
            val lines = (read(file) + line).takeLast(LIMIT)
            val out = file.startWrite()
            try {
                out.write(lines.joinToString("\n").toByteArray())
                file.finishWrite(out)
            } catch (e: Exception) {
                file.failWrite(out)
                throw e
            }
        } catch (e: Exception) {
            Log.w("RecapEvents", "Unable to save event", e)
        }
    }

    @Synchronized
    fun alarmFired(ctx: Context, name: String) {
        val prefs = Scheduler.prefs(ctx)
        val count = prefs.getLong("alarmsFired", 0) + 1
        prefs.edit().putLong("alarmsFired", count).apply()
        add(ctx, "alarm fired #$count ($name)")
    }

    @Synchronized
    fun latest(ctx: Context): List<String> = try {
        read(file(ctx)).takeLast(PANEL_LIMIT).asReversed()
    } catch (e: Exception) {
        Log.w("RecapEvents", "Unable to read events", e)
        emptyList()
    }

    fun time(ms: Long): String = Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).format(timeFormat)

    private fun file(ctx: Context) = AtomicFile(File(ctx.filesDir, "listening-events.log"))

    private fun read(file: AtomicFile): List<String> = try {
        file.openRead().bufferedReader().use { it.readLines() }
    } catch (_: java.io.FileNotFoundException) {
        emptyList()
    }
}
