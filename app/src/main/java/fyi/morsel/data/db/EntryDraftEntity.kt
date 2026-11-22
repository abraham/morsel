package fyi.morsel.data.db

import androidx.room.ColumnInfo
import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.room.Relation
import fyi.morsel.data.ItemType

/**
 * An unsaved editor session for a `LogEntry`, kept in the encrypted database rather than in
 * `SavedStateHandle` (whose bundles are serialized in plaintext through `system_server`) so it
 * survives process death.
 */
@Entity(
    tableName = "entry_drafts",
    indices = [Index(value = ["updated_at"], name = "idx_entry_drafts_updated_at")]
)
data class EntryDraftEntity(
    @PrimaryKey
    @ColumnInfo(name = "id")
    val id: String,
    @ColumnInfo(name = "entry_id")
    val entryId: Long?,
    @ColumnInfo(name = "slot")
    val slot: String? = null,
    @ColumnInfo(name = "consumed_at")
    val consumedAt: Long,
    @ColumnInfo(name = "initial_consumed_at")
    val initialConsumedAt: Long,
    @ColumnInfo(name = "location_label")
    val locationLabel: String? = null,
    @ColumnInfo(name = "location_address")
    val locationAddress: String? = null,
    @ColumnInfo(name = "location_latitude")
    val locationLatitude: Double? = null,
    @ColumnInfo(name = "location_longitude")
    val locationLongitude: Double? = null,
    @ColumnInfo(name = "location_osm_type")
    val locationOsmType: String? = null,
    @ColumnInfo(name = "location_osm_id")
    val locationOsmId: Long? = null,
    @ColumnInfo(name = "location_source")
    val locationSource: String? = null,
    @ColumnInfo(name = "updated_at")
    val updatedAt: Long
)

@Entity(
    tableName = "entry_draft_items",
    foreignKeys = [
        ForeignKey(
            entity = EntryDraftEntity::class,
            parentColumns = ["id"],
            childColumns = ["draft_id"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [
        Index(value = ["draft_id"], name = "idx_entry_draft_items_draft_id"),
        Index(value = ["draft_id", "position"], name = "index_entry_draft_items_draft_id_position", unique = true)
    ]
)
data class EntryDraftItemEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    @ColumnInfo(name = "draft_id")
    val draftId: String,
    @ColumnInfo(name = "item_id")
    val itemId: Long? = null,
    @ColumnInfo(name = "position")
    val position: Int,
    @ColumnInfo(name = "type", defaultValue = "'FOOD'")
    val type: String = ItemType.FOOD.name,
    @ColumnInfo(name = "origin")
    val origin: String? = null,
    @ColumnInfo(name = "description")
    val description: String,
    @ColumnInfo(name = "photo_file_names", defaultValue = "''")
    val photoFileNames: String = ""
)

data class EntryDraftWithItems(
    @Embedded
    val draft: EntryDraftEntity,
    @Relation(
        parentColumn = "id",
        entityColumn = "draft_id"
    )
    val items: List<EntryDraftItemEntity>
)
