package fyi.morsel.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface SavedMealDao {
    @Query("SELECT * FROM saved_meals ORDER BY is_favorite DESC, updated_at DESC, id DESC")
    fun observeSavedMeals(): Flow<List<SavedMealEntity>>

    @Query("SELECT * FROM saved_meals ORDER BY is_favorite DESC, updated_at DESC, id DESC")
    suspend fun getAllSavedMeals(): List<SavedMealEntity>

    @Query("SELECT * FROM saved_meals WHERE id = :mealId")
    suspend fun getSavedMeal(mealId: Long): SavedMealEntity?

    @Query("SELECT * FROM saved_meals WHERE uuid = :uuid LIMIT 1")
    suspend fun getSavedMealByUuid(uuid: String): SavedMealEntity?

    @Query("SELECT * FROM saved_meals WHERE normalized_key = :normalizedKey LIMIT 1")
    suspend fun getSavedMealByNormalizedKey(normalizedKey: String): SavedMealEntity?

    @Insert
    suspend fun insertSavedMeal(meal: SavedMealEntity): Long

    @Update
    suspend fun updateSavedMeal(meal: SavedMealEntity): Int

    @Query("DELETE FROM saved_meals WHERE id = :mealId")
    suspend fun deleteSavedMealById(mealId: Long): Int

    @Query("DELETE FROM saved_meals WHERE uuid = :uuid")
    suspend fun deleteSavedMealByUuid(uuid: String): Int

    @Query("DELETE FROM saved_meals")
    suspend fun deleteAllSavedMeals()
}
