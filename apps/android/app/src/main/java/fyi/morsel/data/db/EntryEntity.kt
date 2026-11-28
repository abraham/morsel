package fyi.morsel.data.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "entries",
    indices = [
        Index(value = ["uuid"], name = "idx_entries_uuid", unique = true),
        Index(value = ["consumed_at"], name = "idx_entries_consumed_at"),
        Index(value = ["slot", "consumed_at"], name = "idx_entries_slot_consumed_at"),
        Index(value = ["local_date", "slot"], name = "idx_entries_local_date_slot")
    ]
)
data class EntryEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    @ColumnInfo(name = "uuid")
    val uuid: String,
    @ColumnInfo(name = "slot")
    val slot: String? = null,
    @ColumnInfo(name = "consumed_at")
    val consumedAt: Long,
    @ColumnInfo(name = "local_date")
    val localDate: String,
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
