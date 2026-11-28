package fyi.morsel.data.balance

import fyi.morsel.data.db.ItemPlateOverrideEntity
import fyi.morsel.data.db.MealBalanceDao
import fyi.morsel.data.db.PhrasePlateOverrideEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map

class FakeMealBalanceDao : MealBalanceDao {
    private var nextId = 1L
    private val itemOverrides = MutableStateFlow<List<ItemPlateOverrideEntity>>(emptyList())
    private val phraseOverrides = MutableStateFlow<List<PhrasePlateOverrideEntity>>(emptyList())

    override fun observeItemOverrides(): Flow<List<ItemPlateOverrideEntity>> = itemOverrides

    override suspend fun getAllItemOverrides(): List<ItemPlateOverrideEntity> = itemOverrides.value

    override fun observePhraseOverrides(): Flow<List<PhrasePlateOverrideEntity>> = phraseOverrides.map { list ->
        list.sortedWith(
            compareByDescending<PhrasePlateOverrideEntity> { it.updatedAt }
                .thenBy { it.normalizedPhrase }
        )
    }

    override suspend fun getAllPhraseOverrides(): List<PhrasePlateOverrideEntity> = phraseOverrides.value.sortedWith(
        compareByDescending<PhrasePlateOverrideEntity> { it.updatedAt }
            .thenBy { it.normalizedPhrase }
    )

    override suspend fun getItemOverrideByItemId(itemId: Long): ItemPlateOverrideEntity? =
        itemOverrides.value.firstOrNull { it.itemId == itemId }

    override suspend fun getItemOverrideByPlannedItemId(plannedItemId: Long): ItemPlateOverrideEntity? =
        itemOverrides.value.firstOrNull { it.plannedItemId == plannedItemId }

    override suspend fun upsertItemOverride(entity: ItemPlateOverrideEntity): Long {
        val assignedId = if (entity.id != 0L) entity.id else nextId++
        val stored = entity.copy(id = assignedId)
        itemOverrides.value = itemOverrides.value
            .filterNot {
                it.id == assignedId ||
                    (stored.itemId != null && it.itemId == stored.itemId) ||
                    (stored.plannedItemId != null && it.plannedItemId == stored.plannedItemId)
            } + stored
        return assignedId
    }

    override suspend fun deleteItemOverrideByItemId(itemId: Long): Int {
        val before = itemOverrides.value.size
        itemOverrides.value = itemOverrides.value.filterNot { it.itemId == itemId }
        return before - itemOverrides.value.size
    }

    override suspend fun deleteItemOverrideByPlannedItemId(plannedItemId: Long): Int {
        val before = itemOverrides.value.size
        itemOverrides.value = itemOverrides.value.filterNot { it.plannedItemId == plannedItemId }
        return before - itemOverrides.value.size
    }

    override suspend fun deleteAllItemOverrides() {
        itemOverrides.value = emptyList()
    }

    override suspend fun upsertPhraseOverride(entity: PhrasePlateOverrideEntity) {
        phraseOverrides.value = phraseOverrides.value
            .filterNot { it.normalizedPhrase == entity.normalizedPhrase } + entity
    }

    override suspend fun deletePhraseOverride(normalizedPhrase: String): Int {
        val before = phraseOverrides.value.size
        phraseOverrides.value = phraseOverrides.value.filterNot { it.normalizedPhrase == normalizedPhrase }
        return before - phraseOverrides.value.size
    }

    override suspend fun deleteAllPhraseOverrides() {
        phraseOverrides.value = emptyList()
    }
}
