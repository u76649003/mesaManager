package com.mesamanager.native_app.data.model

import kotlinx.serialization.Serializable

@Serializable
data class Table(
    val id: String,
    val room_id: String,
    val label: String,
    val position_x: Float,
    val position_y: Float,
    val rotation: Float = 0f,
    val capacity: Int? = null,
    val status: String = "available", // available | reserved | occupied | cleaning | blocked
    val shape: String = "circle",     // circle | square | rectangle
    val is_active: Boolean = true,
    val current_reservation_id: String? = null,
    val table_type: TableCapacity? = null,
)

@Serializable
data class TableCapacity(val capacity: Int? = null)
