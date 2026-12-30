package com.mesamanager.native_app.ui.agenda

import com.mesamanager.native_app.data.model.Reservation
import com.mesamanager.native_app.data.model.Shift
import com.mesamanager.native_app.data.model.Table
import com.mesamanager.native_app.ui.overlapsSlot
import com.mesamanager.native_app.ui.parseIsoDate
import com.mesamanager.native_app.ui.parseTimeMinutes
import com.mesamanager.native_app.ui.shiftSlots

/**
 * Availability of every room for [date] (issue #27 P2).
 * [allReservations] must be the week WITHOUT the Agenda's salón/turno filters:
 * a table booked in another shift or another room is still busy (QA F2: with
 * the filtered list, Salón Principal showed 14 free at 14:00 instead of 11).
 */
internal fun availabilityByRoom(
    date: String,
    roomIds: List<String>,
    tables: List<Table>,
    groupMembers: Map<String, List<String>>,
    allReservations: List<Reservation>,
    shifts: List<Shift>,
): Map<String, List<AvailabilitySlot>> = roomIds.associateWith { roomId ->
    roomAvailability(date, roomId, tables, groupMembers, allReservations, shifts)
}

/** A free-table count for one 30-minute slot of one room (issue #27 P2). */
internal data class AvailabilitySlot(
    val time: String,
    val freeTables: Int,
)

/**
 * Availability per room and hour for [date], mirroring the web Agenda
 * (`getRoomAvailabilityForDate`): slots come from the active shifts that
 * cover the weekday, a table is busy when an active reservation of the date
 * overlaps the slot (with `duration_minutes`), and only slots with at least
 * one free table are returned.
 */
internal fun roomAvailability(
    date: String,
    roomId: String,
    tables: List<Table>,
    groupMembers: Map<String, List<String>>,
    reservations: List<Reservation>,
    shifts: List<Shift>,
): List<AvailabilitySlot> {
    if (parseIsoDate(date) == null) return emptyList()
    val roomTables = tables.filter { it.room_id == roomId && it.is_active }
    if (roomTables.isEmpty()) return emptyList()
    val roomTableIds = roomTables.map { it.id }.toSet()

    val slots = linkedSetOf<String>()
    val dayShifts = shifts.filter { shift ->
        shift.is_active &&
            (shift.days_of_week.isEmpty() ||
                shift.days_of_week.contains(parseIsoDate(date)!!.dayOfWeek.value))
    }
    dayShifts.forEach { shift -> slots.addAll(shiftSlots(shift)) }

    return serviceOrder(slots, dayShifts).mapNotNull { slot ->
        val busy = mutableSetOf<String>()
        reservations.forEach { reservation ->
            if (reservation.date != date) return@forEach
            if (reservation.status !in listOf("confirmed", "pending", "seated")) return@forEach
            if (reservation.is_prepayment == true && reservation.payment_status == "pending") return@forEach
            if (!overlapsSlot(reservation.time, reservation.duration_minutes, slot)) return@forEach
            reservation.table_id?.let { id -> if (id in roomTableIds) busy += id }
            reservation.group_id?.let { groupId ->
                groupMembers[groupId].orEmpty().forEach { id -> if (id in roomTableIds) busy += id }
            }
        }
        val free = roomTables.size - busy.size
        if (free > 0) AvailabilitySlot(slot, free) else null
    }
}

/**
 * Orders slots by service day instead of by clock text: times before the
 * earliest shift start of the day belong to a shift that crossed midnight
 * (e.g. Noche 20:00-00:00 ends at "00:00"), so they go last instead of first.
 */
internal fun serviceOrder(slots: Collection<String>, shifts: List<Shift>): List<String> {
    val dayStart = shifts.mapNotNull { parseTimeMinutes(it.start_time) }.minOrNull() ?: 0
    return slots.sortedBy { slot ->
        val minutes = parseTimeMinutes(slot) ?: return@sortedBy Int.MAX_VALUE
        if (minutes < dayStart) minutes + 24 * 60 else minutes
    }
}
