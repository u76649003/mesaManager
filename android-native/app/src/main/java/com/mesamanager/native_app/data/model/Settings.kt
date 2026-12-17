package com.mesamanager.native_app.data.model

import kotlinx.serialization.Serializable

/** Result of the ui_get_settings RPC. Secrets are only reported as configured / not configured. */
@Serializable
data class TenantSettings(
    val role: String = "waiter",
    val can_edit: Boolean = false,
    val tenant_name: String? = null,
    val grace_period_minutes: Int = 10,
    val assistant_name: String? = null,
    val bizum_phone: String? = null,
    val bizum_name: String? = null,
    val smtp_configured: Boolean = false,
    val google_email: String? = null,
    val stripe_configured: Boolean = false,
    val gemini_configured: Boolean = false,
)

@Serializable
data class ShiftSetting(
    val id: String,
    val name: String,
    val start_time: String,
    val end_time: String,
    val days_of_week: List<Int> = listOf(1, 2, 3, 4, 5, 6, 7),
    val is_active: Boolean = true,
    val sort_order: Int = 0,
)

@Serializable
data class RoomSetting(
    val id: String,
    val name: String,
    val description: String? = null,
    val canvas_width: Int = 1200,
    val canvas_height: Int = 800,
    val background_color: String? = null,
    val is_active: Boolean = true,
    val sort_order: Int = 0,
)

@Serializable
data class TableTypeSetting(
    val id: String,
    val name: String,
    val shape: String = "square",
    val capacity: Int = 4,
    val width: Int = 80,
    val height: Int = 80,
    val color: String? = null,
)
