package com.mesamanager.native_app.data.repository

import com.mesamanager.native_app.data.SupabaseClient
import com.mesamanager.native_app.data.model.RoomSetting
import com.mesamanager.native_app.data.model.ShiftSetting
import com.mesamanager.native_app.data.model.TableTypeSetting
import com.mesamanager.native_app.data.model.TenantSettings
import io.github.jan.supabase.postgrest.postgrest
import io.github.jan.supabase.postgrest.query.Order
import io.github.jan.supabase.postgrest.rpc
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Ajustes (AND-006). Reads lists directly (RLS scopes them to the tenant); every write
 * and the tenant configuration go through the ui_* RPCs in 20261217000000_ui_settings.sql,
 * which check owner/manager and never return secrets.
 */
class SettingsRepository {
    private val db = SupabaseClient.client.postgrest

    suspend fun getSettings(): TenantSettings =
        db.rpc("ui_get_settings").decodeAs()

    /**
     * Partial write: only non-null fields are changed (NULL keeps the stored value, see
     * 20261217010000_ui_tenant_settings_partial.sql). Each Ajustes section sends only its
     * own fields, so a stale copy of another section can never overwrite it (QA C7).
     */
    suspend fun updateTenantSettings(update: TenantSettingsUpdate) {
        require(!update.isEmpty()) { "Nothing to update" }
        db.rpc("ui_update_tenant_settings", update.toRpcParams())
    }

    suspend fun getShifts(): List<ShiftSetting> =
        db["shifts"].select { order("sort_order", Order.ASCENDING) }.decodeList()

    suspend fun saveShift(
        id: String?,
        name: String,
        startTime: String,
        endTime: String,
        days: List<Int>,
        isActive: Boolean,
    ): String = db.rpc(
        "ui_upsert_shift",
        buildJsonObject {
            put("p_id", id?.let(::JsonPrimitive) ?: JsonNull)
            put("p_name", name)
            put("p_start_time", startTime)
            put("p_end_time", endTime)
            put("p_days_of_week", JsonArray(days.sorted().map(::JsonPrimitive)))
            put("p_is_active", isActive)
        },
    ).decodeAs()

    suspend fun getRooms(): List<RoomSetting> =
        db["rooms"].select { order("sort_order", Order.ASCENDING) }.decodeList()

    suspend fun saveRoom(
        id: String?,
        name: String,
        description: String,
        canvasWidth: Int,
        canvasHeight: Int,
        backgroundColor: String,
    ): String = db.rpc(
        "ui_upsert_room",
        buildJsonObject {
            put("p_id", id?.let(::JsonPrimitive) ?: JsonNull)
            put("p_name", name)
            put("p_description", description)
            put("p_canvas_width", canvasWidth)
            put("p_canvas_height", canvasHeight)
            put("p_background_color", backgroundColor)
        },
    ).decodeAs()

    suspend fun getTableTypes(): List<TableTypeSetting> =
        db["table_types"].select { order("name", Order.ASCENDING) }.decodeList()

    suspend fun saveTableType(
        id: String?,
        name: String,
        shape: String,
        capacity: Int,
        width: Int,
        height: Int,
        color: String,
    ): String = db.rpc(
        "ui_upsert_table_type",
        buildJsonObject {
            put("p_id", id?.let(::JsonPrimitive) ?: JsonNull)
            put("p_name", name)
            put("p_shape", shape)
            put("p_capacity", capacity)
            put("p_width", width)
            put("p_height", height)
            put("p_color", color)
        },
    ).decodeAs()

    suspend fun deleteTableType(id: String) {
        db.rpc("ui_delete_table_type", buildJsonObject { put("p_id", id) })
    }
}

/** Fields of one Ajustes section; null means "do not touch". */
data class TenantSettingsUpdate(
    val gracePeriodMinutes: Int? = null,
    val assistantName: String? = null,
    val bizumPhone: String? = null,
    val bizumName: String? = null,
) {
    fun isEmpty() = gracePeriodMinutes == null && assistantName == null &&
        bizumPhone == null && bizumName == null

    fun toRpcParams(): JsonObject = buildJsonObject {
        put("p_grace_period_minutes", gracePeriodMinutes)
        put("p_assistant_name", assistantName)
        put("p_bizum_phone", bizumPhone)
        put("p_bizum_name", bizumName)
    }
}
