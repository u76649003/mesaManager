package com.mesamanager.native_app.data.repository

import com.mesamanager.native_app.data.SupabaseClient
import com.mesamanager.native_app.data.model.Reservation
import io.github.jan.supabase.postgrest.postgrest
import io.github.jan.supabase.postgrest.rpc
import kotlinx.serialization.Serializable

class ReservationRepository {
    private val db = SupabaseClient.client.postgrest

    suspend fun getReservationsByDate(date: String): List<Reservation> =
        db["reservations"].select {
            filter {
                eq("date", date)
                neq("status", "cancelled")
                neq("status", "no_show")
            }
        }.decodeList()

    suspend fun getAllReservations(startDate: String, endDate: String): List<Reservation> =
        db["reservations"].select {
            filter {
                gte("date", startDate)
                lte("date", endDate)
                neq("status", "cancelled")
            }
        }.decodeList()

    suspend fun updateReservationStatus(id: String, status: String) {
        db["reservations"].update(mapOf("status" to status)) {
            filter { eq("id", id) }
        }
    }

    suspend fun cancelReservation(id: String) {
        updateReservationStatus(id, "cancelled")
    }

    suspend fun updateReservationFields(id: String, fields: Map<String, String>) {
        if (fields.isEmpty()) return
        // Build a map of Any? for the update
        val updates: Map<String, Any?> = fields.entries.associate { (k, v) ->
            k to when (k) {
                "party_size" -> v.toIntOrNull() ?: v
                else -> v
            }
        }
        db["reservations"].update(updates) {
            filter { eq("id", id) }
        }
    }

    suspend fun requestPrepayment(id: String, amount: Int) {
        db["reservations"].update(
            mapOf(
                "is_prepayment" to true,
                "prepayment_amount" to amount,
                "payment_status" to "prepayment_pending",
            )
        ) { filter { eq("id", id) } }
    }

    suspend fun registerPayment(id: String, amount: Int) {
        db["reservations"].update(
            mapOf(
                "prepayment_amount" to amount,
                "payment_status" to "prepayment_paid",
            )
        ) { filter { eq("id", id) } }
    }

    /**
     * Creates a reservation via the ui_create_reservation RPC.
     * Returns Unit — the ViewModel only needs success/failure.
     * PostgREST wraps RETURNS JSONB in [{"ui_create_reservation":{...}}] which breaks
     * typed decodeSingle(); skipping decoding is the correct approach here.
     * Postgres exceptions (table_conflict, not_authenticated) propagate as RestException.
     */
    suspend fun createReservation(payload: ReservationPayload) {
        db.rpc("ui_create_reservation", mapOf("p_data" to payload))
    }
}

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
    val group_id: String? = null,
    val room_id: String? = null,
    val status: String = "confirmed",
    val send_email: Boolean = false,
    val is_prepayment: Boolean = false,
    val prepayment_amount: Int = 0,
    val payment_status: String = "no_payment_required",
)
