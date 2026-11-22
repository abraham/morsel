package fyi.morsel.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

@Dao
interface MealDao {
    @Transaction
    @Query("SELECT * FROM meals ORDER BY eaten_at DESC, created_at DESC, id DESC")
    fun observeMealsWithPhotos(): Flow<List<MealWithPhotos>>

    @Transaction
    @Query("SELECT * FROM meals WHERE id = :mealId")
    fun observeMealWithPhotos(mealId: Long): Flow<MealWithPhotos?>

    @Transaction
    @Query("SELECT * FROM meals WHERE id = :mealId")
    suspend fun getMealWithPhotos(mealId: Long): MealWithPhotos?

    @Insert
    suspend fun insertMeal(meal: MealEntity): Long

    @Update
    suspend fun updateMeal(meal: MealEntity): Int

    @Query("DELETE FROM meals WHERE id = :mealId")
    suspend fun deleteMealById(mealId: Long): Int

    @Insert
    suspend fun insertPhotos(photos: List<MealPhotoEntity>)

    @Query("DELETE FROM meal_photos WHERE meal_id = :mealId")
    suspend fun deletePhotosForMeal(mealId: Long)

    @Query("SELECT file_name FROM meal_photos")
    suspend fun getAllPhotoFileNames(): List<String>

    @Upsert
    suspend fun upsertDraft(draft: MealDraftEntity)

    @Query("SELECT * FROM meal_drafts WHERE id = :draftId")
    suspend fun getDraft(draftId: String): MealDraftEntity?

    @Query("DELETE FROM meal_drafts WHERE id = :draftId")
    suspend fun deleteDraft(draftId: String)

    @Query("DELETE FROM meal_drafts WHERE updated_at <= :cutoffMillis")
    suspend fun deleteDraftsUpdatedBefore(cutoffMillis: Long): Int
}
