package io.github.andrewhnn.agent.glance

import android.app.AlarmManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.CalendarContract
import android.util.Log
import android.widget.RemoteViews
import io.github.andrewhnn.agent.Calendar
import io.github.andrewhnn.agent.MainActivity
import io.github.andrewhnn.agent.R
import io.github.andrewhnn.agent.task.Agenda
import java.time.LocalDateTime
import java.time.ZoneId
import kotlin.concurrent.thread

/**
 * The next event, in the row of widgets on Samsung's lock screen (docs/agent.md). It does nothing between changes: the calendar wakes it
 * when an event changes, and an alarm when the next event takes its place.
 */
class GlanceWidget : AppWidgetProvider() {
    override fun onReceive(ctx: Context, intent: Intent) {
        when (intent.action) {
            LOOK, Intent.ACTION_TIME_CHANGED, Intent.ACTION_TIMEZONE_CHANGED -> later(ctx)
            else -> super.onReceive(ctx, intent)
        }
    }

    // Also comes after a restart of the phone and after an update of Agent.
    override fun onUpdate(ctx: Context, manager: AppWidgetManager, ids: IntArray) = later(ctx)
    override fun onAppWidgetOptionsChanged(ctx: Context, manager: AppWidgetManager, id: Int, options: Bundle) = later(ctx)

    override fun onDisabled(ctx: Context) {
        val alarms = ctx.getSystemService(AlarmManager::class.java)
        alarms.cancel(alarm(ctx, SOON))
        alarms.cancel(alarm(ctx, IDLE))
        ctx.getSystemService(JobScheduler::class.java).cancel(JOB)
    }

    private fun later(ctx: Context) {
        val pending = goAsync()
        thread { try { write(ctx) } finally { pending.finish() } }
    }

    companion object {
        private const val LOOK = "io.github.andrewhnn.agent.GLANCE"
        private const val JOB = 47120
        /** Samsung's own sizes: 1 is one cell, 2 is two cells, 8 is wider. */
        private const val SIZE = "semWidgetSize"
        private const val TINY = 1
        /** The two alarms, see [again]. */
        private const val SOON = 0
        private const val IDLE = 1

        /** Whether the lock screen may show the names and places of events. */
        fun names(ctx: Context) = prefs(ctx).getBoolean("names", false)
        fun setNames(ctx: Context, on: Boolean) { prefs(ctx).edit().putBoolean("names", on).apply(); refresh(ctx) }

        fun refresh(ctx: Context) { val app = ctx.applicationContext; thread { write(app) } }

        @Synchronized fun write(ctx: Context) {
            val manager = AppWidgetManager.getInstance(ctx) ?: return
            val ids = manager.getAppWidgetIds(ComponentName(ctx, GlanceWidget::class.java))
            if (ids.isEmpty()) return
            fun tiny(id: Int) = manager.getAppWidgetOptions(id).getInt(SIZE) == TINY
            val now = LocalDateTime.now()
            if (!Calendar.allowed(ctx)) {
                val setup = Intent(ctx, MainActivity::class.java).putExtra(MainActivity.PAGE, MainActivity.SETUP)
                for (id in ids) manager.updateAppWidget(id, views(ctx, "Agent", if (tiny(id)) "Set up" else "Allow calendar", setup))
                // The user can also allow it in Android's settings, which tells nobody.
                return again(ctx, now.plusHours(1), wake = false)
            }
            try {
                // First listen, then read, so that no change falls in between.
                listen(ctx)
                val events = Calendar.events(ctx, Agenda.Days(now.toLocalDate(), now.toLocalDate().plusDays(Glance.DAYS - 1), true))
                var until = now.plusDays(1)
                for (id in ids) {
                    val glance = Glance.of(events, now, names(ctx), tiny(id))
                    manager.updateAppWidget(id, views(ctx, glance.what, glance.time, calendar(glance.event?.start ?: now)))
                    until = glance.until
                }
                again(ctx, until, wake = true)
            } catch (e: RuntimeException) {
                Log.w("AgentGlance", "The calendar can't be read: ${e.javaClass.simpleName}")
                // An old event would look like the next one, and could still show a name after the user has hidden them.
                for (id in ids) manager.updateAppWidget(id, views(ctx, "Calendar", if (tiny(id)) "…" else "Trying again", calendar(now)))
                again(ctx, now.plusMinutes(15), wake = false)
            }
        }

        /** The calendar app at [time]. It opens after the phone is unlocked. */
        private fun calendar(time: LocalDateTime) = Intent(Intent.ACTION_VIEW, CalendarContract.CONTENT_URI.buildUpon().appendPath("time").appendPath("${millis(time)}").build())

        /**
         * Writes again at [time]. With [wake], also while the phone sleeps, because the always-on display shows the line then: once for each event,
         * and at midnight. The first alarm is at most 10 minutes late, but waits when the phone sleeps deeply. The second one comes through then,
         * and can be an hour late. Whichever comes first replaces both.
         */
        private fun again(ctx: Context, time: LocalDateTime, wake: Boolean) {
            val alarms = ctx.getSystemService(AlarmManager::class.java)
            alarms.setWindow(if (wake) AlarmManager.RTC_WAKEUP else AlarmManager.RTC, millis(time), 10 * 60_000L, alarm(ctx, SOON))
            if (wake) alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, millis(time), alarm(ctx, IDLE)) else alarms.cancel(alarm(ctx, IDLE))
        }

        private fun views(ctx: Context, what: String, time: String, tap: Intent) = RemoteViews(ctx.packageName, R.layout.glance).apply {
            setTextViewText(R.id.glance_what, what)
            setTextViewText(R.id.glance_time, time)
            setOnClickPendingIntent(android.R.id.background, PendingIntent.getActivity(ctx, 0, tap.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
        }

        private fun listen(ctx: Context) {
            val change = JobInfo.TriggerContentUri(CalendarContract.CONTENT_URI, JobInfo.TriggerContentUri.FLAG_NOTIFY_FOR_DESCENDANTS)
            // A sync writes many events in a row.
            ctx.getSystemService(JobScheduler::class.java).schedule(JobInfo.Builder(JOB, ComponentName(ctx, GlanceJob::class.java)).addTriggerContentUri(change).setTriggerContentUpdateDelay(5_000).setTriggerContentMaxDelay(60_000).build())
        }

        private fun alarm(ctx: Context, which: Int) = PendingIntent.getBroadcast(ctx, which, Intent(LOOK, Uri.EMPTY, ctx, GlanceWidget::class.java), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        private fun millis(time: LocalDateTime) = time.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        private fun prefs(ctx: Context) = ctx.getSharedPreferences("glance", Context.MODE_PRIVATE)
    }
}

/** Runs when the calendar has changed. */
class GlanceJob : JobService() {
    override fun onStartJob(params: JobParameters): Boolean {
        thread { try { GlanceWidget.write(applicationContext) } finally { jobFinished(params, false) } }
        return true
    }

    // Listening again replaces this job while it runs. Its thread still finishes.
    override fun onStopJob(params: JobParameters) = false
}
