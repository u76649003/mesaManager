package com.mesamanager.native_app.data.model

import kotlinx.serialization.Serializable

@Serializable
data class TableGroup(
    val id: String,
    val room_id: String,
    val label: String,
    val member_table_ids: List<String> = emptyList(),
)

/** Row of `table_group_members` (group_id, table_id): how the web resolves groups. */
@Serializable
data class TableGroupMember(
    val group_id: String,
    val table_id: String,
)
