package fyi.morsel.data.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import fyi.morsel.data.ItemType

/**
 * An unsaved editor session, kept in the encrypted database rather than in `SavedStateHandle` (whose
 * bundles are serialized in plaintext through `system_server`) so it survives process death.
 */
@Entity(
    tableName = "item_drafts",
    indices = [Index(value = ["updated_at"], name = "idx_item_drafts_updated_at")]
)
data class ItemDraftEntity(
    @PrimaryKey
    @ColumnInfo(name = "id")
    val id: String,
    @ColumnInfo(name = "item_id")
    val itemId: Long?,
    @ColumnInfo(name = "type", defaultValue = "'FOOD'")
    val type: String = ItemType.FOOD.name,
    @ColumnInfo(name = "description")
    val description: String,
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
