package io.github.andrewhnn.foldsync.wear

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * Starts and stops scheduled recaps. At a window's start it asks Shizuku (running as adb shell on the watch)
 * to start RecordService, because only a shell or user start gets the mic on Wear OS 7. Without Shizuku it
 * posts a "Start recap" notification instead; tapping it is a user start. The mic is open only inside a window.
 */
object Scheduler {
    private const val TAG = "RecapSchedule"
    const val ACTION_ALARM = "io.github.andrewhnn.foldsync.recap.ALARM"

    fun prefs(ctx: Context) = ctx.getSharedPreferences("schedule", Context.MODE_PRIVATE)

    fun setSpec(ctx: Context, spec: String) {
        prefs(ctx).edit().putString("spec", spec).apply()
        reschedule(ctx, catchUp = true)
    }

    fun windows(ctx: Context) = runCatching { RecapSchedule.parse(prefs(ctx).getString("spec", "").orEmpty()) }
        .onFailure { Log.w(TAG, "bad schedule", it) }.getOrDefault(emptyList())

    /** Arms the next alarm. With [catchUp], also starts now if we're inside a window (boot, new schedule). */
    fun reschedule(ctx: Context, catchUp: Boolean = false) {
        val w = windows(ctx)
        val now = LocalDateTime.now()
        if (catchUp && RecapSchedule.inside(w, now) && !RecordService.running) start(ctx)
        val am = ctx.getSystemService(AlarmManager::class.java)
        val (at, isStart) = RecapSchedule.next(w, now) ?: return am.cancel(pending(ctx, false))
        val ms = at.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, ms, pending(ctx, isStart))
        Log.i(TAG, "next ${if (isStart) "start" else "end"} at $at")
    }

    private fun pending(ctx: Context, isStart: Boolean) = PendingIntent.getBroadcast(
        ctx, 0, Intent(ctx, AlarmReceiver::class.java).setAction(ACTION_ALARM).putExtra("start", isStart),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    fun start(ctx: Context) {
        if (ShizukuStarter.startRecording(ctx)) return
        // No Shizuku: ask. A tap on the notification's action is a user start, so the mic works.
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("sched", "Scheduled recaps", NotificationManager.IMPORTANCE_HIGH))
        val go = PendingIntent.getForegroundService(ctx, 2,
            Intent(ctx, RecordService::class.java).setAction(RecordService.ACTION_START).putExtra(RecordService.EXTRA_SCHEDULED, true),
            PendingIntent.FLAG_IMMUTABLE)
        nm.notify(2, Notification.Builder(ctx, "sched")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("Scheduled recap")
            .setContentText("Tap Start to begin listening")
            .setContentIntent(go)
            .setAutoCancel(true)
            .addAction(Notification.Action.Builder(null, "Start", go).build())
            .build())
    }

    fun end(ctx: Context) {
        ctx.getSystemService(NotificationManager::class.java).cancel(2)
        if (RecordService.running && RecordService.scheduled) {
            ctx.startService(Intent(ctx, RecordService::class.java).setAction(RecordService.ACTION_STOP))
        }
    }
}

class AlarmReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        when (intent.action) {
            Scheduler.ACTION_ALARM -> if (intent.getBooleanExtra("start", false)) Scheduler.start(ctx) else Scheduler.end(ctx)
        }
        // Boot, app update, time or zone change, or an alarm: re-arm (and catch up if inside a window).
        Scheduler.reschedule(ctx, catchUp = intent.action != Scheduler.ACTION_ALARM)
    }
}
