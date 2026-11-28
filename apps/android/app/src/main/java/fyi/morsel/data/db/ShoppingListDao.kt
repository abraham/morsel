package fyi.morsel.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface ShoppingListDao {
    @Query("SELECT * FROM shopping_list_state WHERE id = 1")
    fun observeState(): Flow<ShoppingListStateEntity?>

    @Query("SELECT * FROM shopping_list_state WHERE id = 1")
    suspend fun getState(): ShoppingListStateEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertState(state: ShoppingListStateEntity)

    @Query("UPDATE shopping_list_state SET updated_at = :updatedAt WHERE id = 1")
    suspend fun updateStateUpdatedAt(updatedAt: Long): Int

    @Query("DELETE FROM shopping_list_state")
    suspend fun deleteState(): Int

    @Query("SELECT * FROM shopping_list_items ORDER BY is_checked ASC, category ASC, position ASC, id ASC")
    fun observeItems(): Flow<List<ShoppingListItemEntity>>

    @Query("SELECT * FROM shopping_list_items ORDER BY is_checked ASC, category ASC, position ASC, id ASC")
    suspend fun getItems(): List<ShoppingListItemEntity>

    @Query("SELECT * FROM shopping_list_items WHERE id = :itemId")
    suspend fun getItemById(itemId: Long): ShoppingListItemEntity?

    @Query("SELECT * FROM shopping_list_items WHERE normalized_name = :normalizedName LIMIT 1")
    suspend fun getItemByNormalizedName(normalizedName: String): ShoppingListItemEntity?

    @Query("SELECT COUNT(*) FROM shopping_list_items")
    suspend fun countItems(): Int

    @Query("SELECT COUNT(*) FROM shopping_list_items WHERE is_checked = 0")
    fun observeUncheckedCount(): Flow<Int>

    @Insert
    suspend fun insertItem(item: ShoppingListItemEntity): Long

    @Insert
    suspend fun insertItems(items: List<ShoppingListItemEntity>): List<Long>

    @Query("UPDATE shopping_list_items SET is_checked = :isChecked, updated_at = :updatedAt WHERE id = :itemId")
    suspend fun updateItemChecked(itemId: Long, isChecked: Boolean, updatedAt: Long): Int

    @Query("DELETE FROM shopping_list_items WHERE id = :itemId")
    suspend fun deleteItemById(itemId: Long): Int

    @Query("DELETE FROM shopping_list_items WHERE is_checked = 1")
    suspend fun deleteCheckedItems(): Int

    @Query("DELETE FROM shopping_list_items")
    suspend fun deleteAllItems(): Int
}
