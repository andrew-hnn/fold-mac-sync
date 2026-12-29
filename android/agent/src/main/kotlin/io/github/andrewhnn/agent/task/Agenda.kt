package io.github.andrewhnn.agent.task

import java.text.Normalizer
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/** One event of the user's calendar, in the phone's time zone. [end] is the first moment after it. */
data class Event(val title: String, val start: LocalDateTime, val end: LocalDateTime, val allDay: Boolean = false, val place: String = "") {
    /** As the user reads it. */
    fun line(): String {
        val days = if (allDay && end.toLocalDate().minusDays(1) > start.toLocalDate()) " to ${DAY.format(end.toLocalDate().minusDays(1))}" else ""
        val time = if (allDay) "$days, all day" else ", ${TIME.format(start)} to ${if (end.toLocalDate() == start.toLocalDate()) "" else DAY.format(end) + " "}${TIME.format(end)}"
        return "${DAY.format(start)}$time: ${title.ifBlank { "No title" }}${if (place.isBlank()) "" else ", at $place"}"
    }

    companion object {
        val DAY: DateTimeFormatter = DateTimeFormatter.ofPattern("EEE d MMM", Locale.ENGLISH)
        private val TIME = DateTimeFormatter.ofPattern("HH:mm")
    }
}

/**
 * Answers from the user's calendar without opening an app. Code reads the days that the request names and writes the answer from the
 * events themselves. Gemma, on the phone, only says which events a request means. Nothing of it goes to Gemini.
 */
object Agenda {
    /** The days a request is about, from [first] up to and including [last]. [named] when it says so itself. */
    data class Days(val first: LocalDate, val last: LocalDate, val named: Boolean)

    /** Whether [goal] is a question that the calendar answers. */
    fun asks(goal: String): Boolean = norm(goal).let { ABOUT.containsMatchIn(it) && !ELSE.containsMatchIn(it) && !Plan.saysRide(it) }

    /** Whether a [place] to go to is an event, such as "my next meeting". */
    fun event(place: String) = EVENT.containsMatchIn(norm(place))

    fun days(goal: String, today: LocalDate): Days {
        val said = norm(goal)
        fun day(d: LocalDate) = Days(d, d, true)
        Regex("(?<![\\d/])(\\d{1,2})/(\\d{1,2})(?![\\d/])").find(said)?.let { m ->
            // A day that is long past means next year.
            runCatching { LocalDate.of(today.year, m.groupValues[2].toInt(), m.groupValues[1].toInt()) }.getOrNull()?.let { return day(if (it < today.minusMonths(6)) it.plusYears(1) else it) }
        }
        val monday = today.with(DayOfWeek.MONDAY)
        if (NEXT_WEEK.containsMatchIn(said) && WEEK.none { it.containsMatchIn(said) }) return Days(monday.plusDays(7), monday.plusDays(13), true)
        if (LAST_WEEK.containsMatchIn(said) && WEEK.none { it.containsMatchIn(said) }) return Days(monday.minusDays(7), monday.minusDays(1), true)
        if (THIS_MONTH.containsMatchIn(said)) return Days(today.withDayOfMonth(1), today.withDayOfMonth(today.lengthOfMonth()), true)
        if (LAST_MONTH.containsMatchIn(said)) return today.minusMonths(1).let { Days(it.withDayOfMonth(1), it.withDayOfMonth(it.lengthOfMonth()), true) }
        if (THIS_WEEK.containsMatchIn(said)) return Days(today, monday.plusDays(6), true)
        if (WEEKEND.containsMatchIn(said)) return Days(maxOf(today, monday.plusDays(5)), monday.plusDays(6), true)
        for ((ahead, words) in NEAR) if (words.containsMatchIn(said)) return day(today.plusDays(ahead))
        WEEK.indexOfFirst { it.containsMatchIn(said) }.takeIf { it >= 0 }?.let { i ->
            val soon = monday.plusDays(i.toLong())
            if (LAST_WEEK.containsMatchIn(said)) return day(soon.minusDays(7))
            if (LAST_DAY.containsMatchIn(said) || WAS.containsMatchIn(said) && !NEXT_WEEK.containsMatchIn(said)) return day(if (soon < today) soon else soon.minusDays(7))
            return day(if (NEXT_WEEK.containsMatchIn(said) || soon < today) soon.plusDays(7) else soon)
        }
        return Days(today, today.plusDays(AHEAD), false)
    }

    /** The answer to [goal] from [events], which are those of [days]. */
    fun answer(goal: String, events: List<Event>, days: Days, now: LocalDateTime, ask: Ask): String {
        val coming = events.filter { it.end > now || days.last < now.toLocalDate() }.sortedBy { it.start }
        val range = Event.DAY.format(days.first) + if (days.last == days.first) "" else " to ${Event.DAY.format(days.last)}"
        // A question about a day as a whole needs no model.
        val whole = norm(goal).replace(COMMON, " ").none { it.isLetter() }
        val next = NEXT.containsMatchIn(norm(goal))
        val fit = when {
            // Past events of today still belong to today.
            whole && !next -> if (days.named) events.sortedBy { it.start } else coming.take(MOST)
            whole -> listOfNotNull(coming.firstOrNull { !it.allDay && it.start > now } ?: coming.firstOrNull())
            else -> choose("Which events does this request ask about: $goal", if (next) coming else if (days.named) events.sortedBy { it.start } else coming, now, ask)
        }
        if (fit.isEmpty()) return if (whole) "Answer: Nothing in your calendar, $range." else "Answer: I found nothing about that in your calendar, $range."
        val rest = fit.size - MOST
        return "Answer: " + fit.take(MOST).joinToString("\n") { it.line() } + if (rest > 0) "\nand $rest more" else ""
    }

    /** Where the event is that the user wants to go to, or null when no single event with an address fits. */
    fun place(said: String, events: List<Event>, now: LocalDateTime, ask: Ask): String? {
        // The way to an event that has begun can still be wanted, when it hasn't ended.
        val all = events.filter { it.end > now && !it.allDay }.sortedBy { it.start }
        val event = if (NEXT.containsMatchIn(norm(said)) && norm(said).replace(COMMON, " ").none { it.isLetter() }) all.firstOrNull { it.start > now }
            else choose("Which event does the user want to go to: $said", all, now, ask).singleOrNull()
        // A video call has its link there.
        return event?.place?.lineSequence()?.first()?.trim()?.takeIf { it.isNotEmpty() && "://" !in it }
    }

    private fun choose(question: String, events: List<Event>, now: LocalDateTime, ask: Ask): List<Event> {
        var room = 4_000
        val shown = events.takeWhile { room -= it.line().length + 6; room > 0 }
        if (shown.isEmpty()) return shown
        val answer = Plan.json(ask("""Find the events in a user's calendar that a question means. Each line is one event and starts with its number.
- An event fits when its name, its place, its day or its time is what the question names. The name can be in another language.
- `ids`: the numbers of the events that fit. Empty when the calendar lacks them.
Shape: {"ids": [<numbers>]}""", "It is now ${Plan.now(now)}.\n\nEvents:\n${shown.mapIndexed { i, e -> "[${i + 1}] ${e.line()}" }.joinToString("\n")}\n\n${Plan.dated(question, now)}",
            Shape.all("ids" to Shape.list(shown.indices.map { it + 1 }))))
        val ids = Regex("\\d+").findAll(answer?.optString("ids").orEmpty()).mapNotNull { it.value.toIntOrNull() }.toSet()
        return shown.filterIndexed { i, _ -> i + 1 in ids }
    }

    private fun norm(s: String) = Normalizer.normalize(s, Normalizer.Form.NFC).lowercase()
    private fun words(any: String) = Regex("(?<![\\p{L}\\p{N}])(?:$any)(?![\\p{L}\\p{N}])")

    /** How far ahead a question without a day looks. */
    private const val AHEAD = 60L
    private const val MOST = 8
    private val ABOUT = words("calendar|agenda|(?:my|today's|tomorrow's) (?:\\p{L}+ )?(?:schedule|events?)|appointments?|meetings?|lịch|cuộc họp|cuộc hẹn|am i (?:free|busy)|(?:rảnh|bận) (?:không|ko|k)")
    /** Changes to the calendar, and other things of that name. */
    private val ELSE = words("add|create|make|new|set up|move|cancel|delete|remind|invite|schedule an?|tạo|thêm|đặt|xoá|xóa|huỷ|hủy|dời|đổi|nhắc|mời|lịch sử|du lịch|lịch thi đấu|lịch chiếu|lịch thi|lịch nghỉ (?:tết|lễ)|âm lịch|lịch âm|lịch tàu|meeting rooms?|zoom|how to|how do")
    private val EVENT = words("(?:my|the|next|\\d{1,2} ?[ap]m) (?:[\\p{L}\\p{N}:]+ ){0,2}(?:meeting|appointment|event|class|lesson)|cuộc họp|buổi họp|cuộc hẹn|lịch hẹn|chỗ hẹn|chỗ họp|sự kiện|buổi học|lớp học|lớp tiếp theo")
    private val NEXT = words("next (?:meeting|appointment|event|class|lesson|one)|(?:tiếp theo|sắp tới|kế tiếp)")
    /** Words that say nothing about which event it is. */
    private val COMMON = words("what(?:'s|’s)?|which|when(?:'s|’s)?|is|are|do|does|i|have|got|there|any(?:thing)?|on|in|at|for|the|a|my|me|show|tell|check|read|open|and|of|am|free|busy|up|coming|" +
        "calendars?|agenda|schedules?|events?|appointments?|meetings?|next|class|lesson|one|today(?:'s|’s)?|tonight|tomorrow(?:'s|’s)?|yesterday|day|after|this|last|week|weekend|month|" +
        "monday|tuesday|wednesday|thursday|friday|saturday|sunday|" +
        "lịch|của|tôi|mình|em|anh|xem|kiểm|tra|có|gì|những|các|nào|cuộc|họp|hẹn|sự|kiện|buổi|học|lớp|hôm|nay|qua|ngày|mai|kia|tối|sáng|chiều|tuần|tháng|này|trước|sau|tới|cuối|thứ|hai|ba|tư|năm|sáu|bảy|chủ|nhật|rảnh|bận|không|ko|k|ko|tiếp|theo|sắp|kế|vào|trong|trên|cho|biết|đang|là|mấy|giờ|khi|bao")
    private val NEXT_WEEK = words("next week|tuần sau|tuần tới")
    private val THIS_WEEK = words("this week|tuần này")
    private val LAST_WEEK = words("last week|tuần trước|tuần rồi")
    /** "Last Friday", "thứ sáu vừa rồi", and questions about what has been. */
    private val LAST_DAY = words("(?:last|past) (?:mon|tues|wednes|thurs|fri|satur|sun)day|(?:thứ (?:\\p{L}+|\\d)|chủ nhật) (?:vừa )?(?:rồi|qua)")
    private val WAS = words("did|was|were|had|đã")
    private val LAST_MONTH = words("last month|tháng trước|tháng rồi")
    private val THIS_MONTH = words("this month|tháng này")
    private val WEEKEND = words("weekend|cuối tuần")
    private val NEAR = listOf(2L to words("day after tomorrow|ngày kia"), -1L to words("yesterday(?:'s|’s)?|hôm qua"), 1L to words("tomorrow(?:'s|’s)?|ngày mai|(?:sáng|trưa|chiều|tối) mai"), 0L to words("today(?:'s|’s)?|tonight|hôm nay|(?:sáng|trưa|chiều|tối) nay"))
    private val WEEK = listOf("monday|thứ (?:hai|2)", "tuesday|thứ (?:ba|3)", "wednesday|thứ (?:tư|4)", "thursday|thứ (?:năm|5)", "friday|thứ (?:sáu|6)", "saturday|thứ (?:bảy|7)", "sunday|chủ nhật|cn").map(::words)
}
