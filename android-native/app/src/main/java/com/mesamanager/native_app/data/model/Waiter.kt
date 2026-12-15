package com.mesamanager.native_app.data.model

import kotlinx.serialization.Serializable

@Serializable
data class Waiter(
    val id: String = "",
    val name: String,
    val phone: String? = null,
    val email: String? = null,
    val color: String = "#6B7280",
    val is_active: Boolean = true,
    val tenant_id: String? = null,
)
