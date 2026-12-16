package com.mesamanager.native_app.data.repository

import com.mesamanager.native_app.data.SupabaseClient
import com.mesamanager.native_app.data.model.Reservation
import io.github.jan.supabase.postgrest.postgrest
import io.github.jan.supabase.postgrest.rpc
import kotlinx.serialization.Serializable
import com.mesamanager.native_app.BuildConfig
import io.github.jan.supabase.auth.auth
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL
import org.json.JSONObject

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
        val token = SupabaseClient.client.auth.currentSessionOrNull()?.accessToken
            ?: error("Inicia sesión para cancelar la reserva.")
        withContext(Dispatchers.IO) {
            val connection = URL("${BuildConfig.API_BASE_URL}/api/reservations/cancel")
                .openConnection() as HttpURLConnection
            try {
                connection.instanceFollowRedirects = false
                connection.requestMethod = "POST"
                connection.connectTimeout = 10000
                connection.readTimeout = 30000
                connection.doOutput = true
                connection.setRequestProperty("Authorization", "Bearer $token")
                connection.setRequestProperty("Content-Type", "application/json")
                connection.outputStream.use { it.write(JSONObject().put("id", id).toString().toByteArray()) }
                if (connection.responseCode != 200) {
                    val body = connection.errorStream?.bufferedReader()?.use { it.readText() }
                    error(runCatching { JSONObject(body ?: "").getString("error") }
                        .getOrDefault("No se pudo cancelar la reserva. Revisa el anticipo."))
                }
            } finally {
                connection.disconnect()
            }
        }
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

    suspend fun createReservation(payload: ReservationPayload): Reservation {
        return db.rpc("ui_create_reservation", mapOf("p_data" to payload))
            .decodeAs<Reservation>()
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
