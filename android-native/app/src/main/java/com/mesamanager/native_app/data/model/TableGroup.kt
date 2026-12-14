package com.mesamanager.native_app.data.model

import kotlinx.serialization.Serializable

@Serializable
data class TableGroup(
    val id: String,
    val room_id: String,
    val label: String,
    val member_table_ids: List<String> = emptyList(),
)
