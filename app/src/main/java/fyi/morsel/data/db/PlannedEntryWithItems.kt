package fyi.morsel.data.db

import androidx.room.ColumnInfo
import androidx.room.Embedded
import androidx.room.Relation

data class PlannedEntryWithItems(
    @Embedded
    val plannedEntry: PlannedEntryEntity,
    @Relation(
        parentColumn = "id",
        entityColumn = "planned_entry_id"
    )
    val items: List<PlannedEntryItemEntity>
)

data class RecentItemCandidateRow(
    @ColumnInfo(name = "description")
    val description: String,
    @ColumnInfo(name = "type")
    val type: String,
    @ColumnInfo(name = "slot")
    val slot: String?,
    @ColumnInfo(name = "timestamp_millis")
    val timestampMillis: Long,
    @ColumnInfo(name = "row_id")
    val rowId: Long
)
