package fyi.morsel.data.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "item_plate_overrides",
    foreignKeys = [
        ForeignKey(
            entity = ItemEntity::class,
            parentColumns = ["id"],
            childColumns = ["item_id"],
            onDelete = ForeignKey.CASCADE
        ),
        ForeignKey(
            entity = PlannedEntryItemEntity::class,
            parentColumns = ["id"],
            childColumns = ["planned_item_id"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [
        Index(value = ["item_id"], name = "idx_item_plate_overrides_item_id", unique = true),
        Index(value = ["planned_item_id"], name = "idx_item_plate_overrides_planned_item_id", unique = true)
    ]
)
data class ItemPlateOverrideEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    @ColumnInfo(name = "item_id")
    val itemId: Long? = null,
    @ColumnInfo(name = "planned_item_id")
    val plannedItemId: Long? = null,
    @ColumnInfo(name = "description_hash")
    val descriptionHash: String,
    @ColumnInfo(name = "spans_json")
    val spansJson: String,
    @ColumnInfo(name = "source")
    val source: String,
    @ColumnInfo(name = "updated_at")
    val updatedAt: Long
)

@Entity(
    tableName = "phrase_plate_overrides",
    indices = [
        Index(value = ["updated_at"], name = "idx_phrase_plate_overrides_updated_at")
    ]
)
data class PhrasePlateOverrideEntity(
    @PrimaryKey
    @ColumnInfo(name = "normalized_phrase")
    val normalizedPhrase: String,
    @ColumnInfo(name = "display_phrase")
    val displayPhrase: String,
    @ColumnInfo(name = "categories_csv")
    val categoriesCsv: String,
    @ColumnInfo(name = "updated_at")
    val updatedAt: Long
)
