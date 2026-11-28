package fyi.morsel.data.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import java.util.UUID

@Entity(
    tableName = "saved_meals",
    indices = [
        Index(value = ["uuid"], name = "idx_saved_meals_uuid", unique = true),
        Index(value = ["normalized_key"], name = "idx_saved_meals_normalized_key", unique = true),
        Index(value = ["updated_at"], name = "idx_saved_meals_updated_at")
    ]
)
data class SavedMealEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    @ColumnInfo(name = "uuid")
    val uuid: String = UUID.randomUUID().toString(),
    @ColumnInfo(name = "normalized_key")
    val normalizedKey: String,
    @ColumnInfo(name = "name")
    val name: String? = null,
    @ColumnInfo(name = "description")
    val description: String,
    @ColumnInfo(name = "is_favorite")
    val isFavorite: Boolean = false,
    @ColumnInfo(name = "default_slot")
    val defaultSlot: String? = null,
    @ColumnInfo(name = "default_preparation")
    val defaultPreparation: String? = null,
    @ColumnInfo(name = "created_at")
    val createdAt: Long,
    @ColumnInfo(name = "updated_at")
    val updatedAt: Long
)
