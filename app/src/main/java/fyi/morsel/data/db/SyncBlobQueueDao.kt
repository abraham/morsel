package fyi.morsel.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface SyncBlobQueueDao {
    @Query("SELECT * FROM sync_blob_queue WHERE blob_id = :blobId")
    suspend fun getByBlobId(blobId: String): SyncBlobQueueEntity?

    @Query("SELECT * FROM sync_blob_queue WHERE photo_uuid = :photoUuid LIMIT 1")
    suspend fun getByPhotoUuid(photoUuid: String): SyncBlobQueueEntity?

    @Query("SELECT COUNT(*) FROM sync_blob_queue WHERE state = 'PENDING'")
    fun observePendingCount(): Flow<Int>

    @Query(
        "SELECT * FROM sync_blob_queue " +
            "WHERE direction = :direction AND state = :state AND next_retry_at <= :nowMillis " +
            "ORDER BY next_retry_at ASC, blob_id ASC"
    )
    suspend fun getDue(direction: String, state: String, nowMillis: Long): List<SyncBlobQueueEntity>

    @Query("SELECT * FROM sync_blob_queue")
    suspend fun getAll(): List<SyncBlobQueueEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(item: SyncBlobQueueEntity)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIfAbsent(item: SyncBlobQueueEntity)

    @Query("DELETE FROM sync_blob_queue WHERE blob_id = :blobId")
    suspend fun deleteByBlobId(blobId: String)

    @Query("DELETE FROM sync_blob_queue")
    suspend fun clearAll()
}
