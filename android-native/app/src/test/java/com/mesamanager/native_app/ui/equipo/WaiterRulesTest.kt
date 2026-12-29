package com.mesamanager.native_app.ui.equipo

import com.mesamanager.native_app.data.model.Waiter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WaiterRulesTest {
    private val lucia = Waiter(id = "a1", name = "Lucía Activa", is_active = true)
    private val ana = Waiter(id = "a3", name = "ana", is_active = true)
    private val marco = Waiter(id = "a2", name = "Marco Baja", is_active = false)
    private val all = listOf(marco, lucia, ana)

    @Test fun activeFilterHidesInactiveWaiters() {
        assertEquals(listOf("a3", "a1"), all.filterBy(WaiterFilter.ACTIVE).map { it.id })
    }

    @Test fun inactiveFilterShowsOnlyInactiveWaiters() {
        assertEquals(listOf("a2"), all.filterBy(WaiterFilter.INACTIVE).map { it.id })
    }

    @Test fun allFilterListsActiveFirstThenByName() {
        assertEquals(listOf("a3", "a1", "a2"), all.filterBy(WaiterFilter.ALL).map { it.id })
    }

    @Test fun countsPerFilter() {
        assertEquals(2, all.countBy(WaiterFilter.ACTIVE))
        assertEquals(1, all.countBy(WaiterFilter.INACTIVE))
        assertEquals(3, all.countBy(WaiterFilter.ALL))
    }

    @Test fun assignmentNeverOffersAnInactiveWaiterAsANewChoice() {
        assertEquals(listOf("a3", "a1"), all.assignable(null).map { it.id })
        assertEquals(listOf("a3", "a1"), all.assignable("a1").map { it.id })
    }

    @Test fun assignmentKeepsTheCurrentWaiterEvenIfInactive() {
        assertEquals(listOf("a3", "a1", "a2"), all.assignable("a2").map { it.id })
        assertEquals(listOf("a3", "a1"), all.assignable("unknown").map { it.id })
    }

    @Test fun inactiveAssignmentIsLabelled() {
        assertEquals("Lucía Activa", all.labelFor("a1"))
        assertEquals("Marco Baja (inactivo)", all.labelFor("a2"))
        assertNull(all.labelFor(null))
        assertNull(all.labelFor("unknown"))
    }
}
