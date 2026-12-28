package io.github.andrewhnn.agent

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.provider.CalendarContract.Attendees
import android.provider.CalendarContract.Instances
import io.github.andrewhnn.agent.task.Agenda
import io.github.andrewhnn.agent.task.Event
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset

/** Reads the calendars that the user keeps on this phone. Agent never writes to them. */
object Calendar {
    fun allowed(ctx: Context) = ctx.checkSelfPermission(Manifest.permission.READ_CALENDAR) == PackageManager.PERMISSION_GRANTED

    /** The events of [days] in the calendars that are switched on, without those that were cancelled or that the user declined. */
    fun events(ctx: Context, days: Agenda.Days): List<Event> {
        val zone = ZoneId.systemDefault()
        val uri = Instances.CONTENT_URI.buildUpon().also {
            ContentUris.appendId(it, days.first.atStartOfDay(zone).toInstant().toEpochMilli())
            ContentUris.appendId(it, days.last.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli() - 1)
        }.build()
        val columns = arrayOf(Instances.TITLE, Instances.BEGIN, Instances.END, Instances.ALL_DAY, Instances.EVENT_LOCATION, Instances.SELF_ATTENDEE_STATUS, Instances.STATUS)
        val events = ctx.contentResolver.query(uri, columns, "${Instances.VISIBLE} = 1", null, "${Instances.BEGIN} ASC")?.use { c ->
            buildList<Event> {
                while (c.moveToNext()) {
                    if (c.getInt(5) == Attendees.ATTENDEE_STATUS_DECLINED || !c.isNull(6) && c.getInt(6) == Instances.STATUS_CANCELED) continue
                    val allDay = c.getInt(3) == 1
                    // A whole day is kept in UTC.
                    val from: ZoneId = if (allDay) ZoneOffset.UTC else zone
                    fun time(column: Int): LocalDateTime = LocalDateTime.ofInstant(Instant.ofEpochMilli(c.getLong(column)), from)
                    add(Event(c.getString(0).orEmpty().trim(), time(1), time(2), allDay, c.getString(4).orEmpty().trim()))
                }
            }
        } ?: error("The calendar can't be read.")
        // The same event can stand in two accounts. A whole day can also touch the day beside it, in another time zone.
        return events.distinctBy { it.title to it.start }.filter { it.start.toLocalDate() <= days.last && (it.end > days.first.atStartOfDay() || it.start.toLocalDate() == days.first) }
    }
}
