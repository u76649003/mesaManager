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
    /** Mesas fijadas al asignar (#46); vacío en reservas sin mesa. */
    val assigned_tables: List<String> = emptyList(),
    val room_id: String? = null,
    val notes: String? = null,
    val payment_method: String? = null,
    val payment_status: String? = null,
    val is_prepayment: Boolean? = null,
    val waiter_id: String? = null,
    val tenant_id: String? = null,
    /** Lo pone el disparador reservations_updated_at; sirve para detectar ediciones ajenas. */
    val updated_at: String? = null,
)
