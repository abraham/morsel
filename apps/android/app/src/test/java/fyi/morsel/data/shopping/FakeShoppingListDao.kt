package fyi.morsel.data.shopping

import fyi.morsel.data.db.ShoppingListDao
import fyi.morsel.data.db.ShoppingListItemEntity
import fyi.morsel.data.db.ShoppingListStateEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map

class FakeShoppingListDao : ShoppingListDao {
    private var nextId = 1L
    internal var stateRow: ShoppingListStateEntity? = null
    internal val rows = LinkedHashMap<Long, ShoppingListItemEntity>()
    private val version = MutableStateFlow(0)

    override fun observeState(): Flow<ShoppingListStateEntity?> = version.map { stateRow }

    override suspend fun getState(): ShoppingListStateEntity? = stateRow

    override suspend fun upsertState(state: ShoppingListStateEntity) {
        stateRow = state
        notifyChanged()
    }

    override suspend fun updateStateUpdatedAt(updatedAt: Long): Int {
        val current = stateRow ?: return 0
        stateRow = current.copy(updatedAt = updatedAt)
        notifyChanged()
        return 1
    }

    override suspend fun deleteState(): Int {
        if (stateRow == null) return 0
        stateRow = null
        notifyChanged()
        return 1
    }

    override fun observeItems(): Flow<List<ShoppingListItemEntity>> = version.map { snapshotItems() }

    override suspend fun getItems(): List<ShoppingListItemEntity> = snapshotItems()

    override suspend fun getItemById(itemId: Long): ShoppingListItemEntity? = rows[itemId]

    override suspend fun getItemByNormalizedName(normalizedName: String): ShoppingListItemEntity? =
        rows.values.firstOrNull { it.normalizedName == normalizedName }

    override suspend fun countItems(): Int = rows.size

    override fun observeUncheckedCount(): Flow<Int> = version.map { rows.values.count { !it.isChecked } }

    override suspend fun insertItem(item: ShoppingListItemEntity): Long {
        val assignedId = if (item.id > 0L) item.id else nextId++
        if (assignedId >= nextId) nextId = assignedId + 1
        rows[assignedId] = item.copy(id = assignedId)
        notifyChanged()
        return assignedId
    }

    override suspend fun insertItems(items: List<ShoppingListItemEntity>): List<Long> {
        val ids = items.map { item ->
            val assignedId = if (item.id > 0L) item.id else nextId++
            if (assignedId >= nextId) nextId = assignedId + 1
            rows[assignedId] = item.copy(id = assignedId)
            assignedId
        }
        if (ids.isNotEmpty()) notifyChanged()
        return ids
    }

    override suspend fun updateItemChecked(itemId: Long, isChecked: Boolean, updatedAt: Long): Int {
        val existing = rows[itemId] ?: return 0
        rows[itemId] = existing.copy(isChecked = isChecked, updatedAt = updatedAt)
        notifyChanged()
        return 1
    }

    override suspend fun deleteItemById(itemId: Long): Int {
        val removed = rows.remove(itemId) ?: return 0
        notifyChanged()
        return 1
    }

    override suspend fun deleteCheckedItems(): Int {
        val checkedIds = rows.values.filter { it.isChecked }.map { it.id }
        checkedIds.forEach(rows::remove)
        if (checkedIds.isNotEmpty()) notifyChanged()
        return checkedIds.size
    }

    override suspend fun deleteAllItems(): Int {
        val removed = rows.size
        rows.clear()
        if (removed > 0) notifyChanged()
        return removed
    }

    private fun snapshotItems(): List<ShoppingListItemEntity> = rows.values.sortedWith(
        compareBy<ShoppingListItemEntity> { it.isChecked }
            .thenBy { it.category }
            .thenBy { it.position }
            .thenBy { it.id }
    )

    private fun notifyChanged() {
        version.value += 1
    }
}
