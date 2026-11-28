package fyi.morsel.data.db

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

data class FoodHistoryRow(
    @ColumnInfo(name = "description")
    val description: String,
    @ColumnInfo(name = "type")
    val type: String,
    @ColumnInfo(name = "use_count")
    val useCount: Int,
    @ColumnInfo(name = "last_used_at")
    val lastUsedAt: Long,
    @ColumnInfo(name = "preferred_slot")
    val preferredSlot: String?
)

data class LoggedFoodItemRow(
    @ColumnInfo(name = "description")
    val description: String,
    @ColumnInfo(name = "consumed_at")
    val consumedAt: Long,
    @ColumnInfo(name = "slot")
    val slot: String?
)

/**
 * Read-only projection over encrypted `items` and `planned_entry_items` powering personal
 * autocomplete history and the Meals page with zero duplicated storage tables.
 */
@Dao
interface FoodHistoryDao {
    @Query(
        """
        SELECT i.description AS description,
               e.consumed_at AS consumed_at,
               e.slot AS slot
        FROM items i
        INNER JOIN entries e ON i.entry_id = e.id
        WHERE i.type = 'FOOD' AND TRIM(i.description) != ''
        ORDER BY e.consumed_at DESC, i.id DESC
        """
    )
    fun observeLoggedFoodItemsForFrequency(): Flow<List<LoggedFoodItemRow>>

    @Query(
        """
        SELECT i.description AS description,
               i.type AS type,
               COUNT(*) AS use_count,
               MAX(e.consumed_at) AS last_used_at,
               e.slot AS preferred_slot
        FROM items i
        INNER JOIN entries e ON i.entry_id = e.id
        WHERE TRIM(i.description) != ''
        GROUP BY LOWER(TRIM(i.description)), i.type
        ORDER BY last_used_at DESC
        LIMIT :limit
        """
    )
    fun observeLoggedFoodHistory(limit: Int = DEFAULT_LIMIT): Flow<List<FoodHistoryRow>>

    @Query(
        """
        SELECT pi.description AS description,
               pi.type AS type,
               COUNT(*) AS use_count,
               MAX(pe.updated_at) AS last_used_at,
               pe.slot AS preferred_slot
        FROM planned_entry_items pi
        INNER JOIN planned_entries pe ON pi.planned_entry_id = pe.id
        WHERE TRIM(pi.description) != ''
        GROUP BY LOWER(TRIM(pi.description)), pi.type
        ORDER BY last_used_at DESC
        LIMIT :limit
        """
    )
    fun observePlannedFoodHistory(limit: Int = DEFAULT_LIMIT): Flow<List<FoodHistoryRow>>

    companion object {
        const val DEFAULT_LIMIT = 500
    }
}
