package com.mesamanager.native_app.data.model

import kotlinx.serialization.Serializable

@Serializable
data class Room(
    val id: String,
    val name: String,
    val tenant_id: String? = null,
    val canvas_width: Float = 1200f,
    val canvas_height: Float = 800f,
)
