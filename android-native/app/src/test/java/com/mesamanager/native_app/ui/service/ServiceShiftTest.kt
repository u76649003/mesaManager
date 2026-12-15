package com.mesamanager.native_app.ui.service

import com.mesamanager.native_app.data.model.Reservation
import com.mesamanager.native_app.data.model.Shift
import com.mesamanager.native_app.data.model.Table
import org.junit.Assert.assertEquals
import org.junit.Test

class ServiceShiftTest {
    private val lunch = Shift("a", "Mediodía", "12:00", "17:00")
    private val night = Shift("b", "Noche", "19:00", "02:00")
    private val tables = listOf(Table("1", "r", "M1", 10f, 20f), Table("2", "r", "M2", 30f, 40f))
    private val first = Reservation(
        guest_name = "QA", party_size = 2, date = "2026-12-15", time = "13:00", table_id = "1"
    )
    private val second = first.copy(table_id = "2", time = "21:00")

    @Test fun shiftMovesReservationWithoutMovingTables() {
        val rows = listOf(first, second, first.copy(room_id = "other"), second.copy(status = "cancelled"))
        val day = rows.arrivals(lunch, "r", tables)
        val evening = rows.arrivals(night, "r", tables)
        assertEquals(listOf(first), day)
        assertEquals(listOf(second), evening)
        assertEquals(listOf(tables[0].copy(status = "reserved"), tables[1]), tables.forShift(day))
        assertEquals(listOf(tables[0], tables[1].copy(status = "reserved")), tables.forShift(evening))
    }

    @Test fun emptyShiftPreservesOperationalStates() {
        val arrivals = listOf(first).arrivals(night, "r", tables)
        assertEquals(emptyList<Reservation>(), arrivals)
        val occupied = tables[1].copy(status = "occupied")
        assertEquals(listOf(tables[0], occupied), listOf(tables[0].copy(status = "reserved"), occupied).forShift(arrivals))
    }

    @Test fun midnightShiftExcludesEndTime() {
        val rows = listOf("01:59", "19:00", "02:00").map { first.copy(time = it) }
        assertEquals(rows.take(2), rows.arrivals(night, "r", tables))
    }
}
