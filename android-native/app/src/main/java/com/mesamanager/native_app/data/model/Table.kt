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
    /** Embedded `table_types(capacity)` when the query requests it (issue #27, AND-006 #53). */
    val table_type: TableCapacity? = null,
)

/** Capacity of the table's type, embedded from `tables -> table_types`. */
@Serializable
data class TableCapacity(val capacity: Int? = null)

/** Web parity (`capacity ?? table_type?.capacity ?? 4`). */
const val DEFAULT_TABLE_CAPACITY = 4

/**
 * Explicit capacity wins, then the table type, then 4 — the same rule the web
 * and Nueva reserva (`Table.places`) use (issue #27 P2: Service used to draw
 * `capacity ?: 2` and never loaded `table_type`).
 */
fun Table.withResolvedCapacity(): Table =
    if (capacity != null) this else copy(capacity = table_type?.capacity ?: DEFAULT_TABLE_CAPACITY)
