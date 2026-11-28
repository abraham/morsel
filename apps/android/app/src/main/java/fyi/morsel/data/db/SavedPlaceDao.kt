package fyi.morsel.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface SavedPlaceDao {
    @Query(
        "SELECT * FROM entries WHERE location_label IS NOT NULL ORDER BY consumed_at DESC, created_at DESC, id DESC"
    )
    suspend fun getEntriesWithLocations(): List<EntryEntity>

    @Query("SELECT * FROM saved_places ORDER BY updated_at DESC, id DESC")
    fun observeSavedPlaces(): Flow<List<SavedPlaceEntity>>

    @Query("SELECT * FROM saved_places ORDER BY updated_at DESC, id DESC")
    suspend fun getAllSavedPlaces(): List<SavedPlaceEntity>

    @Query("SELECT * FROM saved_places WHERE id = :placeId")
    suspend fun getSavedPlace(placeId: Long): SavedPlaceEntity?

    @Query("SELECT * FROM saved_places WHERE uuid = :uuid LIMIT 1")
    suspend fun getSavedPlaceByUuid(uuid: String): SavedPlaceEntity?

    @Insert
    suspend fun insertSavedPlace(place: SavedPlaceEntity): Long

    @Update
    suspend fun updateSavedPlace(place: SavedPlaceEntity): Int

    @Query("DELETE FROM saved_places WHERE id = :placeId")
    suspend fun deleteSavedPlaceById(placeId: Long): Int

    @Query("DELETE FROM saved_places WHERE uuid = :uuid")
    suspend fun deleteSavedPlaceByUuid(uuid: String): Int

    @Query("DELETE FROM saved_places")
    suspend fun deleteAllSavedPlaces()
}
