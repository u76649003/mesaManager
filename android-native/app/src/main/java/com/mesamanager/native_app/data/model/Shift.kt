package com.mesamanager.native_app.data.model

import kotlinx.serialization.Serializable

@Serializable
data class Shift(
    val id: String,
    val name: String,
    val start_time: String,
    val end_time: String,
    val is_active: Boolean = true,
    val days_of_week: List<Int> = emptyList(),
)
