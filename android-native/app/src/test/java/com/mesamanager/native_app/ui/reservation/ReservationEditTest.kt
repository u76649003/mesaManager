package com.mesamanager.native_app.ui.reservation

import com.mesamanager.native_app.data.model.Reservation
import com.mesamanager.native_app.data.repository.EditFailure
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Edición de reservas por ui_update_reservation (tarea D). */
class ReservationEditTest {

    private val base = Reservation(
        id = "r-1",
        guest_name = "Ana",
        guest_phone = "600111222",
        party_size = 4,
        date = "2026-12-31",
        time = "14:00:00",
        duration_minutes = 90,
        status = "confirmed",
        group_id = "g-1",
        assigned_tables = listOf("t-4", "t-3"),
        room_id = "room-1",
        payment_status = "pending",
        updated_at = "2026-12-30T10:00:00Z",
    )
    private val tables = originalTables(base, null)
    private val roomOf: (String) -> String? = { id -> if (id.startsWith("x")) "room-2" else "room-1" }

    private fun data(form: EditForm, b: Reservation = base, t: OriginalTables = tables) = buildEditData(b, t, form, roomOf)

    // ── Mesas: no cargadas ≠ vacías (F1 de la web) ──

    @Test
    fun `assigned tables are the original tables, even without group members`() {
        assertEquals(OriginalTables.Known(listOf("t-3", "t-4")), tables)
    }

    @Test
    fun `group without assigned tables nor loaded members is unknown, not empty`() {
        val legacy = base.copy(assigned_tables = emptyList())
        assertEquals(OriginalTables.Unknown, originalTables(legacy, null))
        assertEquals(OriginalTables.Unknown, originalTables(legacy, emptyMap()))
        assertEquals(OriginalTables.Known(listOf("t-3", "t-4")), originalTables(legacy, mapOf("g-1" to listOf("t-4", "t-3"))))
    }

    @Test
    fun `single table and no table are known`() {
        assertEquals(OriginalTables.Known(listOf("t-1")), originalTables(base.copy(group_id = null, assigned_tables = emptyList(), table_id = "t-1"), null))
        assertEquals(OriginalTables.Known(emptyList()), originalTables(base.copy(group_id = null, assigned_tables = emptyList()), null))
    }

    @Test
    fun `editing name and time with unknown tables never sends tables (web F1)`() {
        val legacy = base.copy(assigned_tables = emptyList())
        val unknown = originalTables(legacy, null)
        val form = EditForm.from(legacy, unknown).copy(guestName = "Ana López", time = "14:30")
        assertNull(form.tableIds)
        val d = data(form, legacy, unknown)
        assertEquals(setOf("guest_name", "time"), d.keys)
    }

    @Test
    fun `editing name and time with known tables keeps them untouched`() {
        val d = data(EditForm.from(base, tables).copy(guestName = "Ana López", time = "14:30"))
        assertEquals(setOf("guest_name", "time"), d.keys)
        assertEquals(JsonPrimitive("Ana López"), d["guest_name"])
        assertEquals(JsonPrimitive("14:30"), d["time"])
    }

    @Test
    fun `table order alone is not a change`() {
        assertTrue(data(EditForm.from(base, tables).copy(tableIds = listOf("t-4", "t-3"))).isEmpty())
    }

    @Test
    fun `changing tables sends table_ids sorted, without room when it is the same`() {
        val d = data(EditForm.from(base, tables).copy(tableIds = listOf("t-5", "t-3")))
        assertEquals(setOf("table_ids"), d.keys)
        assertEquals(JsonArray(listOf(JsonPrimitive("t-3"), JsonPrimitive("t-5"))), d["table_ids"])
    }

    @Test
    fun `moving to another room sends its room`() {
        val d = data(EditForm.from(base, tables).copy(tableIds = listOf("x-1")))
        assertEquals(JsonPrimitive("room-2"), d["room_id"])
        assertEquals(JsonArray(listOf(JsonPrimitive("x-1"))), d["table_ids"])
    }

    @Test
    fun `explicitly removing all tables sends an empty list`() {
        val d = data(EditForm.from(base, tables).copy(tableIds = emptyList()))
        assertEquals(JsonArray(emptyList()), d["table_ids"])
        assertFalse(d.containsKey("room_id"))
    }

    @Test
    fun `tables of a seated reservation are not sent`() {
        val seated = base.copy(status = "seated")
        val d = data(EditForm.from(seated, tables).copy(tableIds = listOf("t-9")), seated)
        assertTrue(d.isEmpty())
    }

    // ── Contrato de p_data ──

    @Test
    fun `no changes means empty p_data`() {
        assertTrue(data(EditForm.from(base, tables)).isEmpty())
    }

    @Test
    fun `never sends status nor payment_status`() {
        val form = EditForm.from(base, tables).copy(
            guestName = "B", guestPhone = "", guestEmail = "b@x.es", notes = "Ventana",
            partySize = 6, date = "2027-01-02", time = "21:00", durationMinutes = 120, tableIds = listOf("t-7"),
        )
        val d = data(form)
        assertFalse(d.containsKey("status"))
        assertFalse(d.containsKey("payment_status"))
        assertEquals(
            setOf("guest_name", "guest_phone", "guest_email", "notes", "party_size", "date", "time", "duration_minutes", "table_ids"),
            d.keys,
        )
        assertEquals(JsonPrimitive(6), d["party_size"])
        assertEquals(JsonPrimitive(120), d["duration_minutes"])
        // Vacío = borrar el teléfono (el servidor guarda NULL).
        assertEquals(JsonPrimitive(""), d["guest_phone"])
    }

    @Test
    fun `whitespace-only differences are not changes`() {
        assertTrue(data(EditForm.from(base, tables).copy(guestName = " Ana ", guestPhone = "600111222 ")).isEmpty())
    }

    @Test
    fun `blocked reasons`() {
        val f = EditForm.from(base, tables)
        assertNull(editBlockedReason(f))
        assertEquals("Falta el nombre del cliente.", editBlockedReason(f.copy(guestName = " ")))
        assertEquals("La duración debe estar entre 15 y 720 minutos.", editBlockedReason(f.copy(durationMinutes = 10)))
        assertEquals("Revisa el correo del cliente.", editBlockedReason(f.copy(guestEmail = "no-es-correo")))
    }

    // ── Concurrencia ──

    @Test
    fun `same updated_at means nobody else changed it`() {
        assertTrue(concurrentChanges(base, tables, base.copy(), tables).isEmpty())
    }

    @Test
    fun `detects which fields someone else changed`() {
        val latest = base.copy(time = "15:00:00", updated_at = "2026-12-30T10:05:00Z")
        assertEquals(setOf("time"), concurrentChanges(base, tables, latest, originalTables(latest, null)))
    }

    @Test
    fun `others changing a field I do not touch does not block`() {
        val latest = base.copy(notes = "Alergia", updated_at = "2026-12-30T10:05:00Z")
        val check = checkBeforeSave(base, tables, latest, originalTables(latest, null), setOf("guest_name"))
        assertEquals(EditCheck.Proceed, check)
    }

    @Test
    fun `others changing the same field is a conflict`() {
        val latest = base.copy(time = "15:00:00", updated_at = "2026-12-30T10:05:00Z")
        val check = checkBeforeSave(base, tables, latest, originalTables(latest, null), setOf("time"))
        assertEquals(EditCheck.Conflict(setOf("time")), check)
    }

    @Test
    fun `changing tables of a reservation that was seated meanwhile is a conflict`() {
        val latest = base.copy(status = "seated", updated_at = "2026-12-30T10:05:00Z")
        val check = checkBeforeSave(base, tables, latest, originalTables(latest, null), setOf("table_ids"))
        assertEquals(EditCheck.Conflict(setOf("status")), check)
    }

    @Test
    fun `cancelled meanwhile cannot be edited`() {
        val latest = base.copy(status = "cancelled", updated_at = "2026-12-30T10:05:00Z")
        assertEquals(EditCheck.NotEditable("cancelled"), checkBeforeSave(base, tables, latest, tables, setOf("guest_name")))
    }

    // ── Errores legibles (mismos textos que la web) ──

    @Test
    fun `server errors map to the web messages`() {
        assertEquals("La mesa ya está reservada a esa hora. Elige otra mesa u otra hora.", updateErrorMessage(400, "table_conflict", false))
        assertEquals("Revisa los datos de la reserva: hay algún valor no válido.", updateErrorMessage(400, "reservation_invalid", false))
        assertEquals("No tienes permiso para modificar esta reserva.", updateErrorMessage(403, "reservation_forbidden", false))
        assertEquals(
            "Las mesas asignadas no tienen plazas suficientes para esas personas. Elige otra mesa o reduce las personas.",
            updateErrorMessage(400, "capacity", false),
        )
        assertEquals("No se pudo actualizar la reserva. Vuelve a intentarlo.", updateErrorMessage(400, "invalid_group", false))
        assertEquals(EDIT_OFFLINE, updateErrorMessage(null, "timeout", true))
        assertEquals(EDIT_OFFLINE, updateErrorMessage(503, "", false))
    }

    // ── Guardado completo ──

    private class FakeServer(var row: Reservation?, var fail: Exception? = null, var readFails: Boolean = false) {
        val sent = mutableListOf<JsonObject>()
        suspend fun read(id: String): Reservation? = if (readFails) throw java.io.IOException("offline") else row
        suspend fun update(id: String, d: JsonObject): Reservation {
            fail?.let { throw it }
            sent += d
            return row!!.copy(guest_name = (d["guest_name"] as? JsonPrimitive)?.content ?: row!!.guest_name)
        }
    }

    private fun editor(s: FakeServer) = ReservationEditor(s::read, s::update)

    @Test
    fun `saves only changed fields`() = runBlocking {
        val s = FakeServer(base)
        val out = editor(s).save(base, tables, EditForm.from(base, tables).copy(guestName = "Eva"), roomOf, null)
        assertTrue(out is EditOutcome.Saved)
        assertEquals(listOf(setOf("guest_name")), s.sent.map { it.keys })
    }

    @Test
    fun `no changes does not call the server`() = runBlocking {
        val s = FakeServer(base)
        assertEquals(EditOutcome.NoChanges, editor(s).save(base, tables, EditForm.from(base, tables), roomOf, null))
        assertTrue(s.sent.isEmpty())
    }

    @Test
    fun `without the re-read nothing is sent`() = runBlocking {
        val s = FakeServer(base, readFails = true)
        val out = editor(s).save(base, tables, EditForm.from(base, tables).copy(guestName = "Eva"), roomOf, null)
        assertEquals(EditOutcome.Failed(EDIT_OFFLINE), out)
        assertTrue(s.sent.isEmpty())
    }

    @Test
    fun `conflict is reported and force sends anyway`() = runBlocking {
        val latest = base.copy(guest_name = "Otra", updated_at = "2026-12-30T11:00:00Z")
        val s = FakeServer(latest)
        val form = EditForm.from(base, tables).copy(guestName = "Eva")
        val out = editor(s).save(base, tables, form, roomOf, null)
        assertTrue(out is EditOutcome.Conflict)
        assertEquals(setOf("guest_name"), (out as EditOutcome.Conflict).keys)
        assertTrue(s.sent.isEmpty())
        assertTrue(editor(s).save(base, tables, form, roomOf, null, force = true) is EditOutcome.Saved)
        assertEquals(1, s.sent.size)
    }

    @Test
    fun `deleted or foreign reservation`() = runBlocking {
        val out = editor(FakeServer(null)).save(base, tables, EditForm.from(base, tables).copy(guestName = "Eva"), roomOf, null)
        assertEquals(EditOutcome.Failed("La reserva ya no existe o no tienes permiso para verla."), out)
    }

    @Test
    fun `server rejection shows the readable message`() = runBlocking {
        val s = FakeServer(base, fail = EditFailure(400, "table_conflict", isNetwork = false))
        val out = editor(s).save(base, tables, EditForm.from(base, tables).copy(time = "15:00"), roomOf, null)
        assertEquals(EditOutcome.Failed("La mesa ya está reservada a esa hora. Elige otra mesa u otra hora."), out)
    }
}
