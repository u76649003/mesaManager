package com.mesamanager.native_app.data.repository

import com.mesamanager.native_app.data.SupabaseClient
import com.mesamanager.native_app.data.model.Room
import com.mesamanager.native_app.data.model.Shift
import com.mesamanager.native_app.data.model.Table
import com.mesamanager.native_app.data.model.TableGroup
import com.mesamanager.native_app.data.model.TableGroupMember
import io.github.jan.supabase.postgrest.postgrest
import io.github.jan.supabase.postgrest.query.Columns
import io.github.jan.supabase.postgrest.rpc
import kotlinx.serialization.Serializable

@Serializable
private data class MemberRow(val table_id: String)

@Serializable
private data class GroupRow(
    val id: String,
    val is_active: Boolean = true,
    val table_group_members: List<MemberRow> = emptyList(),
)

@Serializable
private data class NewGroup(val room_id: String, val label: String, val is_active: Boolean = true)

@Serializable
private data class NewMember(val group_id: String, val table_id: String)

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
        db["tables"].select(
            columns = Columns.raw("*, table_type:table_types(capacity)"),
        ) {
            filter {
                eq("is_active", true)
            }
        }.decodeList()

    suspend fun getReservationTables(): List<Table> =
        db["tables"].select(Columns.raw("*,table_type:table_types(capacity)")) {
            filter {
                eq("is_active", true)
            }
        }.decodeList()

    suspend fun reservationGroups(roomId: String): List<ReservationGroup> =
        db["table_groups"].select(Columns.raw("id,table_group_members(table_id)")) {
            filter {
                eq("room_id", roomId)
                eq("is_active", true)
            }
        }.decodeList()

    suspend fun getTableGroups(): List<TableGroup> =
        db["table_groups"].select().decodeList()

    /**
     * group_id -> member table ids, read from `table_group_members` so table
     * states and availability can resolve group reservations like the web does.
     */
    suspend fun getTableGroupMembers(): Map<String, List<String>> {
        val rows: List<TableGroupMember> = db["table_group_members"]
            .select(columns = Columns.list("group_id", "table_id"))
            .decodeList()
        return rows.groupBy({ it.group_id }, { it.table_id })
    }

    suspend fun getShifts(): List<Shift> =
        db["shifts"].select {
            filter {
                eq("is_active", true)
            }
        }.decodeList()

    /**
     * Grupo activo con exactamente esas mesas: lo reutiliza si existe (otro cliente
     * o un reintento) y si no lo crea. Si fallan los miembros, borra el grupo vacío.
     */
    suspend fun findOrCreateGroup(roomId: String, tableIds: List<String>, label: String): String {
        val existing = db["table_groups"].select(
            Columns.raw("id, is_active, table_group_members(table_id)")
        ) {
            filter {
                eq("room_id", roomId)
                eq("is_active", true)
            }
        }.decodeList<GroupRow>()
        existing.map { row -> GroupMembers(row.id, row.table_group_members.map { it.table_id }, row.is_active) }
            .exactGroup(tableIds)?.let { return it.id }

        val group = db["table_groups"].insert(NewGroup(roomId, label)) { select() }.decodeSingle<GroupRow>()
        try {
            db["table_group_members"].insert(tableIds.map { NewMember(group.id, it) })
        } catch (e: Exception) {
            runCatching { db["table_groups"].delete { filter { eq("id", group.id) } } }
            throw e
        }
        return group.id
    }

    // authenticated has no UPDATE on tables; the RPC checks role, tenant and transition.
    suspend fun updateTableStatus(tableId: String, status: String) {
        val changedId = db.rpc(
            "ui_set_table_status",
            mapOf("p_id" to tableId, "p_status" to status),
        ).decodeAs<String>()
        check(changedId == tableId) { "Table transition not confirmed" }
    }
}

@kotlinx.serialization.Serializable
data class ReservationGroup(val id: String, val table_group_members: List<Member>) {
    @kotlinx.serialization.Serializable
    data class Member(val table_id: String)

    fun matches(ids: List<String>) = table_group_members.map { it.table_id }.toSet() == ids.toSet()
}
