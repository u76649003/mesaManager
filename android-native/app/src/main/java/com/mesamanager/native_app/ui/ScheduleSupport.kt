package com.mesamanager.native_app.ui

import com.mesamanager.native_app.data.model.Reservation
import com.mesamanager.native_app.data.model.Shift
import java.time.LocalDate
import java.time.format.DateTimeFormatter

/**
 * Shared schedule helpers for Agenda and Service (issue #27).
 *
 * "Horarios" in the data model are shifts (`shifts`): name, start/end time,
 * `days_of_week`, active flag. There is no separate opening-hours entity.
 */

internal fun parseTimeMinutes(raw: String): Int? {
    val parts = raw.trim().split(":")
    if (parts.size < 2) return null
    val hours = parts[0].toIntOrNull() ?: return null
    val minutes = parts[1].toIntOrNull() ?: return null
    return hours * 60 + minutes
}

internal fun isTimeInShift(time: String, start: String, end: String): Boolean {
    val t = parseTimeMinutes(time) ?: return true
    val s = parseTimeMinutes(start) ?: return true
    val e = parseTimeMinutes(end) ?: return true
    return if (e > s) t in s until e else t >= s || t < e
}

/**
 * Closed day according to the active shifts (`shifts.days_of_week`), the same
 * rule the web Agenda uses:
 *  - no shifts or no active shifts -> not closed (nothing to close);
 *  - a shift without `days_of_week` counts as open every day (permissive
 *    divergence from the web edge case, documented for QA);
 *  - otherwise closed when no active shift covers the weekday (Lunes = 1 … Domingo = 7).
 */
internal fun List<Shift>.isDateClosed(date: LocalDate): Boolean {
    val active = filter { it.is_active }
    if (active.isEmpty()) return false
    val dayOfWeek = date.dayOfWeek.value
    return active.none { shift -> shift.days_of_week.isEmpty() || shift.days_of_week.contains(dayOfWeek) }
}

internal fun List<Shift>.isDateClosed(date: String): Boolean {
    val parsed = parseIsoDate(date) ?: return false
    return isDateClosed(parsed)
}

internal fun parseIsoDate(date: String): LocalDate? = try {
    LocalDate.parse(date)
} catch (_: Exception) {
    null
}

/** 30-minute slots of a shift, inclusive of the end time (crosses midnight if needed). */
internal fun shiftSlots(shift: Shift): List<String> {
    val start = parseTimeMinutes(shift.start_time) ?: return emptyList()
    var end = parseTimeMinutes(shift.end_time) ?: return emptyList()
    if (end <= start) end += 24 * 60
    val slots = mutableListOf<String>()
    var current = start
    while (current <= end) {
        val hour = (current / 60) % 24
        val minute = current % 60
        slots += hour.toString().padStart(2, '0') + ":" + minute.toString().padStart(2, '0')
        current += 30
    }
    return slots
}

/** All 30-minute slots of the active shifts that apply on [date], sorted by time. */
internal fun List<Shift>.slotsForDate(date: String): List<String> {
    val parsed = parseIsoDate(date) ?: return emptyList()
    val slots = linkedSetOf<String>()
    filter { shift -> shift.days_of_week.isEmpty() || shift.days_of_week.contains(parsed.dayOfWeek.value) }
        .forEach { shift -> slots.addAll(shiftSlots(shift)) }
    return slots.sorted()
}

/**
 * True when a reservation that starts at [time] and lasts [durationMinutes]
 * is still running at the [slot] minute — the same overlap rule the web uses
 * for the selected time slot (`sel >= resStart && sel < resEnd`).
 */
internal fun overlapsSlot(time: String, durationMinutes: Int, slot: String): Boolean {
    val start = parseTimeMinutes(time) ?: return false
    val at = parseTimeMinutes(slot) ?: return false
    val end = start + durationMinutes.coerceAtLeast(1)
    return at >= start && at < end
}

/** Reservations of [date] that are still active at [slot], web parity. */
internal fun List<Reservation>.activeAt(date: String, slot: String): List<Reservation> =
    filter { reservation ->
        reservation.date == date &&
            reservation.status in listOf("confirmed", "pending", "seated") &&
            !(reservation.is_prepayment == true && reservation.payment_status == "pending") &&
            overlapsSlot(reservation.time, reservation.duration_minutes, slot)
    }
