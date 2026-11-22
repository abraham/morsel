package fyi.morsel.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

@Dao
interface ItemDao {
    @Transaction
    @Query("SELECT * FROM items ORDER BY consumed_at DESC, created_at DESC, id DESC")
    fun observeItemsWithPhotos(): Flow<List<ItemWithPhotos>>

    @Transaction
    @Query("SELECT * FROM items WHERE type = :type ORDER BY consumed_at DESC, created_at DESC, id DESC")
    fun observeItemsWithPhotosByType(type: String): Flow<List<ItemWithPhotos>>

    @Transaction
    @Query("SELECT * FROM items WHERE id = :itemId")
    fun observeItemWithPhotos(itemId: Long): Flow<ItemWithPhotos?>

    @Transaction
    @Query("SELECT * FROM items WHERE id = :itemId")
    suspend fun getItemWithPhotos(itemId: Long): ItemWithPhotos?

    @Query(
        "SELECT * FROM items WHERE location_label IS NOT NULL ORDER BY consumed_at DESC, created_at DESC, id DESC"
    )
    suspend fun getItemsWithLocations(): List<ItemEntity>

    @Query(
        "SELECT EXISTS(SELECT 1 FROM items WHERE type = 'FOOD' AND consumed_at >= :startMillis AND consumed_at <= :endMillis)"
    )
    suspend fun hasFoodConsumedBetween(startMillis: Long, endMillis: Long): Boolean

    @Insert
    suspend fun insertItem(item: ItemEntity): Long

    @Update
    suspend fun updateItem(item: ItemEntity): Int

    @Query("DELETE FROM items WHERE id = :itemId")
    suspend fun deleteItemById(itemId: Long): Int

    @Insert
    suspend fun insertPhotos(photos: List<ItemPhotoEntity>)

    @Query("DELETE FROM item_photos WHERE item_id = :itemId")
    suspend fun deletePhotosForItem(itemId: Long)

    @Query("SELECT file_name FROM item_photos")
    suspend fun getAllPhotoFileNames(): List<String>

    @Upsert
    suspend fun upsertDraft(draft: ItemDraftEntity)

    @Query("SELECT * FROM item_drafts WHERE id = :draftId")
    suspend fun getDraft(draftId: String): ItemDraftEntity?

    @Query("DELETE FROM item_drafts WHERE id = :draftId")
    suspend fun deleteDraft(draftId: String)

    @Query("DELETE FROM item_drafts WHERE updated_at <= :cutoffMillis")
    suspend fun deleteDraftsUpdatedBefore(cutoffMillis: Long): Int

    @Query("SELECT * FROM saved_places ORDER BY updated_at DESC, id DESC")
    fun observeSavedPlaces(): Flow<List<SavedPlaceEntity>>

    @Query("SELECT * FROM saved_places WHERE id = :placeId")
    suspend fun getSavedPlace(placeId: Long): SavedPlaceEntity?

    @Insert
    suspend fun insertSavedPlace(place: SavedPlaceEntity): Long

    @Update
    suspend fun updateSavedPlace(place: SavedPlaceEntity): Int

    @Query("DELETE FROM saved_places WHERE id = :placeId")
    suspend fun deleteSavedPlaceById(placeId: Long): Int
}
