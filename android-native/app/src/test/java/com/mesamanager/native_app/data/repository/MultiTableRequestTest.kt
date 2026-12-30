package com.mesamanager.native_app.data.repository

import com.mesamanager.native_app.data.model.Reservation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

// Varias mesas por table_ids (#51): el servidor elige o crea el grupo. Datos ficticios.
class MultiTableRequestTest {
    private val multi = ReservationPayload(
        guest_name = "Cliente Prueba M2", party_size = 6, date = "2026-12-31", time = "21:00",
        room_id = "room-1", table_ids = listOf("t-2", "t-1"),
    )
    private fun row(tables: List<String>, group: String? = "g-new", table: String? = null) = Reservation(
        id = "r-1", guest_name = "Cliente Prueba M2", party_size = 6, date = "2026-12-31", time = "21:00:00",
        table_id = table, group_id = group, assigned_tables = tables,
    )

    @Test fun laHuellaIncluyeLasMesasSinDependerDelOrden() {
        assertEquals(multi.fingerprint(), multi.copy(table_ids = listOf("t-1", "t-2")).fingerprint())
        assertNotEquals(multi.fingerprint(), multi.copy(table_ids = listOf("t-1", "t-3")).fingerprint())
        assertEquals(multi.fingerprint(), multi.copy(request_id = "k-9").fingerprint())
    }

    @Test fun elAltaPreviaSeReconocePorLasMesasAsignadas() {
        assertTrue(row(listOf("t-1", "t-2")).matches(multi))
        assertFalse(row(listOf("t-1", "t-3")).matches(multi))
        assertFalse(row(listOf("t-1", "t-2"), group = null, table = "t-1").matches(multi))
    }

    @Test fun unaSolaMesaSigueComparandoTableId() {
        val single = multi.copy(table_ids = null, table_id = "t-1")
        assertTrue(row(listOf("t-1"), group = null, table = "t-1").matches(single))
        assertFalse(row(listOf("t-2"), group = null, table = "t-2").matches(single))
    }
}
