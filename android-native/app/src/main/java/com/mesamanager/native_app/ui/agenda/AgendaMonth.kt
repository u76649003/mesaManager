package com.mesamanager.native_app.ui.agenda

import com.mesamanager.native_app.data.model.Reservation
import com.mesamanager.native_app.data.model.Shift
import com.mesamanager.native_app.ui.isDateClosed
import com.mesamanager.native_app.ui.parseIsoDate
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.TemporalAdjusters

/**
 * Month view rules for the Android Agenda (issue #27, P3), parity with the web
 * `MonthCalendarView`: weeks start on Monday, the grid runs from the Monday on
 * or before the 1st to the Sunday on or after the last day of the month, and
 * prev/next move one calendar month (day clamped, like date-fns addMonths).
 */

/** First and last day of the month grid that contains [date] (Mon…Sun weeks). */
internal fun monthGridRange(date: LocalDate): Pair<LocalDate, LocalDate> {
    val start = date.withDayOfMonth(1).with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
    val end = date.with(TemporalAdjusters.lastDayOfMonth()).with(TemporalAdjusters.nextOrSame(DayOfWeek.SUNDAY))
    return start to end
}

/** Every day of the month grid that contains [date], in order (a multiple of 7). */
internal fun monthGridDays(date: LocalDate): List<LocalDate> {
    val (start, end) = monthGridRange(date)
    return generateSequence(start) { it.plusDays(1) }.takeWhile { !it.isAfter(end) }.toList()
}

/**
 * Range the Agenda loads so Día, Semana and Mes share one snapshot: the month
 * grid always contains the whole Mon…Sun week of [date], so it covers all tabs.
 */
internal fun agendaLoadRange(date: String): Pair<String, String>? {
    val parsed = parseIsoDate(date) ?: return null
    val (start, end) = monthGridRange(parsed)
    return start.toString() to end.toString()
}

/** Same day one month before/after, clamped to the month length. */
internal fun shiftMonth(date: String, months: Long): String? =
    parseIsoDate(date)?.plusMonths(months)?.toString()

data class MonthDaySummary(
    val date: LocalDate,
    val inMonth: Boolean,
    val closed: Boolean,
    val reservations: List<Reservation>,
) {
    val count: Int get() = reservations.size
    val guests: Int get() = reservations.sumOf { it.party_size }
}

/**
 * One summary per grid cell. [reservations] must already carry the salón/turno
 * filters of the Agenda (the same list Día and Semana use), so the month counts
 * match the other tabs. A closed day lists nothing, like the web ("Día libre").
 */
internal fun monthSummaries(
    date: String,
    reservations: List<Reservation>,
    shifts: List<Shift>,
): List<MonthDaySummary> {
    val parsed = parseIsoDate(date) ?: return emptyList()
    val byDate = reservations.groupBy { it.date }
    return monthGridDays(parsed).map { day ->
        val closed = shifts.isDateClosed(day)
        MonthDaySummary(
            date = day,
            inMonth = day.month == parsed.month && day.year == parsed.year,
            closed = closed,
            reservations = if (closed) emptyList() else byDate[day.toString()].orEmpty().sortedBy { it.time },
        )
    }
}
