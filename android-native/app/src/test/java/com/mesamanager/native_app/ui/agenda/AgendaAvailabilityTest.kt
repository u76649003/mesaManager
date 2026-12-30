package com.mesamanager.native_app.ui.agenda

import com.mesamanager.native_app.data.model.Reservation
import com.mesamanager.native_app.data.model.Shift
import com.mesamanager.native_app.data.model.Table
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AgendaAvailabilityTest {
    // 2026-12-28 is a Monday (1).
    private val date = "2026-12-28"
    private val lunch = Shift("a", "Comida", "12:00", "13:00", days_of_week = listOf(1, 2, 3, 4, 5))
    private val tables = listOf(
        Table("t1", "r1", "M1", 0f, 0f),
        Table("t2", "r1", "M2", 0f, 0f),
        Table("t3", "r1", "M3", 0f, 0f),
        Table("other-room", "r2", "M4", 0f, 0f),
    )

    private val reservation = Reservation(
        id = "res", guest_name = "QA", party_size = 2,
        date = date, time = "12:00", duration_minutes = 30, table_id = "t1",
    )

    @Test fun slotsComeFromActiveShiftsCoveringTheWeekday() {
        val slots = roomAvailability(date, "r1", tables, emptyMap(), emptyList(), listOf(lunch))
        assertEquals(listOf("12:00", "12:30", "13:00"), slots.map { it.time })
        assertTrue(slots.all { it.freeTables == 3 })
    }

    @Test fun inactiveShiftOrWrongWeekdayYieldsNoSlots() {
        assertTrue(
            roomAvailability(date, "r1", tables, emptyMap(), emptyList(), listOf(lunch.copy(is_active = false)))
                .isEmpty(),
        )
        // 2026-12-27 is a Sunday; the weekday-only shift does not apply.
        assertTrue(
            roomAvailability("2026-12-27", "r1", tables, emptyMap(), emptyList(), listOf(lunch)).isEmpty(),
        )
    }

    @Test fun busyTableIsSubtractedWhileDurationLasts() {
        val slots = roomAvailability(date, "r1", tables, emptyMap(), listOf(reservation), listOf(lunch))
        val at12 = slots.first { it.time == "12:00" }
        val at1230 = slots.first { it.time == "12:30" }
        val at1300 = slots.first { it.time == "13:00" }
        assertEquals(2, at12.freeTables)
        // 12:00 + 30 min ends at 12:30, so 13:00 is free again.
        assertEquals(3, at1230.freeTables)
        assertEquals(3, at1300.freeTables)
    }

    @Test fun groupMembersCountAsBusy() {
        // The group reserves its member tables (t2, t3); only t1 stays free.
        val group = reservation.copy(id = "grp", table_id = null, group_id = "g1")
        val members = mapOf("g1" to listOf("t2", "t3"))
        val slots = roomAvailability(date, "r1", tables, members, listOf(group), listOf(lunch))
        assertEquals(1, slots.first { it.time == "12:00" }.freeTables)
        // 12:00 + 30 min ends at 12:30, so the whole room is free again.
        assertEquals(3, slots.first { it.time == "12:30" }.freeTables)
    }

    @Test fun fullRoomHasNoAvailabilityAndOtherRoomsAreIsolated() {
        // Reservations long enough to cover the whole 12:00-13:00 shift.
        val full = listOf(
            reservation.copy(duration_minutes = 90),
            reservation.copy(id = "2", table_id = "t2", duration_minutes = 90),
            reservation.copy(id = "3", table_id = "t3", duration_minutes = 90),
        )
        assertTrue(roomAvailability(date, "r1", tables, emptyMap(), full, listOf(lunch)).isEmpty())
        // The reservation never touches r2's table.
        val other = roomAvailability(date, "r2", tables, emptyMap(), full, listOf(lunch))
        assertTrue(other.all { it.freeTables == 1 })
    }

    @Test fun pendingPrepaymentDoesNotBlockATable() {
        val prepay = reservation.copy(is_prepayment = true, payment_status = "pending")
        val slots = roomAvailability(date, "r1", tables, emptyMap(), listOf(prepay), listOf(lunch))
        assertTrue(slots.all { it.freeTables == 3 })
    }
}
