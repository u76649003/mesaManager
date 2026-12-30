package com.mesamanager.native_app.data.repository

import com.mesamanager.native_app.data.SupabaseClient
import com.mesamanager.native_app.data.model.Waiter
import io.github.jan.supabase.postgrest.postgrest
import io.github.jan.supabase.postgrest.rpc
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

class WaiterRepository {
    private val db = SupabaseClient.client.postgrest

    suspend fun getWaiters(): List<Waiter> =
        db["waiters"].select {
            filter {
                eq("is_active", true)
            }
        }.decodeList()

    /** Active and inactive waiters (issue #27, P3): Equipo filters them locally. */
    suspend fun getAllWaiters(): List<Waiter> =
        db["waiters"].select().decodeList()

    suspend fun createWaiter(waiter: Waiter): Waiter =
        // Escrituras por RPC (20261230030000): authenticated ya no escribe directo en waiters.
        waiter.copy(
            id = saveWaiter(
                null,
                buildJsonObject {
                    put("name", waiter.name)
                    put("phone", waiter.phone?.let(::JsonPrimitive) ?: JsonNull)
                    put("email", waiter.email?.let(::JsonPrimitive) ?: JsonNull)
                    put("color", waiter.color)
                    put("is_active", waiter.is_active)
                },
            ),
        )

    suspend fun updateWaiter(
        id: String,
        name: String,
        phone: String?,
        email: String?,
        color: String,
    ) {
        saveWaiter(
            id,
            buildJsonObject {
                put("name", name)
                put("phone", phone?.let(::JsonPrimitive) ?: JsonNull)
                put("email", email?.let(::JsonPrimitive) ?: JsonNull)
                put("color", color)
            },
        )
    }

    /**
     * Baja lógica (is_active = false; las reservas conservan su camarero) o
     * reactivación (issue #36).
     */
    suspend fun setActive(id: String, active: Boolean) {
        saveWaiter(id, buildJsonObject { put("is_active", active) })
    }

    /** Borrado definitivo (ui_delete_waiter): las reservas pierden waiter_id. */
    suspend fun deletePermanently(id: String) {
        db.rpc("ui_delete_waiter", buildJsonObject { put("p_id", id) })
    }

    /** ui_upsert_waiter: alta (id null) o edición parcial; devuelve el id guardado. */
    private suspend fun saveWaiter(id: String?, fields: JsonObject): String =
        db.rpc(
            "ui_upsert_waiter",
            buildJsonObject {
                put("p_id", id?.let(::JsonPrimitive) ?: JsonNull)
                put("p_data", fields)
            },
        ).decodeAs()
}
