package fyi.morsel.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query

object SyncOwnSegmentStates {
    const val PENDING = "PENDING"
    const val LIVE = "LIVE"
    const val RETIRED = "RETIRED"
}

@Dao
interface SyncOwnSegmentDao {
    @Query("SELECT * FROM sync_own_segments WHERE segment_id = :segmentId")
    suspend fun getBySegmentId(segmentId: String): SyncOwnSegmentEntity?

    @Query("SELECT * FROM sync_own_segments WHERE bucket = :bucket AND state = :state")
    suspend fun getByBucketAndState(bucket: String, state: String): List<SyncOwnSegmentEntity>

    @Query("SELECT * FROM sync_own_segments WHERE state = :state AND changed_at <= :cutoffEpochMs")
    suspend fun getByStateOlderThan(state: String, cutoffEpochMs: Long): List<SyncOwnSegmentEntity>

    @Query("SELECT * FROM sync_own_segments")
    suspend fun getAll(): List<SyncOwnSegmentEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(segment: SyncOwnSegmentEntity)

    @Query("UPDATE sync_own_segments SET state = :state, changed_at = :changedAt WHERE segment_id = :segmentId")
    suspend fun updateState(segmentId: String, state: String, changedAt: Long)

    @Query("DELETE FROM sync_own_segments WHERE segment_id = :segmentId")
    suspend fun deleteBySegmentId(segmentId: String)

    @Query("DELETE FROM sync_own_segments")
    suspend fun clearAll()
}
