package fyi.morsel.data.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import fyi.morsel.data.ItemType

@Entity(
    tableName = "items",
    foreignKeys = [
        ForeignKey(
            entity = EntryEntity::class,
            parentColumns = ["id"],
            childColumns = ["entry_id"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [
        Index(value = ["uuid"], name = "idx_items_uuid", unique = true),
        Index(value = ["entry_id"], name = "idx_items_entry_id"),
        Index(value = ["entry_id", "position"], name = "index_items_entry_id_position", unique = true),
        Index(value = ["type", "entry_id"], name = "idx_items_type_entry_id"),
        Index(value = ["origin", "entry_id"], name = "idx_items_origin_entry_id")
    ]
)
data class ItemEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    @ColumnInfo(name = "uuid")
    val uuid: String,
    @ColumnInfo(name = "entry_id")
    val entryId: Long,
    @ColumnInfo(name = "position")
    val position: Int,
    @ColumnInfo(name = "type", defaultValue = "'FOOD'")
    val type: String = ItemType.FOOD.name,
    @ColumnInfo(name = "origin")
    val origin: String? = null,
    @ColumnInfo(name = "description")
    val description: String,
    @ColumnInfo(name = "created_at")
    val createdAt: Long,
    @ColumnInfo(name = "updated_at")
    val updatedAt: Long
)
