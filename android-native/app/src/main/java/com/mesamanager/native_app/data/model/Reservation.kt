package com.mesamanager.native_app.data.model

import kotlinx.serialization.Serializable

@Serializable
data class Reservation(
    val id: String = "",
    val reservation_number: String = "",
    val guest_name: String,
    val guest_phone: String? = null,
    val guest_email: String? = null,
    val party_size: Int,
    val date: String,
    val time: String,
    val duration_minutes: Int = 90,
    val status: String = "confirmed",
    val table_id: String? = null,
    val group_id: String? = null,
    val room_id: String? = null,
    val notes: String? = null,
    val payment_method: String? = null,
    val payment_status: String? = null,
    val is_prepayment: Boolean? = null,
    val updated_at: String = "",
    val assigned_tables: List<String> = emptyList(),
    val assigned_capacity: Int? = null,
    val tenant_id: String? = null,
)
