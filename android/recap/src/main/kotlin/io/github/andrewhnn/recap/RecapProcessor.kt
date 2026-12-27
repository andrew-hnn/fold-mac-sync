package io.github.andrewhnn.recap

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * A finished recording is saved as a pending recap with its audio. The summary is written later, while the phone
 * is charging and idle ([SummaryJob]), or at once when the user taps "Summarise now". The model lives in Agent.
 */
object RecapProcessor {
    private const val TAG = "Recap"
    private const val MISSING = "didn't arrive from the watch"
    /** After a failed run (model missing, request error) wait this long before the job tries again, so it can't loop. */
    private const val RETRY_MS = 6 * 60 * 60_000L
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val lock = Mutex() // one model request at a time
    /** Bumped on every saved recap so the Recaps screen reloads. */
    val changes = MutableStateFlow(0)

    fun prefs(ctx: Context) = ctx.getSharedPreferences("recap", Context.MODE_PRIVATE)

    /** The watch ended a session: keep the audio, add a pending recap and let the charging job pick it up. */
    fun onSessionEnded(ctx: Context, session: String, expectedChunks: Int) {
        val chunks = RecapStore.audio(ctx, session).size
        val missing = expectedChunks - chunks
        val note = if (missing > 0) "$missing minute(s) of audio $MISSING" else null
        RecapStore.save(ctx, Recap(session, System.currentTimeMillis(), chunks, "", note, pending = true))
        changes.value++
        SummaryJob.schedule(ctx)
    }

    /** Summarises these recaps (or every pending one) now, whatever the charge state, in [ProcessingService]. */
    fun summariseNow(ctx: Context, ids: List<String> = emptyList()) {
        val i = Intent(ctx, ProcessingService::class.java).putExtra(ProcessingService.EXTRA_FORCE, true)
            .putStringArrayListExtra(ProcessingService.EXTRA_IDS, ArrayList(ids))
        runCatching { ctx.startForegroundService(i) }.onFailure {
            Log.w(TAG, "foreground service not allowed, summarising in place", it)
            run(ctx, ids.toSet(), force = true)
        }
    }

    /** Marks a finished recap pending again so "Redo summary" goes through the same path. */
    fun redo(ctx: Context, id: String) {
        val r = RecapStore.get(ctx, id) ?: return
        RecapStore.save(ctx, r.copy(pending = true, error = null))
        changes.value++
        summariseNow(ctx, listOf(id))
    }

    fun charging(ctx: Context): Boolean {
        val s = ctx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        return (s?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0
    }

    /** Summarises pending recaps oldest first. Without [force] it stops as soon as the phone is unplugged. */
    fun run(ctx: Context, ids: Set<String> = emptySet(), force: Boolean) = scope.launch {
        lock.withLock {
            val todo = RecapStore.pending(ctx).filter { ids.isEmpty() || it.id in ids }
            Log.i(TAG, "${todo.size} pending recap(s), force=$force")
            for (r in todo) {
                if (!force && !charging(ctx)) { Log.i(TAG, "unplugged, stopping"); break }
                val updated = try {
                    val summary = Summary.summarise(ctx, RecapStore.audio(ctx, r.id))
                    val note = r.error?.takeIf { it.contains(MISSING) }
                    r.copy(summary = summary, error = note, pending = false, minutes = RecapStore.audio(ctx, r.id).size)
                } catch (e: Exception) {
                    Log.w(TAG, "recap ${r.id} not summarised", e)
                    // Stays pending so the next charge, or a tap, tries again; the message says what to fix.
                    r.copy(error = e.message ?: e.toString(), pending = true)
                }
                RecapStore.save(ctx, updated)
                changes.value++
                if (!updated.pending) notify(ctx, updated)
                else if (!force && (updated.error == ModelClient.NOT_AVAILABLE || updated.error == ModelClient.REFUSED)) break // every other one would fail the same way
            }
            if (RecapStore.pending(ctx).isNotEmpty()) SummaryJob.schedule(ctx, RETRY_MS)
        }
    }

    private fun notify(ctx: Context, r: Recap) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("recaps", "Recaps", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(ctx, 0, Intent(ctx, RecapsActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        nm.notify(r.id.hashCode(), Notification.Builder(ctx, "recaps")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("Recap ready")
            .setContentText(WatchSync.title(r))
            .setContentIntent(open)
            .setAutoCancel(true)
            .build())
    }
}
