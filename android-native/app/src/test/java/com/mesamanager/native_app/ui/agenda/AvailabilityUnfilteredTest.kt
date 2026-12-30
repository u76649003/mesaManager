package com.mesamanager.native_app.ui.agenda

import com.mesamanager.native_app.data.model.Reservation
import com.mesamanager.native_app.data.model.Shift
import com.mesamanager.native_app.data.model.Table
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * QA F2 (#38): the per-room availability must ignore the Agenda's salón and
 * turno filters. Same numbers as QA's case on 2027-01-09 (Saturday): Salón
 * Principal has 14 tables and 3 are busy at 14:00 in Brunch, so 11 are free,
 * also with the Noche + Salón Principal filters. In Terraza (10 tables) T5 is
 * seated at 20:00, so 9 are free at 20:30.
 */
class AvailabilityUnfilteredTest {
    private val date = "2027-01-09" // Saturday (6)
    private val brunch = Shift("brunch", "Brunch", "13:00", "15:00", days_of_week = listOf(6))
    private val noche = Shift("noche", "Noche", "20:00", "23:00", days_of_week = listOf(6))
    private val shifts = listOf(brunch, noche)

    private val principal = (1..14).map { Table("m$it", "principal", "M$it", 0f, 0f) }
    private val terraza = (1..10).map { Table("t$it", "terraza", "T$it", 0f, 0f) }
    private val tables = principal + terraza

    private fun res(id: String, room: String, table: String, time: String, status: String = "confirmed") = Reservation(
        id = id, guest_name = id, party_size = 2, date = date, time = time,
        duration_minutes = 90, table_id = table, room_id = room, status = status,
    )

    private val week = listOf(
        res("brunch-m5", "principal", "m5", "13:30"),
        res("brunch-m6", "principal", "m6", "14:00"),
        res("brunch-m11", "principal", "m11", "14:00"),
        res("terraza-t5", "terraza", "t5", "20:00", status = "seated"),
    )

    private fun free(map: Map<String, List<AvailabilitySlot>>, room: String, time: String) =
        map.getValue(room).first { it.time == time }.freeTables

    @Test fun principalAt1400Has11FreeTablesFromTheUnfilteredWeek() {
        val map = availabilityByRoom(date, listOf("principal", "terraza"), tables, emptyMap(), week, shifts)
        assertEquals(11, free(map, "principal", "14:00"))
        assertEquals(9, free(map, "terraza", "20:30"))
    }

    @Test fun filtersDoNotChangeTheAvailability() {
        // With Noche + Salón Principal selected the list shows nothing of Brunch
        // or Terraza; the availability must stay the same.
        val filtered = applyFilters(week, roomId = "principal", shiftId = "noche", shiftList = shifts)
        assertEquals(emptyList<Reservation>(), filtered)
        val map = availabilityByRoom(date, listOf("principal", "terraza"), tables, emptyMap(), week, shifts)
        assertEquals(11, free(map, "principal", "14:00"))
        assertEquals(9, free(map, "terraza", "20:30"))
    }

    @Test fun theFilteredListReproducesQaF2() {
        // What 7c22344 did: feeding the filtered list gave 14 free at 14:00 and
        // 10 in Terraza at 20:30.
        val filtered = applyFilters(week, roomId = "principal", shiftId = "noche", shiftList = shifts)
        val wrong = availabilityByRoom(date, listOf("principal", "terraza"), tables, emptyMap(), filtered, shifts)
        assertEquals(14, free(wrong, "principal", "14:00"))
        assertEquals(10, free(wrong, "terraza", "20:30"))
    }
}
