package fyi.morsel.data.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import java.util.UUID

@Entity(
    tableName = "saved_places",
    indices = [
        Index(value = ["uuid"], name = "idx_saved_places_uuid", unique = true),
        Index(value = ["updated_at"], name = "idx_saved_places_updated_at")
    ]
)
data class SavedPlaceEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    @ColumnInfo(name = "uuid")
    val uuid: String = UUID.randomUUID().toString(),
    @ColumnInfo(name = "label")
    val label: String,
    @ColumnInfo(name = "address")
    val address: String? = null,
    @ColumnInfo(name = "latitude")
    val latitude: Double? = null,
    @ColumnInfo(name = "longitude")
    val longitude: Double? = null,
    @ColumnInfo(name = "osm_type")
    val osmType: String? = null,
    @ColumnInfo(name = "osm_id")
    val osmId: Long? = null,
    @ColumnInfo(name = "created_at")
    val createdAt: Long,
    @ColumnInfo(name = "updated_at")
    val updatedAt: Long
)
