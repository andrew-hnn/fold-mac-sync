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
        // Listen turned off (or outside every window) while a scheduled session runs: stop it now, not at the next alarm.
        if (!RecapSchedule.inside(w, now) && RecordService.running && RecordService.scheduled) end(ctx)
        val am = ctx.getSystemService(AlarmManager::class.java)
        val (at, isStart) = RecapSchedule.next(w, now) ?: return am.cancel(pending(ctx, false))
        val ms = at.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        arm(am, ms, pending(ctx, isStart))
        Log.i(TAG, "next ${if (isStart) "start" else "end"} at $at")
    }

    fun arm(am: AlarmManager, at: Long, intent: PendingIntent) {
        if (am.canScheduleExactAlarms()) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, intent)
        else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, intent)
    }

    private fun pending(ctx: Context, isStart: Boolean) = PendingIntent.getBroadcast(
        ctx, 0, Intent(ctx, AlarmReceiver::class.java).setAction(ACTION_ALARM).putExtra("start", isStart),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    fun ignoresBattery(ctx: Context) = ctx.getSystemService(android.os.PowerManager::class.java).isIgnoringBatteryOptimizations(ctx.packageName)

    /** Asks for the battery-optimisation exemption (a reinstall or a new package starts without it). */
    fun requestBatteryExemption(ctx: Context) {
        val uri = android.net.Uri.parse("package:${ctx.packageName}")
        runCatching { ctx.startActivity(Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            .recoverCatching { ctx.startActivity(Intent(android.provider.Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            .onFailure { Log.w(TAG, "battery exemption screen not available", it) }
    }

    /** One line about what the schedule did last, shown on the watch home screen (no adb needed to see it). */
    fun note(ctx: Context, text: String) {
        val p = prefs(ctx)
        val event = "${java.time.LocalTime.now().withNano(0)} $text"
        val history = p.getString("events", "").orEmpty().lineSequence().filter { it.isNotBlank() }.toList()
        p.edit().putString("events", (history + event).takeLast(30).joinToString("\n")).apply()
    }

    fun probe(ctx: Context, result: String) {
        prefs(ctx).edit().putLong("lastProbe", System.currentTimeMillis()).apply()
        note(ctx, "probe: $result")
    }

    fun stale(ctx: Context): Boolean {
        val p = prefs(ctx)
        if (p.getString("spec", "").isNullOrBlank()) return false
        val last = p.getLong("lastProbe", 0L).takeIf { it > 0 } ?: p.getLong("serviceStart", 0L)
        return last > 0 && System.currentTimeMillis() - last > p.getInt("gapSec", 180) * 2_000L
    }

    /** Mic time since the stats were last reset, so battery cost can be judged from the watch itself. */
    fun addMic(ctx: Context, ms: Long, kept: Boolean) {
        val p = prefs(ctx)
        if (p.getLong("statsSince", 0) == 0L) p.edit().putLong("statsSince", System.currentTimeMillis()).apply()
        p.edit().putLong("micMs", p.getLong("micMs", 0) + ms).putInt("recs", p.getInt("recs", 0) + 1)
            .putInt("kept", p.getInt("kept", 0) + if (kept) 1 else 0).apply()
    }

    fun statsLine(ctx: Context): String? {
        val p = prefs(ctx); val since = p.getLong("statsSince", 0); if (since == 0L) return null
        val hrs = (System.currentTimeMillis() - since) / 3_600_000.0
        val min = p.getLong("micMs", 0) / 60_000.0
        return "Mic on %.1f min in %.1f h (%d listens, %d kept). Tap here to reset.".format(min, hrs, p.getInt("recs", 0), p.getInt("kept", 0))
    }

    fun resetStats(ctx: Context) { prefs(ctx).edit().remove("statsSince").remove("micMs").remove("recs").remove("kept").apply() }

    /** The schedule's state in plain lines for the watch home screen. */
    fun status(ctx: Context): List<String> {
        val out = mutableListOf<String>()
        val spec = prefs(ctx).getString("spec", "").orEmpty()
        if (spec.isBlank()) out += "Automatic listening is off. Turn on Listen for conversations in Recap on your Fold: Settings."
        else {
            out += if (spec == "daily 00:00-23:59") "Listening all day (set on your Fold)" else "Schedule: $spec"
            if (spec != "daily 00:00-23:59") RecapSchedule.next(windows(ctx), LocalDateTime.now())?.let { (at, isStart) ->
                out += "Next ${if (isStart) "start" else "end"}: ${at.dayOfWeek.name.take(3)} ${at.toLocalTime().toString().take(5)}"
            }
        }
        out += if (ignoresBattery(ctx)) "Battery: unrestricted" else "Battery: OPTIMISED. Windows can be skipped. Tap Allow background running."
        out += when (ShizukuStarter.state()) {
            ShizukuStarter.State.READY -> "Shizuku: ready"
            ShizukuStarter.State.NO_PERMISSION -> "Shizuku is running but Recap isn't allowed in it. Tap Allow Shizuku."
            ShizukuStarter.State.NOT_RUNNING -> "Shizuku: Recap can't reach it. Start Shizuku, then reopen Recap."
        }
        QuietModes.active(ctx)?.let { out += "Paused now by: $it" }
        statsLine(ctx)?.let { out += it }
        val p = prefs(ctx)
        p.getLong("lastProbe", 0L).takeIf { it > 0 }?.let {
            out += "Last probe: ${java.time.Instant.ofEpochMilli(it).atZone(ZoneId.systemDefault()).toLocalTime().withNano(0)}"
        }
        out += "Alarms: ${p.getInt("alarms", 0)}"
        out += "Events (latest first):"
        out += p.getString("events", "").orEmpty().lineSequence().filter { it.isNotBlank() }.toList().asReversed()
        return out
    }

    /** Reads the schedule the Fold published, in case the change event was missed (reinstall, cleared data). */
    fun syncFromPhone(ctx: Context) {
        val uri = android.net.Uri.Builder().scheme("wear").authority("*").path(RecapPaths.SCHEDULE).build()
        com.google.android.gms.wearable.Wearable.getDataClient(ctx).getDataItems(uri).addOnSuccessListener { buf ->
            try {
                val item = buf.firstOrNull() ?: return@addOnSuccessListener
                val map = com.google.android.gms.wearable.DataMapItem.fromDataItem(item).dataMap
                val spec = map.getString("spec").orEmpty()
                if (spec != prefs(ctx).getString("spec", "").orEmpty()) {
                    prefs(ctx).edit()
                        .putInt("probeSec", map.getInt("probeSec", 10).coerceIn(3, 60))
                        .putInt("gapSec", map.getInt("gapSec", 180).coerceIn(30, 1800)).apply()
                    setSpec(ctx, spec)
                    note(ctx, "schedule received from the Fold")
                }
            } finally { buf.release() }
        }
    }

    fun start(ctx: Context) {
        if (RecordService.running) return
        if (ShizukuStarter.startRecording(ctx)) { note(ctx, "window started"); return }
        note(ctx, "window start: Shizuku ${ShizukuStarter.state().name.lowercase().replace('_', ' ')}, posted a Start notification")
        scheduleRetry(ctx)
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

    /** A start that failed (Shizuku not ready yet) is tried again in 3 minutes while the window lasts. */
    private fun scheduleRetry(ctx: Context) {
        if (!RecapSchedule.inside(windows(ctx), LocalDateTime.now())) return
        val retry = PendingIntent.getBroadcast(ctx, 1,
            Intent(ctx, AlarmReceiver::class.java).setAction(ACTION_ALARM).putExtra("start", true),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        arm(ctx.getSystemService(AlarmManager::class.java), System.currentTimeMillis() + 180_000, retry)
    }

    fun end(ctx: Context) {
        ctx.getSystemService(NotificationManager::class.java).cancel(2)
        if (RecordService.running && RecordService.scheduled) {
            ctx.startService(Intent(ctx, RecordService::class.java).setAction(RecordService.ACTION_STOP)
                .putExtra(RecordService.EXTRA_REASON, if (prefs(ctx).getString("spec", "").isNullOrBlank()) "listening disabled" else "schedule ended"))
        }
    }
}

class AlarmReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        Scheduler.prefs(ctx).let { it.edit().putInt("alarms", it.getInt("alarms", 0) + 1).apply() }
        Scheduler.note(ctx, "alarm fired: ${intent.action} ${if (intent.getBooleanExtra("start", false)) "start" else "end"}")
        // Starting waits for Shizuku's binder after a cold start, so work off the main thread.
        val result = goAsync()
        Thread {
            try {
                when (intent.action) {
                    Scheduler.ACTION_ALARM -> if (intent.getBooleanExtra("start", false)) Scheduler.start(ctx) else Scheduler.end(ctx)
                }
                // Boot, app update, time or zone change, or an alarm: re-arm (and catch up if inside a window).
                Scheduler.reschedule(ctx, catchUp = intent.action != Scheduler.ACTION_ALARM)
            } finally { result.finish() }
        }.start()
    }
}
