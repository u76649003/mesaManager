package com.mesamanager.native_app.data.repository

import com.mesamanager.native_app.data.SupabaseClient
import com.mesamanager.native_app.data.model.Reservation
import io.github.jan.supabase.postgrest.postgrest
import io.github.jan.supabase.postgrest.rpc
import io.github.jan.supabase.exceptions.HttpRequestException
import io.github.jan.supabase.exceptions.RestException
import kotlinx.coroutines.CancellationException
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.Instant
import kotlinx.datetime.minus
import kotlinx.serialization.Serializable
import java.io.IOException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

class ReservationRepository {
    private val db = SupabaseClient.client.postgrest

    suspend fun getReservationsByDate(date: String): List<Reservation> =
        db["reservations"].select {
            filter {
                eq("date", date)
                neq("status", "cancelled")
                and { neq("status", "no_show") }
            }
        }.decodeList()

    suspend fun getAllReservations(startDate: String, endDate: String): List<Reservation> =
        db["reservations"].select {
            filter {
                gte("date", startDate)
                neq("status", "cancelled")
                // PostgREST-Kt 3.0.3 only sends the first value per query key.
                and {
                    lte("date", endDate)
                    neq("status", "no_show")
                }
            }
        }.decodeList()

    suspend fun updateReservationStatus(id: String, status: String, tableId: String? = null) {
        val params = mutableMapOf("p_id" to id, "p_status" to status)
        if (tableId != null) params["p_table_id"] = tableId
        val changedId = db.rpc("ui_transition_reservation", params).decodeAs<String>()
        check(changedId == id) { "Reservation transition not confirmed" }
    }

    suspend fun cancelReservation(id: String) {
        updateReservationStatus(id, "cancelled")
    }

    /**
     * Edita campos sueltos por ui_update_reservation (SECURITY DEFINER): sin
     * PATCH directo en reservations. El servidor comprueba restaurante, rol,
     * datos y solapes de mesa, y devuelve la fila guardada.
     */
    suspend fun updateReservationFields(id: String, fields: Map<String, String>) {
        if (fields.isEmpty()) return
        val saved = db.rpc("ui_update_reservation", reservationUpdateParams(id, fields))
            .decodeAs<Reservation>()
        check(saved.id == id) { "Reservation update not confirmed" }
    }

    /** Relectura de una reserva antes de editarla; null si no existe o no es de este restaurante. */
    suspend fun getReservation(id: String): Reservation? =
        db["reservations"].select {
            filter { eq("id", id) }
        }.decodeList<Reservation>().firstOrNull()

    /**
     * Edición desde la hoja Editar reserva: [data] es el p_data con solo los campos cambiados
     * (ver ui/reservation/ReservationEdit.kt). Devuelve la fila guardada o lanza [EditFailure].
     */
    suspend fun updateReservation(id: String, data: JsonObject): Reservation {
        val saved = try {
            db.rpc("ui_update_reservation", buildJsonObject {
                put("p_id", id)
                put("p_data", data)
            }).decodeAs<Reservation>()
        } catch (e: CancellationException) {
            throw e
        } catch (e: RestException) {
            throw EditFailure(e.statusCode, "${e.error} ${e.description.orEmpty()} ${e.message.orEmpty()}", isNetwork = false)
        } catch (e: HttpRequestException) {
            throw EditFailure(null, e.message, isNetwork = true)
        } catch (e: IOException) {
            throw EditFailure(null, e.message, isNetwork = true)
        }
        check(saved.id == id) { "Reservation update not confirmed" }
        return saved
    }

    suspend fun createReservation(payload: ReservationPayload): Reservation {
        return db.rpc("ui_create_reservation", mapOf("p_data" to payload))
            .decodeAs<Reservation>()
    }

    /** Misma llamada, con el fallo clasificado para los reintentos idempotentes. */
    suspend fun createReservationClassified(payload: ReservationPayload): Reservation = try {
        createReservation(payload)
    } catch (e: CancellationException) {
        throw e
    } catch (e: RestException) {
        throw classifyFailure(e.statusCode, "${e.error} ${e.description.orEmpty()}", isNetwork = false)
    } catch (e: HttpRequestException) {
        throw classifyFailure(null, e.message, isNetwork = true)
    } catch (e: IOException) {
        throw classifyFailure(null, e.message, isNetwork = true)
    }

    /** Candidatas para reconciliar un alta cuya respuesta se perdió. */
    suspend fun findCreatedSince(payload: ReservationPayload, since: String): List<Reservation> {
        // Margen para la diferencia de reloj entre el móvil y el servidor.
        val from = Instant.parse(since).minus(10, DateTimeUnit.MINUTE).toString()
        return db["reservations"].select {
            filter {
                eq("date", payload.date)
                eq("guest_name", payload.guest_name.trim())
                and {
                    eq("party_size", payload.party_size)
                    gte("created_at", from)
                }
            }
        }.decodeList()
    }
}

/** Fallo de ui_update_reservation, sin depender de supabase-kt en la lógica de la hoja. */
class EditFailure(val statusCode: Int?, message: String?, val isNetwork: Boolean) : Exception(message)

@Serializable
data class ReservationPayload(
    val guest_name: String,
    val guest_phone: String? = null,
    val guest_email: String? = null,
    val party_size: Int,
    val date: String,
    val time: String,
    val duration_minutes: Int = 90,
    val notes: String? = null,
    val table_id: String? = null,
    val table_ids: List<String>? = null,
    /** Mismas mesas que table_ids: con #54 sin #55 (p. ej. tras revertir #55) el servidor agrupa por esta lista. */
    val expected_table_ids: List<String>? = null,
    val group_id: String? = null,
    val room_id: String? = null,
    val status: String = "confirmed",
    val send_email: Boolean = false,
    val is_prepayment: Boolean = false,
    val prepayment_amount: Int = 0,
    val payment_status: String = "no_payment_required",
    /** Clave de idempotencia; el servidor actual la ignora (ver PR #28). */
    val request_id: String? = null,
)

/**
 * Parámetros de ui_update_reservation: p_id y p_data solo con los campos
 * recibidos. party_size va como número si lo es; si no, como texto y el
 * servidor lo rechaza (22023) en vez de guardar algo raro.
 */
internal fun reservationUpdateParams(id: String, fields: Map<String, String>): JsonObject = buildJsonObject {
    put("p_id", id)
    put("p_data", buildJsonObject {
        fields.forEach { (key, value) ->
            val number = if (key == "party_size") value.trim().toIntOrNull() else null
            put(key, if (number != null) JsonPrimitive(number) else JsonPrimitive(value))
        }
    })
}
