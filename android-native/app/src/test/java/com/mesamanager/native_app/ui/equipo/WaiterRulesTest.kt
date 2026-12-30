package com.mesamanager.native_app.ui.equipo

import com.mesamanager.native_app.data.model.Reservation
import com.mesamanager.native_app.data.model.Waiter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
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

    // Mirrors supabase/seed.sql: QA-1011 is assigned to the inactive "Marco Baja".
    @Test fun seedReservationOfTheInactiveWaiterIsLabelledInactive() {
        val seedWaiters = listOf(
            Waiter(id = "90000000-0000-4000-8000-0000000000a1", name = "Lucía Activa", is_active = true),
            Waiter(id = "90000000-0000-4000-8000-0000000000a2", name = "Marco Baja", is_active = false),
        )
        val qa1011 = Reservation(
            id = "80000000-0000-4000-8000-000000000011",
            guest_name = "Camarero Inactivo QA", party_size = 2,
            date = "2027-01-08", time = "13:00",
            waiter_id = "90000000-0000-4000-8000-0000000000a2",
        )
        assertEquals("Marco Baja (inactivo)", seedWaiters.labelFor(qa1011.waiter_id))
        // Still listed under "Inactivos" in Equipo, never offered as a new assignment.
        assertEquals(listOf("Marco Baja"), seedWaiters.filterBy(WaiterFilter.INACTIVE).map { it.name })
        assertEquals(listOf("Lucía Activa"), seedWaiters.assignable(null).map { it.name })
    }

    // Issue #36: owner and manager manage waiters; other roles read only.
    @Test fun onlyOwnerAndManagerManageWaiters() {
        assertTrue(canManageWaiters("owner"))
        assertTrue(canManageWaiters("manager"))
        assertFalse(canManageWaiters("waiter"))
        assertFalse(canManageWaiters("staff"))
        assertFalse(canManageWaiters(null))
    }

    @Test fun readOnlyNoticeExplainsWhy() {
        assertNull(waiterReadOnlyNotice("owner", roleError = false))
        assertNull(waiterReadOnlyNotice("manager", roleError = true))
        assertEquals(
            "Solo el propietario o un encargado pueden dar de alta, editar o dar de baja camareros.",
            waiterReadOnlyNotice("waiter", roleError = false),
        )
        assertEquals(
            "No se pudo comprobar tu rol. Equipo queda en solo lectura hasta que reintentes.",
            waiterReadOnlyNotice(null, roleError = true),
        )
    }

    @Test fun rpcErrorsAreTranslated() {
        assertEquals(
            "Revisa los datos: el nombre es obligatorio (hasta 120 caracteres), el teléfono hasta 50 y el email hasta 254.",
            waiterErrorMessage(Exception("settings_invalid (22023)")),
        )
        // H8: 42501 / settings_forbidden as PostgREST reports it.
        assertEquals(
            "No tienes permiso para gestionar el personal.",
            waiterErrorMessage(Exception("settings_forbidden")),
        )
        assertEquals(
            "No tienes permiso para gestionar el personal.",
            waiterErrorMessage(Exception("{\"code\":\"42501\",\"message\":\"settings_forbidden\"}")),
        )
        assertEquals(
            "No se pudo completar la operación. Revisa la conexión y vuelve a intentarlo.",
            waiterErrorMessage(Exception("timeout")),
        )
    }
}
