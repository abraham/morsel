package fyi.morsel.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query

@Dao
interface SyncRecordDao {
    @Query("SELECT * FROM sync_records WHERE entity_type = :entityType AND entity_key = :entityKey")
    suspend fun getRecord(entityType: String, entityKey: String): SyncRecordEntity?

    @Query("SELECT * FROM sync_records WHERE entity_type = :entityType")
    suspend fun getRecordsByType(entityType: String): List<SyncRecordEntity>

    @Query("SELECT * FROM sync_records WHERE bucket = :bucket")
    suspend fun getRecordsByBucket(bucket: String): List<SyncRecordEntity>

    @Query("SELECT * FROM sync_records WHERE parent_key = :parentKey")
    suspend fun getRecordsByParentKey(parentKey: String): List<SyncRecordEntity>

    @Query("SELECT * FROM sync_records WHERE group_key = :groupKey")
    suspend fun getRecordsByGroupKey(groupKey: String): List<SyncRecordEntity>

    @Query("SELECT * FROM sync_records")
    suspend fun getAllRecords(): List<SyncRecordEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertRecord(record: SyncRecordEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertRecords(records: List<SyncRecordEntity>)

    @Query("DELETE FROM sync_records")
    suspend fun clearAll()
}
