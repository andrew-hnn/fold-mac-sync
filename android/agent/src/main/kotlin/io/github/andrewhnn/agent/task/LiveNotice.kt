package io.github.andrewhnn.agent.task

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Bundle
import io.github.andrewhnn.agent.R
import io.github.andrewhnn.agent.ui.Markdown

/**
 * The notification for a [Work]: the newest step and the options while Agent works, the outcome at the end. While it runs it
 * asks to be a Live Update; where Android or the user says no, it shows as a normal notification.
 */
object LiveNotice {
    const val CHANNEL = "tasks"

    /** What the notification says. [chip] is the few letters in the status bar while Agent works. */
    data class Words(val title: String, val line: String, val more: String, val chip: String)

    fun words(work: Work): Words {
        val outcome = work.outcome
        val line = outcome?.text?.let { if (work.formatted) Markdown.plain(it) else it } ?: step(work) ?: work.steps.lastOrNull() ?: "Starting"
        val title = when (outcome) {
            null -> if (work.app.isEmpty()) "Agent is working" else "Working in ${work.app}"
            else -> listOf(work.app, when (outcome) {
                is Outcome.Answer -> "Done"
                is Outcome.HandOff -> "Ready"
                is Outcome.Question -> "Needs you"
                is Outcome.Failed -> "Didn't finish"
            }).filter { it.isNotEmpty() }.joinToString(": ")
        }
        // The chosen one first, so a long list can't push it out of sight.
        val options = work.options.sortedByDescending { it.chosen }
        val list = options.take(OPTIONS).map { o -> (if (o.chosen) "✓ " else "• ") + listOf(o.name, o.detail).filter { it.isNotEmpty() }.joinToString(", ") } +
            listOfNotNull((options.size - OPTIONS).takeIf { it > 0 }?.let { "and $it more" })
        val more = listOf(if (outcome == null) work.goal else "", line, list.joinToString("\n")).filter { it.isNotEmpty() }.joinToString("\n")
        return Words(title, line, more, if (work.options.isNotEmpty()) "${work.options.size} found" else if (work.at > 0) "${work.at}/${work.plan.size}" else "Working")
    }

    private fun step(work: Work) = work.plan.getOrNull(work.at - 1)?.let { "Step ${work.at} of ${work.plan.size}: $it" }

    /** One segment for each step. Plain text before there is a plan, and at the end, where the options matter more. */
    private fun style(work: Work, words: Words): Notification.Style {
        if (Build.VERSION.SDK_INT < 36 || work.outcome != null || work.at == 0) return Notification.BigTextStyle().bigText(words.more)
        return Notification.ProgressStyle()
            .setProgressSegments(work.plan.map { Notification.ProgressStyle.Segment(SEGMENT) })
            // In the middle of the step that is running.
            .setProgress((work.at - 1) * SEGMENT + SEGMENT / 2)
    }

    /**
     * [open] is where a tap leads, and the Open button of a hand-off or a question. [dismissed] is sent when the user swipes the
     * notification away, so that whoever posts it can stop posting.
     */
    fun build(ctx: Context, work: Work, stop: PendingIntent, open: PendingIntent, dismissed: PendingIntent? = null): Notification {
        ctx.getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel(CHANNEL, "Tasks", NotificationManager.IMPORTANCE_LOW))
        val words = words(work)
        val running = work.outcome == null
        // All a locked phone may show: the goal, the app, the steps and the options can be private. How far it is isn't.
        val public = Notification.Builder(ctx, CHANNEL)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle(if (running) "Agent is working" else "Agent has finished")
            .setOngoing(running)
        if (running) {
            promote(public, words)
            if (work.at > 0) public.setContentText("Step ${work.at} of ${work.plan.size}").setStyle(style(work, words))
        }
        val builder = Notification.Builder(ctx, CHANNEL)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle(words.title)
            .setContentText(words.line)
            .setStyle(style(work, words))
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setPublicVersion(public.build())
            .setOnlyAlertOnce(true)
            .setOngoing(running)
            .setAutoCancel(!running)
        builder.setContentIntent(open)
        dismissed?.let(builder::setDeleteIntent)
        if (running) {
            builder.setCategory(Notification.CATEGORY_PROGRESS)
                .setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
                .addAction(action("Stop", stop))
            promote(builder, words)
        } else if (work.outcome is Outcome.HandOff || work.outcome is Outcome.Question) {
            builder.addAction(action("Open", open))
        }
        return builder.build()
    }

    /** Asks to be a Live Update. */
    private fun promote(builder: Notification.Builder, words: Words) {
        builder.addExtras(Bundle().apply {
            putBoolean(Notification.EXTRA_REQUEST_PROMOTED_ONGOING, true)
            putBoolean(SAMSUNG, true)
        })
        if (Build.VERSION.SDK_INT >= 36) builder.setShortCriticalText(words.chip)
    }
    /** Not documented: One UI then shows a Live Update from an app that isn't on Samsung's own list. */
    private const val SAMSUNG = "android.ongoingActivityNoti.automation"

    private fun action(title: String, intent: PendingIntent) = Notification.Action.Builder(null as Icon?, title, intent).build()

    private const val OPTIONS = 5
    private const val SEGMENT = 10
}
