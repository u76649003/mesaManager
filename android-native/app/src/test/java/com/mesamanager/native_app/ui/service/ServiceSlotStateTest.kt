package com.mesamanager.native_app.ui.service

import com.mesamanager.native_app.data.model.Reservation
import com.mesamanager.native_app.data.model.Table
import com.mesamanager.native_app.data.model.TableTypeCapacity
import com.mesamanager.native_app.data.model.withResolvedCapacity
import org.junit.Assert.assertEquals
import org.junit.Test

class ServiceSlotStateTest {
    private val tables = listOf(
        Table("1", "r", "M1", 10f, 20f),
        Table("2", "r", "M2", 30f, 40f),
        Table("3", "r", "M3", 50f, 60f),
        Table("4", "r", "M4", 70f, 80f),
    )

    private val reservation = Reservation(
        id = "res", guest_name = "QA", party_size = 4,
        date = "2026-12-28", time = "13:00", table_id = "1",
    )

    @Test fun groupReservationReservesEveryMemberTable() {
        // Web parity: a group reservation carries only group_id (table_id is null)
        // and reserves every member table of the group.
        val group = reservation.copy(id = "grp", table_id = null, group_id = "g1")
        val members = mapOf("g1" to listOf("2", "3"))
        val rows = tables.forShift(listOf(group), members)
        assertEquals("available", rows[0].status)
        assertEquals("reserved", rows[1].status)
        assertEquals("reserved", rows[2].status)
        assertEquals("available", rows[3].status)
    }

    @Test fun seatedReservationPaintsTheTableOccupied() {
        val seated = reservation.copy(status = "seated")
        val rows = tables.forShift(listOf(seated))
        assertEquals("occupied", rows[0].status)
        assertEquals("available", rows[1].status)
    }

    @Test fun occupiedWinsOverReservedForTheSameTable() {
        val reserved = reservation.copy(id = "a", table_id = "1")
        val seated = reservation.copy(id = "b", table_id = "1", status = "seated")
        val rows = tables.forShift(listOf(reserved, seated))
        assertEquals("occupied", rows[0].status)
    }

    @Test fun operationalStatesArePreserved() {
        val blocked = tables[0].copy(status = "blocked")
        val cleaning = tables[1].copy(status = "cleaning")
        val rows = listOf(blocked, cleaning, tables[2], tables[3]).forShift(listOf(reservation))
        assertEquals("blocked", rows[0].status)
        assertEquals("cleaning", rows[1].status)
        assertEquals("available", rows[2].status)
        assertEquals("available", rows[3].status)
    }

    @Test fun capacityFallsBackToTypeThenFour() {
        val explicit = Table("1", "r", "M1", 0f, 0f, capacity = 6)
        val byType = Table("2", "r", "M2", 0f, 0f, table_type = TableTypeCapacity(capacity = 8))
        val missing = Table("3", "r", "M3", 0f, 0f)
        val wrongType = Table("4", "r", "M4", 0f, 0f, capacity = 2, table_type = TableTypeCapacity(capacity = 8))

        assertEquals(6, explicit.withResolvedCapacity().capacity)
        assertEquals(8, byType.withResolvedCapacity().capacity)
        assertEquals(4, missing.withResolvedCapacity().capacity)
        // Explicit capacity wins over the type.
        assertEquals(2, wrongType.withResolvedCapacity().capacity)
    }
}
