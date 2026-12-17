package io.github.andrewhnn.foldsync.wear

import java.time.DayOfWeek
import java.time.LocalDateTime
import java.time.LocalTime

/**
 * Recurring recap windows, set on the Fold's Recaps screen. One window per line or ';':
 *   "Mon-Fri 09:00-10:00", "Sat,Sun 20:00-21:30", "daily 12:30-13:00".
 */
data class Window(val days: Set<DayOfWeek>, val start: LocalTime, val end: LocalTime)

object RecapSchedule {
    private val names = DayOfWeek.entries.associateBy { it.name.take(3).lowercase() }

    fun parse(spec: String): List<Window> = spec.split(';', '\n').map { it.trim() }.filter { it.isNotEmpty() }.map { line ->
        val (daysPart, timePart) = line.split(Regex("\\s+"), limit = 2).let { if (it.size == 2) it else error("bad window: $line") }
        val (s, e) = timePart.replace(" ", "").split("-").let { if (it.size == 2) it else error("bad times: $line") }
        Window(days(daysPart), LocalTime.parse(s.padStart(5, '0')), LocalTime.parse(e.padStart(5, '0')))
    }

    private fun days(part: String): Set<DayOfWeek> {
        val p = part.lowercase()
        if (p == "daily" || p == "every") return DayOfWeek.entries.toSet()
        return p.split(',').flatMap { token ->
            val ends = token.split('-').map { names[it.take(3)] ?: error("bad day: $token") }
            if (ends.size == 1) ends else {
                val out = mutableListOf<DayOfWeek>()
                var d = ends[0]
                while (true) { out += d; if (d == ends[1]) break; d = d.plus(1) }
                out
            }
        }.toSet()
    }

    /** The next start or end after [now]. Windows that end past midnight end on the next day. */
    fun next(windows: List<Window>, now: LocalDateTime): Pair<LocalDateTime, Boolean>? =
        (0..7L).flatMap { offset ->
            val date = now.toLocalDate().plusDays(offset)
            windows.filter { date.dayOfWeek in it.days }.flatMap { w ->
                val start = date.atTime(w.start)
                val end = if (w.end > w.start) date.atTime(w.end) else date.plusDays(1).atTime(w.end)
                listOf(start to true, end to false)
            }
        }.filter { it.first.isAfter(now) }.minByOrNull { it.first }

    /** True if [now] falls inside a window (for catching up after a reboot or a schedule change). */
    fun inside(windows: List<Window>, now: LocalDateTime): Boolean = (0..1L).any { back ->
        val date = now.toLocalDate().minusDays(back)
        windows.any { w ->
            date.dayOfWeek in w.days && run {
                val start = date.atTime(w.start)
                val end = if (w.end > w.start) date.atTime(w.end) else date.plusDays(1).atTime(w.end)
                !now.isBefore(start) && now.isBefore(end)
            }
        }
    }
}
