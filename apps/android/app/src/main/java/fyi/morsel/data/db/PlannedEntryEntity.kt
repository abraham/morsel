package fyi.morsel.data.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import fyi.morsel.data.ItemType
import fyi.morsel.data.PlannedEntryStatus
import java.util.UUID

@Entity(
    tableName = "planned_entries",
    foreignKeys = [
        ForeignKey(
            entity = EntryEntity::class,
            parentColumns = ["id"],
            childColumns = ["logged_entry_id"],
            onDelete = ForeignKey.SET_NULL
        )
    ],
    indices = [
        Index(value = ["uuid"], name = "idx_planned_entries_uuid", unique = true),
        Index(value = ["planned_date", "status"], name = "idx_planned_entries_date_status"),
        Index(value = ["batch_id"], name = "idx_planned_entries_batch_id"),
        Index(value = ["logged_entry_id"], name = "idx_planned_entries_logged_entry_id")
    ]
)
data class PlannedEntryEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    @ColumnInfo(name = "uuid")
    val uuid: String,
    @ColumnInfo(name = "batch_id")
    val batchId: String? = null,
    @ColumnInfo(name = "planned_date")
    val plannedDate: String,
    @ColumnInfo(name = "slot")
    val slot: String,
    @ColumnInfo(name = "planned_time")
    val plannedTime: String? = null,
    @ColumnInfo(name = "status", defaultValue = "'PLANNED'")
    val status: String = PlannedEntryStatus.PLANNED.name,
    @ColumnInfo(name = "logged_entry_id")
    val loggedEntryId: Long? = null,
    @ColumnInfo(name = "logged_as_planned")
    val loggedAsPlanned: Boolean? = null,
    @ColumnInfo(name = "created_at")
    val createdAt: Long,
    @ColumnInfo(name = "updated_at")
    val updatedAt: Long
)

@Entity(
    tableName = "planned_entry_items",
    foreignKeys = [
        ForeignKey(
            entity = PlannedEntryEntity::class,
            parentColumns = ["id"],
            childColumns = ["planned_entry_id"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [
        Index(value = ["uuid"], name = "idx_planned_entry_items_uuid", unique = true),
        Index(value = ["planned_entry_id"], name = "idx_planned_entry_items_entry_id"),
        Index(
            value = ["planned_entry_id", "position"],
            name = "index_planned_entry_items_planned_entry_id_position",
            unique = true
        )
    ]
)
data class PlannedEntryItemEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    @ColumnInfo(name = "uuid")
    val uuid: String = UUID.randomUUID().toString(),
    @ColumnInfo(name = "planned_entry_id")
    val plannedEntryId: Long,
    @ColumnInfo(name = "position")
    val position: Int,
    @ColumnInfo(name = "type", defaultValue = "'FOOD'")
    val type: String = ItemType.FOOD.name,
    @ColumnInfo(name = "description")
    val description: String
)
