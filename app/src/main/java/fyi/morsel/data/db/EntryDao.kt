package fyi.morsel.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

@Dao
interface EntryDao {
    @Transaction
    @Query("SELECT * FROM entries ORDER BY consumed_at DESC, created_at DESC, id DESC")
    fun observeEntriesWithItemsAndPhotos(): Flow<List<EntryWithItemsAndPhotos>>

    @Transaction
    @Query("SELECT * FROM entries WHERE id = :entryId")
    fun observeEntryWithItemsAndPhotos(entryId: Long): Flow<EntryWithItemsAndPhotos?>

    @Transaction
    @Query("SELECT * FROM entries WHERE id = :entryId")
    suspend fun getEntryWithItemsAndPhotos(entryId: Long): EntryWithItemsAndPhotos?

    @Query(
        "SELECT * FROM entries WHERE location_label IS NOT NULL ORDER BY consumed_at DESC, created_at DESC, id DESC"
    )
    suspend fun getEntriesWithLocations(): List<EntryEntity>

    @Query(
        "SELECT EXISTS(" +
            "SELECT 1 FROM items i " +
            "INNER JOIN entries e ON i.entry_id = e.id " +
            "WHERE i.type = 'FOOD' AND e.consumed_at >= :startMillis AND e.consumed_at <= :endMillis" +
            ")"
    )
    suspend fun hasFoodConsumedBetween(startMillis: Long, endMillis: Long): Boolean

    @Insert
    suspend fun insertEntry(entry: EntryEntity): Long

    @Update
    suspend fun updateEntry(entry: EntryEntity): Int

    @Query("DELETE FROM entries WHERE id = :entryId")
    suspend fun deleteEntryById(entryId: Long): Int

    @Insert
    suspend fun insertItem(item: ItemEntity): Long

    @Update
    suspend fun updateItem(item: ItemEntity): Int

    @Query("DELETE FROM items WHERE id = :itemId")
    suspend fun deleteItemById(itemId: Long): Int

    @Query("DELETE FROM items WHERE entry_id = :entryId")
    suspend fun deleteItemsForEntry(entryId: Long)

    @Insert
    suspend fun insertPhotos(photos: List<ItemPhotoEntity>)

    @Query("DELETE FROM item_photos WHERE item_id = :itemId")
    suspend fun deletePhotosForItem(itemId: Long)

    @Query("SELECT file_name FROM item_photos")
    suspend fun getAllPhotoFileNames(): List<String>

    @Upsert
    suspend fun upsertDraft(draft: EntryDraftEntity)

    @Insert
    suspend fun insertDraftItems(items: List<EntryDraftItemEntity>)

    @Query("DELETE FROM entry_draft_items WHERE draft_id = :draftId")
    suspend fun deleteDraftItemsForDraft(draftId: String)

    @Transaction
    @Query("SELECT * FROM entry_drafts WHERE id = :draftId")
    suspend fun getDraftWithItems(draftId: String): EntryDraftWithItems?

    @Query("DELETE FROM entry_drafts WHERE id = :draftId")
    suspend fun deleteDraft(draftId: String)

    @Query("DELETE FROM entry_drafts WHERE updated_at <= :cutoffMillis")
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
