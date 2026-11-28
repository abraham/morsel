package fyi.morsel.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query

@Dao
interface SyncBucketStateDao {
    @Query("SELECT * FROM sync_bucket_state WHERE bucket = :bucket")
    suspend fun getBucket(bucket: String): SyncBucketStateEntity?

    @Query("SELECT * FROM sync_bucket_state WHERE dirty = 1")
    suspend fun getDirtyBuckets(): List<SyncBucketStateEntity>

    @Query("SELECT * FROM sync_bucket_state")
    suspend fun getAllBuckets(): List<SyncBucketStateEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertBucket(state: SyncBucketStateEntity)

    @Query("DELETE FROM sync_bucket_state")
    suspend fun clearAll()
}
