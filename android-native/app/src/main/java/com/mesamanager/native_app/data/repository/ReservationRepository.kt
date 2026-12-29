package com.mesamanager.native_app.data.repository

import com.mesamanager.native_app.data.SupabaseClient
import com.mesamanager.native_app.data.model.Reservation
import io.github.jan.supabase.postgrest.postgrest
import io.github.jan.supabase.postgrest.rpc
import android.content.Context
import android.content.SharedPreferences
import io.github.jan.supabase.auth.auth
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.util.UUID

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

    suspend fun version(id: String): String = db["reservations"].select {
        filter { eq("id", id) }
    }.decodeSingle<Reservation>().updated_at.also { check(it.isNotBlank()) }

    suspend fun updateParty(id: String, size: Int, seen: String) {
        require(size > 0)
        val changed = db.rpc("ui_update_party_size", buildJsonObject {
            put("p_id", id)
            put("p_size", size)
            put("p_seen", seen)
        }).decodeAs<String>()
        check(changed == id)
    }

    companion object {
        private lateinit var pending: SharedPreferences

        fun init(context: Context) {
            pending = context.getSharedPreferences("reservation_requests", Context.MODE_PRIVATE)
        }

        // Persist before sending. Keep one unconfirmed request per entry point, independent of edits.
        @Synchronized
        private fun claim(slot: String): String {
            pending.getString(slot, null)?.let { return it }
            val key = UUID.randomUUID().toString()
            check(pending.edit().putString(slot, key).commit())
            return key
        }

        @Synchronized
        private fun acknowledge(slot: String, key: String) {
            if (pending.getString(slot, null) == key) check(pending.edit().remove(slot).commit())
        }
    }

    // A changed retry can refer to an already committed booking. Only an
    // explicit dismissal of that intent may release its key.
    val conflict = MutableStateFlow<(() -> Unit)?>(null)

    suspend fun createReservation(payload: ReservationPayload, voice: Boolean = false): Reservation = withContext(Dispatchers.IO) {
        require(payload.duration_minutes in 15..720 && payload.party_size > 0)
        val actor = requireNotNull(SupabaseClient.client.auth.currentUserOrNull()).id
        val tenant = db.rpc("current_tenant_id").decodeAs<String>()
        val channel = if (voice) "voice" else "form"
        val slot = "v2:$tenant:$actor:$channel"
        val key = claim(slot)
        val row = try {
            db.rpc("ui_create_reservation", mapOf("p_data" to payload.copy(request_id = key)))
                .decodeAs<Reservation>()
        } catch (failure: Exception) {
            if (failure.message?.contains("key_reused") == true) {
                conflict.value = { acknowledge(slot, key) }
            }
            throw failure
        }
        check(row.id.isNotBlank() && row.tenant_id == tenant)
        acknowledge(slot, key)
        row
    }
}

@Serializable
data class ReservationPayload(
    val request_id: String? = null,
    val expected_table_ids: List<String>? = null,
    /** Todas las mesas elegidas; con varias, el servidor reserva el grupo (existente o nuevo). */
    val table_ids: List<String>? = null,
    val guest_name: String,
    val guest_phone: String? = null,
    val guest_email: String? = null,
    val party_size: Int,
    val date: String,
    val time: String,
    val duration_minutes: Int = 90,
    val notes: String? = null,
    val table_id: String? = null,
    val group_id: String? = null,
    val room_id: String? = null,
    val status: String = "confirmed",
    val send_email: Boolean = false,
    val is_prepayment: Boolean = false,
    val prepayment_amount: Int = 0,
    val payment_status: String = "no_payment_required",
)
