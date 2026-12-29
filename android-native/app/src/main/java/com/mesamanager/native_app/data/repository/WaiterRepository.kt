package com.mesamanager.native_app.data.repository

import com.mesamanager.native_app.data.SupabaseClient
import com.mesamanager.native_app.data.model.Waiter
import io.github.jan.supabase.postgrest.postgrest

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
        db["waiters"].insert(waiter) {
            select()
        }.decodeSingle()

    suspend fun updateWaiter(
        id: String,
        name: String,
        phone: String?,
        email: String?,
        color: String,
    ) {
        db["waiters"].update(
            {
                set("name", name)
                set("phone", phone)
                set("email", email)
                set("color", color)
            }
        ) {
            filter {
                eq("id", id)
            }
        }
    }

    suspend fun deleteWaiter(id: String) = setActive(id, false)

    suspend fun setActive(id: String, active: Boolean) {
        db["waiters"].update(
            {
                set("is_active", active)
            }
        ) {
            filter {
                eq("id", id)
            }
        }
    }
}
