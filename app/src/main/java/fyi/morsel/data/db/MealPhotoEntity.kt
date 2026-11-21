package fyi.morsel.data.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "meal_photos",
    foreignKeys = [
        ForeignKey(
            entity = MealEntity::class,
            parentColumns = ["id"],
            childColumns = ["meal_id"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [
        Index(value = ["meal_id"], name = "idx_meal_photos_meal_id"),
        Index(value = ["file_name"], unique = true),
        Index(value = ["meal_id", "position"], unique = true)
    ]
)
data class MealPhotoEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    @ColumnInfo(name = "meal_id")
    val mealId: Long,
    @ColumnInfo(name = "file_name")
    val fileName: String,
    @ColumnInfo(name = "position")
    val position: Int,
    @ColumnInfo(name = "created_at")
    val createdAt: Long
)
