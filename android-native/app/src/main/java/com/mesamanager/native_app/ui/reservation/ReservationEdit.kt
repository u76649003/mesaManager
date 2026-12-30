package com.mesamanager.native_app.ui.reservation

import com.mesamanager.native_app.data.model.Reservation
import com.mesamanager.native_app.data.repository.validDuration
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

/*
 * Edición de reservas en Android con ui_update_reservation, mismo contrato que la web
 * (ReservationModal → useReservationStore.updateReservation):
 *  - p_data solo lleva los campos que el usuario ha cambiado respecto a la reserva abierta.
 *    Nunca status ni payment_status (la web tampoco los envía al editar).
 *  - Mesas: table_ids (0 = sin mesa, 1 = mesa, >1 = grupo que el servidor reutiliza o crea).
 *  - F1 de la web: si las mesas de la reserva no se conocen, no se envía nada de mesas.
 *    "No cargadas" (Unknown) no es lo mismo que "sin mesa" (Known(vacía)).
 */

/** Estados en los que se puede editar la reserva desde la app. */
internal val EDITABLE_STATUSES = setOf("pending", "confirmed", "seated")

/** Estados en los que se pueden cambiar sus mesas (sentada: las mesas ya están ocupadas). */
internal val TABLE_EDITABLE_STATUSES = setOf("pending", "confirmed")

internal fun Reservation.isEditable() = status in EDITABLE_STATUSES

/** Mesas de la reserva al abrir la edición. */
sealed class OriginalTables {
    data class Known(val ids: List<String>) : OriginalTables()
    /** No se han podido determinar: no se tocan al guardar. */
    object Unknown : OriginalTables()
}

/**
 * [groupMembers] es el mapa grupo → mesas si se ha cargado; si falta el grupo, las mesas
 * son desconocidas (no vacías).
 */
internal fun originalTables(r: Reservation, groupMembers: Map<String, List<String>>?): OriginalTables = when {
    r.assigned_tables.isNotEmpty() -> OriginalTables.Known(r.assigned_tables.distinct().sorted())
    r.table_id != null && r.group_id == null -> OriginalTables.Known(listOf(r.table_id))
    r.group_id != null -> groupMembers?.get(r.group_id)?.takeIf { it.isNotEmpty() }
        ?.let { OriginalTables.Known(it.distinct().sorted()) }
        ?: OriginalTables.Unknown
    else -> OriginalTables.Known(emptyList())
}

internal fun hhmm(t: String): String = t.split(":").let {
    "${it.getOrElse(0) { "0" }.trim().padStart(2, '0')}:${it.getOrElse(1) { "0" }.trim().padStart(2, '0')}"
}

/** Valores del formulario de edición. */
data class EditForm(
    val guestName: String,
    val guestPhone: String,
    val guestEmail: String,
    val notes: String,
    val partySize: Int,
    val date: String,
    val time: String,
    val durationMinutes: Int,
    /** null: mesas desconocidas, no se pueden editar ni se envían. */
    val tableIds: List<String>?,
) {
    companion object {
        fun from(r: Reservation, tables: OriginalTables) = EditForm(
            guestName = r.guest_name,
            guestPhone = r.guest_phone.orEmpty(),
            guestEmail = r.guest_email.orEmpty(),
            notes = r.notes.orEmpty(),
            partySize = r.party_size,
            date = r.date,
            time = hhmm(r.time),
            durationMinutes = r.duration_minutes,
            tableIds = (tables as? OriginalTables.Known)?.ids,
        )
    }
}

/** Valores comparables de una reserva, con las mismas claves que p_data. */
internal fun editableValues(r: Reservation, tables: OriginalTables): Map<String, Any?> = mapOf(
    "guest_name" to r.guest_name.trim(),
    "guest_phone" to r.guest_phone.orEmpty().trim(),
    "guest_email" to r.guest_email.orEmpty().trim(),
    "notes" to r.notes.orEmpty().trim(),
    "party_size" to r.party_size,
    "date" to r.date,
    "time" to hhmm(r.time),
    "duration_minutes" to r.duration_minutes,
    "table_ids" to (tables as? OriginalTables.Known)?.ids?.sorted(),
    "status" to r.status,
)

private fun formValues(f: EditForm): Map<String, Any?> = mapOf(
    "guest_name" to f.guestName.trim(),
    "guest_phone" to f.guestPhone.trim(),
    "guest_email" to f.guestEmail.trim(),
    "notes" to f.notes.trim(),
    "party_size" to f.partySize,
    "date" to f.date,
    "time" to hhmm(f.time),
    "duration_minutes" to f.durationMinutes,
    "table_ids" to f.tableIds?.distinct()?.sorted(),
)

/** Claves que el usuario ha cambiado (mesas solo si las originales se conocían). */
internal fun changedKeys(base: Reservation, baseTables: OriginalTables, form: EditForm): Set<String> {
    val before = editableValues(base, baseTables)
    val after = formValues(form)
    return after.keys.filterTo(linkedSetOf()) { key ->
        when (key) {
            "table_ids" -> baseTables is OriginalTables.Known && form.tableIds != null &&
                base.status in TABLE_EDITABLE_STATUSES && before[key] != after[key]
            else -> before[key] != after[key]
        }
    }
}

/**
 * p_data de ui_update_reservation con solo lo cambiado. [roomOf] da la sala de una mesa
 * del catálogo cargado; al cambiar de mesas se envía la sala de la primera (como la web).
 */
internal fun buildEditData(
    base: Reservation,
    baseTables: OriginalTables,
    form: EditForm,
    roomOf: (String) -> String?,
): JsonObject {
    val keys = changedKeys(base, baseTables, form)
    val values = formValues(form)
    return buildJsonObject {
        keys.forEach { key ->
            when (key) {
                "table_ids" -> {
                    val ids = values[key] as List<*>
                    put(key, JsonArray(ids.map { JsonPrimitive(it as String) }))
                    if (ids.isNotEmpty()) {
                        val room = ids.firstNotNullOfOrNull { roomOf(it as String) } ?: base.room_id
                        if (room != null && room != base.room_id) put("room_id", JsonPrimitive(room))
                    }
                }
                "party_size", "duration_minutes" -> put(key, JsonPrimitive(values[key] as Int))
                else -> put(key, JsonPrimitive(values[key] as String))
            }
        }
    }
}

/** Motivo por el que no se puede guardar todavía, o null. */
internal fun editBlockedReason(form: EditForm): String? = when {
    form.guestName.isBlank() -> "Falta el nombre del cliente."
    form.time.isBlank() -> "Falta la hora."
    form.partySize < 1 -> "Indica al menos 1 persona."
    !validDuration(form.durationMinutes) -> "La duración debe estar entre 15 y 720 minutos."
    form.guestEmail.isNotBlank() && !EMAIL.matches(form.guestEmail.trim()) -> "Revisa el correo del cliente."
    else -> null
}

private val EMAIL = Regex("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$")

/* ── Concurrencia ──────────────────────────────────────────────────── */

/** Claves que otra persona ha cambiado entre la reserva abierta y la leída antes de guardar. */
internal fun concurrentChanges(
    base: Reservation,
    baseTables: OriginalTables,
    latest: Reservation,
    latestTables: OriginalTables,
): Set<String> {
    if (base.updated_at != null && base.updated_at == latest.updated_at) return emptySet()
    val before = editableValues(base, baseTables)
    val now = editableValues(latest, latestTables)
    return before.keys.filterTo(linkedSetOf()) { key ->
        when (key) {
            // Si solo una de las dos se conoce, no se puede descartar un cambio de mesas.
            "table_ids" -> !(before[key] == null && now[key] == null) && before[key] != now[key]
            else -> before[key] != now[key]
        }
    }
}

sealed class EditCheck {
    /** Se puede enviar. */
    object Proceed : EditCheck()
    /** La reserva ya no está en un estado editable. */
    data class NotEditable(val status: String) : EditCheck()
    /** Otra persona ha cambiado alguno de los campos que el usuario también cambia. */
    data class Conflict(val keys: Set<String>) : EditCheck()
}

/**
 * Decide si se envía tras releer la reserva. Los cambios ajenos en campos que el usuario no
 * toca no bloquean: p_data no los incluye y el servidor los conserva.
 */
internal fun checkBeforeSave(
    base: Reservation,
    baseTables: OriginalTables,
    latest: Reservation,
    latestTables: OriginalTables,
    sending: Set<String>,
): EditCheck {
    if (!latest.isEditable()) return EditCheck.NotEditable(latest.status)
    val others = concurrentChanges(base, baseTables, latest, latestTables)
    // Cambiar mesas de una reserva cuyo estado ha cambiado (p. ej. ya sentada) también es conflicto.
    val mine = if ("table_ids" in sending) sending + "status" else sending
    val overlap = others.intersect(mine)
    return if (overlap.isEmpty()) EditCheck.Proceed else EditCheck.Conflict(overlap)
}

internal val FIELD_LABELS = mapOf(
    "guest_name" to "nombre",
    "guest_phone" to "teléfono",
    "guest_email" to "correo",
    "notes" to "notas",
    "party_size" to "personas",
    "date" to "fecha",
    "time" to "hora",
    "duration_minutes" to "duración",
    "table_ids" to "mesas",
    "status" to "estado",
)

internal fun conflictMessage(keys: Set<String>): String =
    "Otra persona ha cambiado esta reserva mientras la editabas (" +
        keys.mapNotNull { FIELD_LABELS[it] }.joinToString(", ") + ")."

internal fun notEditableMessage(status: String): String = when (status) {
    "cancelled" -> "La reserva ya está cancelada; no se ha guardado el cambio."
    "completed" -> "La reserva ya está completada; no se ha guardado el cambio."
    "no_show" -> "La reserva está marcada como no presentada; no se ha guardado el cambio."
    else -> "La reserva ya no se puede editar; no se ha guardado el cambio."
}

/* ── Errores legibles (mismos textos que src/lib/formErrors.ts → updateErrorMessage) ── */

internal const val EDIT_OFFLINE =
    "Sin conexión: no se ha confirmado el cambio. Revisa la reserva y vuelve a guardar."

internal fun updateErrorMessage(statusCode: Int?, message: String?, isNetwork: Boolean): String {
    val msg = message.orEmpty()
    return when {
        msg.contains("table_conflict") -> "La mesa ya está reservada a esa hora. Elige otra mesa u otra hora."
        msg.contains("reservation_invalid") || msg.contains("22023") ->
            "Revisa los datos de la reserva: hay algún valor no válido."
        msg.contains("reservation_forbidden") || msg.contains("42501") || statusCode == 403 ->
            "No tienes permiso para modificar esta reserva."
        Regex("\\bcapacity\\b").containsMatchIn(msg) ->
            "Las mesas asignadas no tienen plazas suficientes para esas personas. Elige otra mesa o reduce las personas."
        isNetwork || statusCode == null || statusCode == 408 || statusCode == 429 || statusCode >= 500 -> EDIT_OFFLINE
        else -> "No se pudo actualizar la reserva. Vuelve a intentarlo."
    }
}
