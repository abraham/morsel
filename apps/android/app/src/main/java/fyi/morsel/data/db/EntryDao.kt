package fyi.morsel.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface EntryDao {
    @Transaction
    @Query("SELECT * FROM entries ORDER BY consumed_at DESC, created_at DESC, id DESC")
    fun observeEntriesWithItemsAndPhotos(): Flow<List<EntryWithItemsAndPhotos>>

    @Transaction
    @Query("SELECT * FROM entries ORDER BY consumed_at DESC, created_at DESC, id DESC")
    suspend fun getAllEntriesWithItemsAndPhotos(): List<EntryWithItemsAndPhotos>

    @Transaction
    @Query(
        "SELECT * FROM entries " +
            "WHERE local_date >= :startDateIso AND local_date <= :endDateIso " +
            "ORDER BY consumed_at DESC, created_at DESC, id DESC"
    )
    fun observeEntriesInDateRange(startDateIso: String, endDateIso: String): Flow<List<EntryWithItemsAndPhotos>>

    @Transaction
    @Query("SELECT * FROM entries WHERE id = :entryId")
    fun observeEntryWithItemsAndPhotos(entryId: Long): Flow<EntryWithItemsAndPhotos?>

    @Transaction
    @Query("SELECT * FROM entries WHERE id = :entryId")
    suspend fun getEntryWithItemsAndPhotos(entryId: Long): EntryWithItemsAndPhotos?

    @Transaction
    @Query("SELECT * FROM entries WHERE uuid = :uuid LIMIT 1")
    suspend fun getEntryWithItemsAndPhotosByUuid(uuid: String): EntryWithItemsAndPhotos?

    @Query("SELECT * FROM items WHERE id = :itemId LIMIT 1")
    suspend fun getItemById(itemId: Long): ItemEntity?

    @Query("SELECT * FROM items WHERE uuid = :uuid LIMIT 1")
    suspend fun getItemByUuid(uuid: String): ItemEntity?

    @Query("SELECT * FROM item_photos WHERE uuid = :uuid LIMIT 1")
    suspend fun getPhotoByUuid(uuid: String): ItemPhotoEntity?

    @Query("SELECT * FROM item_photos")
    suspend fun getAllPhotos(): List<ItemPhotoEntity>

    @Transaction
    @Query(
        "SELECT * FROM entries " +
            "WHERE local_date = :localDateIso AND slot = :slot " +
            "ORDER BY consumed_at ASC, id ASC"
    )
    suspend fun getEntriesForSlotOnDate(localDateIso: String, slot: String): List<EntryWithItemsAndPhotos>

    @Query("SELECT EXISTS(SELECT 1 FROM entries)")
    fun observeHasAnyEntries(): Flow<Boolean>

    @Query("SELECT EXISTS(SELECT 1 FROM entries)")
    suspend fun hasAnyEntries(): Boolean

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

    @Query("DELETE FROM entries")
    suspend fun deleteAllEntries()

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

    @Update
    suspend fun updatePhoto(photo: ItemPhotoEntity): Int

    @Query("DELETE FROM item_photos WHERE id = :photoId")
    suspend fun deletePhotoById(photoId: Long): Int

    @Query("DELETE FROM item_photos WHERE item_id = :itemId")
    suspend fun deletePhotosForItem(itemId: Long)

    @Query("SELECT file_name FROM item_photos WHERE file_name IS NOT NULL")
    suspend fun getAllPhotoFileNames(): List<String>
}
