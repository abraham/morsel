package fyi.morsel.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface SignalEventDao {
    @Insert
    suspend fun insertEvent(event: SignalEventEntity): Long

    @Query(
        "SELECT * FROM signal_events " +
            "WHERE occurred_at >= :startMillis AND occurred_at <= :endMillis " +
            "ORDER BY occurred_at ASC, id ASC"
    )
    fun observeEventsBetween(startMillis: Long, endMillis: Long): Flow<List<SignalEventEntity>>

    @Query(
        "SELECT * FROM signal_events " +
            "WHERE occurred_at >= :startMillis AND occurred_at <= :endMillis " +
            "ORDER BY occurred_at ASC, id ASC"
    )
    suspend fun getEventsBetween(startMillis: Long, endMillis: Long): List<SignalEventEntity>

    @Query("SELECT COUNT(*) FROM signal_events")
    suspend fun countEvents(): Int

    @Query("DELETE FROM signal_events WHERE occurred_at < :cutoffMillis")
    suspend fun deleteOlderThan(cutoffMillis: Long): Int

    @Query(
        "DELETE FROM signal_events " +
            "WHERE id NOT IN (" +
            "SELECT id FROM signal_events ORDER BY occurred_at DESC, id DESC LIMIT :maxRows" +
            ")"
    )
    suspend fun deleteBeyondLimit(maxRows: Int): Int

    @Query("DELETE FROM signal_events")
    suspend fun deleteAll(): Int
}
