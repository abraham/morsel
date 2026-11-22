package fyi.morsel.data.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * An unsaved editor session, kept in the encrypted database rather than in `SavedStateHandle` (whose
 * bundles are serialized in plaintext through `system_server`) so it survives process death.
 */
@Entity(
    tableName = "meal_drafts",
    indices = [Index(value = ["updated_at"], name = "idx_meal_drafts_updated_at")]
)
data class MealDraftEntity(
    @PrimaryKey
    @ColumnInfo(name = "id")
    val id: String,
    @ColumnInfo(name = "meal_id")
    val mealId: Long?,
    @ColumnInfo(name = "description")
    val description: String,
    @ColumnInfo(name = "eaten_at")
    val eatenAt: Long,
    @ColumnInfo(name = "initial_eaten_at")
    val initialEatenAt: Long,
    @ColumnInfo(name = "updated_at")
    val updatedAt: Long
)
