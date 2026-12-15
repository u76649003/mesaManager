package com.mesamanager.native_app.data.repository

import com.mesamanager.native_app.data.SupabaseClient
import com.mesamanager.native_app.data.model.Room
import com.mesamanager.native_app.data.model.Shift
import com.mesamanager.native_app.data.model.Table
import com.mesamanager.native_app.data.model.TableGroup
import io.github.jan.supabase.postgrest.postgrest
import io.github.jan.supabase.postgrest.query.filter.FilterOperation
import io.github.jan.supabase.postgrest.query.filter.FilterOperator

class FloorRepository {
    private val db = SupabaseClient.client.postgrest

    suspend fun getRooms(): List<Room> =
        db["rooms"].select().decodeList()

    suspend fun getTables(roomId: String): List<Table> =
        db["tables"].select {
            filter {
                eq("room_id", roomId)
                eq("is_active", true)
            }
        }.decodeList()

    suspend fun getAllTables(): List<Table> =
        db["tables"].select {
            filter {
                eq("is_active", true)
            }
        }.decodeList()

    suspend fun getTableGroups(): List<TableGroup> =
        db["table_groups"].select().decodeList()

    suspend fun getShifts(): List<Shift> =
        db["shifts"].select {
            filter {
                eq("is_active", true)
            }
        }.decodeList()

    suspend fun updateTableStatus(tableId: String, status: String) {
        db["tables"].update(mapOf("status" to status)) {
            filter { eq("id", tableId) }
        }
    }
}
