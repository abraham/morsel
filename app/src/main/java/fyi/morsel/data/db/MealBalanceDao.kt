package fyi.morsel.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface MealBalanceDao {
    @Query("SELECT * FROM item_plate_overrides")
    fun observeItemOverrides(): Flow<List<ItemPlateOverrideEntity>>

    @Query("SELECT * FROM item_plate_overrides")
    suspend fun getAllItemOverrides(): List<ItemPlateOverrideEntity>

    @Query("SELECT * FROM phrase_plate_overrides ORDER BY updated_at DESC, normalized_phrase ASC")
    fun observePhraseOverrides(): Flow<List<PhrasePlateOverrideEntity>>

    @Query("SELECT * FROM phrase_plate_overrides ORDER BY updated_at DESC, normalized_phrase ASC")
    suspend fun getAllPhraseOverrides(): List<PhrasePlateOverrideEntity>

    @Query("SELECT * FROM item_plate_overrides WHERE item_id = :itemId LIMIT 1")
    suspend fun getItemOverrideByItemId(itemId: Long): ItemPlateOverrideEntity?

    @Query("SELECT * FROM item_plate_overrides WHERE planned_item_id = :plannedItemId LIMIT 1")
    suspend fun getItemOverrideByPlannedItemId(plannedItemId: Long): ItemPlateOverrideEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertItemOverride(entity: ItemPlateOverrideEntity): Long

    @Query("DELETE FROM item_plate_overrides WHERE item_id = :itemId")
    suspend fun deleteItemOverrideByItemId(itemId: Long): Int

    @Query("DELETE FROM item_plate_overrides WHERE planned_item_id = :plannedItemId")
    suspend fun deleteItemOverrideByPlannedItemId(plannedItemId: Long): Int

    @Query("DELETE FROM item_plate_overrides")
    suspend fun deleteAllItemOverrides()

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertPhraseOverride(entity: PhrasePlateOverrideEntity)

    @Query("DELETE FROM phrase_plate_overrides WHERE normalized_phrase = :normalizedPhrase")
    suspend fun deletePhraseOverride(normalizedPhrase: String): Int

    @Query("DELETE FROM phrase_plate_overrides")
    suspend fun deleteAllPhraseOverrides()
}
