package fyi.morsel.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface SyncLocalStateDao {
    @Query("SELECT * FROM sync_local_state WHERE id = ${SyncLocalStateEntity.SINGLETON_ID}")
    suspend fun getState(): SyncLocalStateEntity?

    @Query("SELECT * FROM sync_local_state WHERE id = ${SyncLocalStateEntity.SINGLETON_ID}")
    fun observeState(): Flow<SyncLocalStateEntity?>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertState(state: SyncLocalStateEntity)

    @Query("DELETE FROM sync_local_state")
    suspend fun clear()
}
