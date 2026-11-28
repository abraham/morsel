package fyi.morsel.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface PlannedEntryDao {
    @Transaction
    @Query("SELECT * FROM planned_entries ORDER BY planned_date DESC, created_at ASC, id ASC")
    fun observeAllPlannedEntries(): Flow<List<PlannedEntryWithItems>>

    @Transaction
    @Query("SELECT * FROM planned_entries ORDER BY planned_date DESC, created_at ASC, id ASC")
    suspend fun getAllPlannedEntries(): List<PlannedEntryWithItems>

    @Transaction
    @Query(
        "SELECT * FROM planned_entries " +
            "WHERE status = 'PLANNED' AND planned_date >= :minDateIso " +
            "ORDER BY planned_date DESC, created_at ASC, id ASC"
    )
    fun observeVisiblePlannedEntries(minDateIso: String): Flow<List<PlannedEntryWithItems>>

    @Transaction
    @Query(
        "SELECT * FROM planned_entries " +
            "WHERE planned_date >= :startDateIso AND planned_date <= :endDateIso " +
            "ORDER BY planned_date ASC, created_at ASC, id ASC"
    )
    fun observePlannedEntriesInDateRange(startDateIso: String, endDateIso: String): Flow<List<PlannedEntryWithItems>>

    @Transaction
    @Query(
        "SELECT * FROM planned_entries " +
            "WHERE planned_date >= :startDateIso AND planned_date <= :endDateIso " +
            "ORDER BY planned_date ASC, created_at ASC, id ASC"
    )
    suspend fun getPlannedEntriesInDateRange(startDateIso: String, endDateIso: String): List<PlannedEntryWithItems>

    @Transaction
    @Query("SELECT * FROM planned_entries WHERE id = :plannedEntryId")
    fun observePlannedEntry(plannedEntryId: Long): Flow<PlannedEntryWithItems?>

    @Transaction
    @Query("SELECT * FROM planned_entries WHERE id = :plannedEntryId")
    suspend fun getPlannedEntry(plannedEntryId: Long): PlannedEntryWithItems?

    @Transaction
    @Query("SELECT * FROM planned_entries WHERE uuid = :uuid LIMIT 1")
    suspend fun getPlannedEntryByUuid(uuid: String): PlannedEntryWithItems?

    @Query("SELECT * FROM planned_entry_items WHERE id = :itemId LIMIT 1")
    suspend fun getPlannedEntryItemById(itemId: Long): PlannedEntryItemEntity?

    @Query("SELECT * FROM planned_entry_items WHERE uuid = :uuid LIMIT 1")
    suspend fun getPlannedEntryItemByUuid(uuid: String): PlannedEntryItemEntity?

    @Transaction
    @Query("SELECT * FROM planned_entries WHERE batch_id = :batchId ORDER BY planned_date ASC, id ASC")
    suspend fun getPlannedEntriesByBatchId(batchId: String): List<PlannedEntryWithItems>

    @Transaction
    @Query(
        "SELECT * FROM planned_entries " +
            "WHERE planned_date = :plannedDateIso AND slot = :slot AND status = 'PLANNED' " +
            "ORDER BY created_at ASC, id ASC"
    )
    suspend fun getPlannedForDateAndSlot(plannedDateIso: String, slot: String): List<PlannedEntryWithItems>

    @Transaction
    @Query("SELECT * FROM planned_entries WHERE logged_entry_id = :loggedEntryId LIMIT 1")
    suspend fun getPlannedEntryByLoggedEntryId(loggedEntryId: Long): PlannedEntryWithItems?

    @Query("SELECT EXISTS(SELECT 1 FROM planned_entries)")
    suspend fun hasAnyPlannedEntries(): Boolean

    @Insert
    suspend fun insertPlannedEntry(entry: PlannedEntryEntity): Long

    @Update
    suspend fun updatePlannedEntry(entry: PlannedEntryEntity): Int

    @Query("DELETE FROM planned_entries WHERE id = :plannedEntryId")
    suspend fun deletePlannedEntryById(plannedEntryId: Long): Int

    @Query("DELETE FROM planned_entries WHERE batch_id = :batchId")
    suspend fun deletePlannedEntriesByBatchId(batchId: String): Int

    @Query("DELETE FROM planned_entries WHERE planned_date = :plannedDateIso AND slot = :slot AND status = 'PLANNED'")
    suspend fun deletePlannedForDateAndSlot(plannedDateIso: String, slot: String): Int

    @Query("DELETE FROM planned_entries WHERE planned_date = :plannedDateIso AND slot = :slot")
    suspend fun deleteAllForDateAndSlot(plannedDateIso: String, slot: String): Int

    @Query(
        "DELETE FROM planned_entries " +
            "WHERE planned_date = :plannedDateIso AND slot = :slot AND status = 'PLANNED' AND id != :excludeId"
    )
    suspend fun deleteOtherPlannedForDateAndSlot(plannedDateIso: String, slot: String, excludeId: Long): Int

    @Query("DELETE FROM planned_entries WHERE planned_date = :plannedDateIso AND slot = :slot AND id != :excludeId")
    suspend fun deleteOtherForDateAndSlot(plannedDateIso: String, slot: String, excludeId: Long): Int

    @Query(
        "DELETE FROM planned_entries " +
            "WHERE planned_date >= :startDateIso AND planned_date <= :endDateIso AND status = 'PLANNED'"
    )
    suspend fun deletePlannedInDateRange(startDateIso: String, endDateIso: String): Int

    @Insert
    suspend fun insertPlannedEntryItems(items: List<PlannedEntryItemEntity>)

    @Update
    suspend fun updatePlannedEntryItem(item: PlannedEntryItemEntity): Int

    @Query("DELETE FROM planned_entry_items WHERE id = :itemId")
    suspend fun deletePlannedEntryItemById(itemId: Long): Int

    @Query("DELETE FROM planned_entry_items WHERE planned_entry_id = :plannedEntryId")
    suspend fun deleteItemsForPlannedEntry(plannedEntryId: Long)

    @Query("DELETE FROM planned_entries")
    suspend fun deleteAllPlannedEntries()

    @Query(
        "SELECT i.description AS description, i.type AS type, e.slot AS slot, " +
            "e.consumed_at AS timestamp_millis, i.id AS row_id " +
            "FROM items i " +
            "INNER JOIN entries e ON i.entry_id = e.id " +
            "UNION ALL " +
            "SELECT pi.description AS description, pi.type AS type, pe.slot AS slot, " +
            "pe.updated_at AS timestamp_millis, pi.id AS row_id " +
            "FROM planned_entry_items pi " +
            "INNER JOIN planned_entries pe ON pi.planned_entry_id = pe.id " +
            "ORDER BY timestamp_millis DESC, row_id DESC"
    )
    suspend fun getRecentItemCandidates(): List<RecentItemCandidateRow>
}
