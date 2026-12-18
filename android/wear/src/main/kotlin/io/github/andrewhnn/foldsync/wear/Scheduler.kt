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
    internal const val ACTION_PROBE = "io.github.andrewhnn.foldsync.recap.PROBE"
    private const val DEFAULT_GAP_SEC = 240
    internal const val DEFAULT_GAP_MS = DEFAULT_GAP_SEC * 1000L
    private const val RETRY_MS = 180_000L
    private const val STOP_RETRY_MS = 5_000L
    const val ACTION_ALARM = "io.github.andrewhnn.foldsync.recap.ALARM"

    fun prefs(ctx: Context) = ctx.getSharedPreferences("schedule", Context.MODE_PRIVATE)

    fun setSpec(ctx: Context, spec: String) {
        val prefs = prefs(ctx)
        val edit = prefs.edit().putString("spec", spec)
        if (prefs.getString("spec", "").isNullOrBlank() && spec.isNotBlank()) {
            edit.putLong("enabledAt", System.currentTimeMillis())
        }
        edit.apply()
        reschedule(ctx, catchUp = true)
    }

    fun windows(ctx: Context) = runCatching { RecapSchedule.parse(prefs(ctx).getString("spec", "").orEmpty()) }
        .onFailure { Log.w(TAG, "bad schedule", it) }.getOrDefault(emptyList())

    /** Arms the next alarm. With [catchUp], also starts now if we're inside a window (boot, new schedule). */
    fun reschedule(ctx: Context, catchUp: Boolean = false) {
        val w = windows(ctx)
        val now = LocalDateTime.now()
        val inside = RecapSchedule.inside(w, now)
        val am = ctx.getSystemService(AlarmManager::class.java)
        val next = RecapSchedule.next(w, now)
        if (next == null) am.cancel(pending(ctx, false))
        else {
            val (at, isStart) = next
            val ms = at.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
            arm(ctx, AlarmManager.RTC_WAKEUP, ms, pending(ctx, isStart), "window ${if (isStart) "start" else "end"}")
        }
        if (!inside) {
            cancelProbe(ctx)
            am.cancel(retry(ctx))
            if (RecordService.scheduled) end(ctx)
        } else if (catchUp && !RecordService.running) {
            start(ctx)
        }
    }

    internal fun insideWindow(ctx: Context) = RecapSchedule.inside(windows(ctx), LocalDateTime.now())

    internal fun gapMs(ctx: Context) = prefs(ctx).getInt("gapSec", DEFAULT_GAP_SEC).coerceAtLeast(1) * 1000L

    internal fun needsRestart(ctx: Context): Boolean {
        val prefs = prefs(ctx)
        if (prefs.getString("spec", "").isNullOrBlank()) return false
        val since = maxOf(prefs.getLong("lastProbe", 0), prefs.getLong("enabledAt", 0))
        return System.currentTimeMillis() - since >= 2 * gapMs(ctx)
    }

    private fun probe(ctx: Context) = PendingIntent.getBroadcast(
        ctx, 3, Intent(ctx, AlarmReceiver::class.java).setAction(ACTION_PROBE), PendingIntent.FLAG_IMMUTABLE,
    )

    internal fun armProbe(ctx: Context, delayMs: Long): Boolean =
        arm(ctx, AlarmManager.ELAPSED_REALTIME_WAKEUP, android.os.SystemClock.elapsedRealtime() + delayMs, probe(ctx), "probe")

    internal fun cancelProbe(ctx: Context) {
        ctx.getSystemService(AlarmManager::class.java).cancel(probe(ctx))
    }

    private fun arm(ctx: Context, type: Int, at: Long, pending: PendingIntent, name: String): Boolean {
        val am = ctx.getSystemService(AlarmManager::class.java)
        try {
            if (am.canScheduleExactAlarms()) {
                am.setExactAndAllowWhileIdle(type, at, pending)
                EventLog.add(ctx, "alarm armed ($name, exact)")
                return true
            }
        } catch (e: SecurityException) {
            Log.w(TAG, "exact $name alarm denied", e)
            EventLog.add(ctx, "error: exact $name alarm denied")
        }
        return try {
            am.setAndAllowWhileIdle(type, at, pending)
            EventLog.add(ctx, "alarm armed ($name, inexact)")
            true
        } catch (e: SecurityException) {
            Log.w(TAG, "$name alarm denied", e)
            note(ctx, "$name alarm denied")
            EventLog.add(ctx, "error: $name alarm denied")
            false
        }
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
        prefs(ctx).edit().putString("lastEvent", "${java.time.LocalTime.now().withNano(0).toString().take(5)} $text").apply()
    }

    /** Mic time since the stats were last reset, so battery cost can be judged from the watch itself. */
    fun addMic(ctx: Context, ms: Long, kept: Boolean) {
        val p = prefs(ctx)
        if (p.getLong("statsSince", 0) == 0L) p.edit().putLong("statsSince", System.currentTimeMillis()).apply()
        p.edit().putLong("micMs", p.getLong("micMs", 0) + ms).putInt("recs", p.getInt("recs", 0) + 1)
            .putInt("kept", p.getInt("kept", 0) + if (kept) 1 else 0).apply()
    }

    fun addProbeMic(ctx: Context, ms: Long) {
        val p = prefs(ctx)
        val since = p.getLong("statsSince", 0L).takeIf { it > 0L } ?: System.currentTimeMillis()
        p.edit().putLong("statsSince", since)
            .putLong("probeMicMs", p.getLong("probeMicMs", 0L) + ms)
            .putInt("probes", p.getInt("probes", 0) + 1).apply()
    }

    fun statsLine(ctx: Context): String? {
        val p = prefs(ctx); val since = p.getLong("statsSince", 0); if (since == 0L) return null
        val hrs = (System.currentTimeMillis() - since) / 3_600_000.0
        val min = p.getLong("micMs", 0) / 60_000.0
        val probeMin = p.getLong("probeMicMs", 0L) / 60_000.0
        return "Mic %.1f min probing (%d checks), %.1f min recording in %.1f h. Tap to reset."
            .format(probeMin, p.getInt("probes", 0), min, hrs)
    }

    fun resetStats(ctx: Context) { prefs(ctx).edit().remove("statsSince").remove("micMs").remove("probeMicMs").remove("probes").remove("recs").remove("kept").apply() }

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
        val lastProbe = prefs(ctx).getLong("lastProbe", 0)
        out += "Last probe ${if (lastProbe > 0) EventLog.time(lastProbe) else "—"}"
        out += "Alarms fired: ${prefs(ctx).getLong("alarmsFired", 0)}"
        out += "Loop: ${if (RecordService.running) "running" else "dead"}"
        if (CallState.route(ctx) == CallState.Route.PRIVATE) out += "Paused: call"
        QuietModes.active(ctx)?.let { out += "Paused now by: $it" }
        statsLine(ctx)?.let { out += it }
        prefs(ctx).getString("lastEvent", null)?.let { out += "Last: $it" }
        return out
    }

    /** Reads the schedule the Fold published, in case the change event was missed (reinstall, cleared data). */
    fun syncFromPhone(ctx: Context) {
        val uri = android.net.Uri.Builder().scheme("wear").authority("*").path(RecapPaths.SCHEDULE).build()
        com.google.android.gms.wearable.Wearable.getDataClient(ctx).getDataItems(uri).addOnSuccessListener { buf ->
            try {
                val item = buf.firstOrNull() ?: return@addOnSuccessListener
                val map = com.google.android.gms.wearable.DataMapItem.fromDataItem(item).dataMap
                applyPhoneSchedule(ctx, map)
            } finally { buf.release() }
        }
    }

    internal fun applyPhoneSchedule(ctx: Context, map: com.google.android.gms.wearable.DataMap) {
        val prefs = prefs(ctx)
        val spec = map.getString("spec").orEmpty()
        val probeSec = map.getInt("probeSec", 8).coerceIn(3, 60)
        val gapSec = map.getInt("gapSec", 240).coerceIn(30, 1800)
        val scheduleChanged = spec != prefs.getString("spec", "").orEmpty() ||
            probeSec != prefs.getInt("probeSec", 8) || gapSec != prefs.getInt("gapSec", DEFAULT_GAP_SEC)
        prefs.edit().putInt("probeSec", probeSec).putInt("gapSec", gapSec)
            .putLong("diagnosticsUntil", map.getLong("diagnosticsUntil", 0L)).apply()
        if (scheduleChanged) setSpec(ctx, spec)
    }

    internal fun diagnosticsEnabled(ctx: Context): Boolean =
        prefs(ctx).getLong("diagnosticsUntil", 0L) > System.currentTimeMillis()

    @Synchronized
    fun start(ctx: Context): Boolean {
        if (RecordService.running) return true
        if (!insideWindow(ctx)) return false
        val cooldown = LoopRestarts.cooldown(ctx)
        if (cooldown > 0) {
            armProbe(ctx, cooldown)
            return false
        }
        if (RecordService.isStopping) {
            scheduleRetry(ctx, STOP_RETRY_MS)
            return false
        }
        if (ShizukuStarter.startRecording(ctx)) {
            ctx.getSystemService(AlarmManager::class.java).cancel(retry(ctx))
            return true
        }
        val status = "window start failed: Shizuku ${ShizukuStarter.state().name.lowercase().replace('_', ' ')}"
        note(ctx, status)
        EventLog.add(ctx, status)
        scheduleRetry(ctx)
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
        return false
    }

    private fun retry(ctx: Context) = PendingIntent.getBroadcast(ctx, 1,
        Intent(ctx, AlarmReceiver::class.java).setAction(ACTION_ALARM).putExtra("start", true),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    private fun scheduleRetry(ctx: Context, delayMs: Long = RETRY_MS) {
        if (insideWindow(ctx)) {
            arm(ctx, AlarmManager.RTC_WAKEUP, System.currentTimeMillis() + delayMs, retry(ctx), "window retry")
        }
    }

    fun end(ctx: Context) {
        cancelProbe(ctx)
        ctx.getSystemService(NotificationManager::class.java).cancel(2)
        if (RecordService.scheduled) {
            ctx.startService(Intent(ctx, RecordService::class.java).setAction(RecordService.ACTION_STOP)
                .putExtra(RecordService.EXTRA_STOP_REASON, "window ended"))
        }
    }
}

class AlarmReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        val result = goAsync()
        Thread {
            try {
                when (intent.action) {
                    Scheduler.ACTION_PROBE -> {
                        EventLog.alarmFired(ctx, "probe")
                        RecordService.deliverWake(ctx)
                    }
                    Scheduler.ACTION_ALARM -> {
                        val isStart = intent.getBooleanExtra("start", false)
                        EventLog.alarmFired(ctx, if (isStart) "window start" else "window end")
                        EventLog.add(ctx, if (isStart) "window start" else "window end")
                        if (Scheduler.insideWindow(ctx)) Scheduler.start(ctx) else Scheduler.end(ctx)
                    }
                }
                Scheduler.reschedule(ctx, catchUp = intent.action != Scheduler.ACTION_ALARM &&
                    intent.action != Scheduler.ACTION_PROBE)
            } finally {
                result.finish()
            }
        }.start()
    }
}
