package fyi.morsel.data.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import fyi.morsel.data.ItemType

@Entity(
    tableName = "items",
    indices = [
        Index(value = ["uuid"], name = "idx_items_uuid", unique = true),
        Index(value = ["consumed_at"], name = "idx_items_consumed_at"),
        Index(value = ["type", "consumed_at"], name = "idx_items_type_consumed_at")
    ]
)
data class ItemEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    @ColumnInfo(name = "uuid")
    val uuid: String,
    @ColumnInfo(name = "type", defaultValue = "'FOOD'")
    val type: String = ItemType.FOOD.name,
    @ColumnInfo(name = "description")
    val description: String,
    @ColumnInfo(name = "consumed_at")
    val consumedAt: Long,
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
    @ColumnInfo(name = "created_at")
    val createdAt: Long,
    @ColumnInfo(name = "updated_at")
    val updatedAt: Long
)
