package com.mesamanager.native_app.ui.reservation

import com.mesamanager.native_app.data.model.Reservation
import com.mesamanager.native_app.data.model.Table
import com.mesamanager.native_app.data.model.TableCapacity
import com.mesamanager.native_app.data.repository.ReservationGroup
import com.mesamanager.native_app.ui.agenda.canSeat
import org.junit.Assert.*
import org.junit.Test

class TableSelectionTest {
    private val terrace = Table("a", "terraza", "6", 0f, 0f, capacity = 3, table_type = TableCapacity(8))
    private val tables = listOf(
        terrace, terrace.copy(id = "b", capacity = null),
        terrace.copy(id = "c", room_id = "sala", capacity = null, table_type = null),
    )

    @Test fun labelIsNotCapacityAndPrefillUsesActualRoom() {
        assertEquals(TableSelection("terraza", listOf("a"), 3), resolveTables(tables, listOf("a"), "sala", 2))
    }

    @Test fun manualEditSurvivesUntilSelectionChanges() {
        val edited = resolveTables(tables, listOf("a"), "terraza", 2).copy(people = 1)
        assertEquals(1, edited.inRoom("terraza").people)
        assertEquals(TableSelection("sala", emptyList(), 1), edited.inRoom("sala"))
        assertEquals(1, resolveTables(tables, emptyList(), "terraza", edited.people).people)
        assertEquals(8, resolveTables(tables, listOf("b"), "terraza", edited.people).people)
        assertEquals(4, resolveTables(tables, listOf("c"), "sala", edited.people).people)
    }

    @Test fun groupsRequireExactMembershipAndOneRoom() {
        val chosen = resolveTables(tables, listOf("a", "a", "b", "c"), "terraza", 2)
        assertEquals(11, chosen.people)
        val group = ReservationGroup("g", listOf(ReservationGroup.Member("b"), ReservationGroup.Member("a")))
        assertTrue(group.matches(chosen.ids))
        assertFalse(group.matches(listOf("a", "c")))
    }

    @Test fun cannotSeatUnassignedReservation() {
        val r = Reservation(guest_name = "Test", party_size = 2, date = "2026-12-17", time = "20:00")
        assertFalse(r.canSeat())
        assertTrue(r.copy(table_id = "a").canSeat())
        assertTrue(r.copy(group_id = "g").canSeat())
    }
}
