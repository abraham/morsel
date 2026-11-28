package fyi.morsel.data.shopping

import fyi.morsel.data.TransactionRunner
import fyi.morsel.data.db.ShoppingListDao
import fyi.morsel.data.db.ShoppingListItemEntity
import fyi.morsel.data.db.ShoppingListStateEntity
import fyi.morsel.data.parser.TextNormalizer
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.withContext

/**
 * Manages the single active, short-lived shopping list stored in SQLCipher-encrypted `morsel.db`.
 * Persists across app closes and reboots, merges updates non-destructively, and sweeps inactive
 * lists older than [ttl] (default 14 days).
 */
class ShoppingListRepository(
    private val shoppingListDao: ShoppingListDao,
    private val transactionRunner: TransactionRunner,
    private val clock: Clock = Clock.systemUTC(),
    private val ttl: Duration = SHOPPING_LIST_TTL,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) {
    fun observeShoppingList(): Flow<ShoppingListSnapshot> = combine(
        shoppingListDao.observeState(),
        shoppingListDao.observeItems()
    ) { state, items ->
        toSnapshot(state, items)
    }

    fun observeUncheckedCount(): Flow<Int> = shoppingListDao.observeUncheckedCount()

    suspend fun getShoppingList(): ShoppingListSnapshot = toSnapshot(
        state = shoppingListDao.getState(),
        items = shoppingListDao.getItems()
    )

    /**
     * Replaces generated items with [organized] inside one transaction while preserving checked
     * states on matching items and keeping user-added manual items.
     */
    suspend fun replaceFromOrganizedList(organized: OrganizedShoppingList): ShoppingListSnapshot {
        val nowMillis = clock.instant().toEpochMilli()
        return transactionRunner.runInTransaction {
            val existing = shoppingListDao.getItems()
            val previouslyCheckedKeys = existing
                .filter { it.isChecked }
                .map { TextNormalizer.dedupKey(it.normalizedName) }
                .toSet()

            val generatedKeys = organized.items.map { TextNormalizer.dedupKey(it.normalizedName) }.toSet()
            val retainedManual = existing.filter {
                it.isManual && TextNormalizer.dedupKey(it.normalizedName) !in generatedKeys
            }

            shoppingListDao.deleteAllItems()

            val nextPosByCategory = HashMap<ShoppingCategory, Int>()
            val newEntities = ArrayList<ShoppingListItemEntity>(organized.items.size + retainedManual.size)

            for (item in organized.items) {
                val pos = nextPosByCategory[item.category] ?: 0
                nextPosByCategory[item.category] = pos + 1
                newEntities += ShoppingListItemEntity(
                    name = item.name,
                    normalizedName = item.normalizedName,
                    category = item.category.name,
                    mealCount = item.mealCount.coerceAtLeast(1),
                    isChecked = TextNormalizer.dedupKey(item.normalizedName) in previouslyCheckedKeys,
                    isManual = false,
                    position = pos,
                    createdAt = nowMillis,
                    updatedAt = nowMillis
                )
            }

            for (manual in retainedManual) {
                val category = parseCategory(manual.category)
                val pos = nextPosByCategory[category] ?: 0
                nextPosByCategory[category] = pos + 1
                newEntities += manual.copy(
                    id = 0,
                    position = pos,
                    updatedAt = nowMillis
                )
            }

            if (newEntities.isEmpty()) {
                shoppingListDao.deleteState()
                ShoppingListSnapshot()
            } else {
                shoppingListDao.insertItems(newEntities)
                val state = ShoppingListStateEntity(
                    sourcePlanFingerprint = organized.sourcePlanFingerprint,
                    sourceMealCount = organized.sourceMealCount,
                    sourceStartDate = organized.sourceStartDate?.toString(),
                    sourceEndDate = organized.sourceEndDate?.toString(),
                    organizerMode = organized.organizerMode.name,
                    generatedAt = nowMillis,
                    updatedAt = nowMillis
                )
                shoppingListDao.upsertState(state)
                toSnapshot(state, shoppingListDao.getItems())
            }
        }
    }

    suspend fun setItemChecked(itemId: Long, isChecked: Boolean): Boolean {
        val nowMillis = clock.instant().toEpochMilli()
        return transactionRunner.runInTransaction {
            val updated = shoppingListDao.updateItemChecked(itemId, isChecked, nowMillis)
            if (updated > 0) {
                shoppingListDao.updateStateUpdatedAt(nowMillis)
            }
            updated > 0
        }
    }

    /**
     * Adds a user-entered manual item. If a matching normalized item already exists, returns its ID
     * (and unchecks it if it was previously checked) rather than creating a duplicate.
     */
    suspend fun addManualItem(rawName: String, catalogCategoryLookup: (String) -> ShoppingCategory? = { null }): Long {
        val normalized = ShoppingListOrganizer.normalizeName(rawName)
        require(normalized.isNotEmpty()) { "Shopping list item name must not be blank" }
        val display = ShoppingListOrganizer.displayName(rawName)
        val category = ShoppingListOrganizer.categorize(display, catalogCategoryLookup = catalogCategoryLookup)
        val nowMillis = clock.instant().toEpochMilli()

        return transactionRunner.runInTransaction {
            val dedupKey = TextNormalizer.dedupKey(normalized)
            val existing = shoppingListDao.getItemByNormalizedName(normalized)
                ?: shoppingListDao.getItems().firstOrNull { TextNormalizer.dedupKey(it.normalizedName) == dedupKey }
            if (existing != null) {
                if (existing.isChecked) {
                    shoppingListDao.updateItemChecked(existing.id, isChecked = false, updatedAt = nowMillis)
                }
                ensureStateExistsLocked(nowMillis)
                return@runInTransaction existing.id
            }

            val nextPosition = shoppingListDao.getItems()
                .filter { it.category == category.name }
                .maxOfOrNull { it.position + 1 }
                ?: 0

            val insertedId = shoppingListDao.insertItem(
                ShoppingListItemEntity(
                    name = display,
                    normalizedName = normalized,
                    category = category.name,
                    mealCount = 0,
                    isChecked = false,
                    isManual = true,
                    position = nextPosition,
                    createdAt = nowMillis,
                    updatedAt = nowMillis
                )
            )
            ensureStateExistsLocked(nowMillis)
            insertedId
        }
    }

    suspend fun deleteItem(itemId: Long): ShoppingListItem? {
        val nowMillis = clock.instant().toEpochMilli()
        return transactionRunner.runInTransaction {
            val existing = shoppingListDao.getItemById(itemId) ?: return@runInTransaction null
            shoppingListDao.deleteItemById(itemId)
            if (shoppingListDao.countItems() == 0) {
                shoppingListDao.deleteState()
            } else {
                shoppingListDao.updateStateUpdatedAt(nowMillis)
            }
            existing.toDomain()
        }
    }

    suspend fun restoreItem(item: ShoppingListItem): Long {
        val nowMillis = clock.instant().toEpochMilli()
        return transactionRunner.runInTransaction {
            val restoredId = shoppingListDao.insertItem(
                ShoppingListItemEntity(
                    name = item.name,
                    normalizedName = item.normalizedName,
                    category = item.category.name,
                    mealCount = item.mealCount,
                    isChecked = item.isChecked,
                    isManual = item.isManual,
                    position = item.position,
                    createdAt = item.createdAt.toEpochMilli(),
                    updatedAt = nowMillis
                )
            )
            ensureStateExistsLocked(nowMillis)
            restoredId
        }
    }

    suspend fun clearCheckedItems(): List<ShoppingListItem> {
        val nowMillis = clock.instant().toEpochMilli()
        return transactionRunner.runInTransaction {
            val checked = shoppingListDao.getItems().filter { it.isChecked }.map { it.toDomain() }
            if (checked.isEmpty()) return@runInTransaction emptyList()
            shoppingListDao.deleteCheckedItems()
            if (shoppingListDao.countItems() == 0) {
                shoppingListDao.deleteState()
            } else {
                shoppingListDao.updateStateUpdatedAt(nowMillis)
            }
            checked
        }
    }

    suspend fun restoreItems(items: List<ShoppingListItem>) {
        if (items.isEmpty()) return
        val nowMillis = clock.instant().toEpochMilli()
        transactionRunner.runInTransaction {
            val existingKeys = shoppingListDao.getItems().map { it.normalizedName }.toSet()
            val toInsert = items
                .filter { it.normalizedName !in existingKeys }
                .map { item ->
                    ShoppingListItemEntity(
                        name = item.name,
                        normalizedName = item.normalizedName,
                        category = item.category.name,
                        mealCount = item.mealCount,
                        isChecked = item.isChecked,
                        isManual = item.isManual,
                        position = item.position,
                        createdAt = item.createdAt.toEpochMilli(),
                        updatedAt = nowMillis
                    )
                }
            if (toInsert.isNotEmpty()) {
                shoppingListDao.insertItems(toInsert)
                ensureStateExistsLocked(nowMillis)
            }
        }
    }

    suspend fun clearAll() {
        transactionRunner.runInTransaction {
            shoppingListDao.deleteAllItems()
            shoppingListDao.deleteState()
        }
    }

    /**
     * Sweeps the active shopping list if it has been inactive for at least [ttl] (default 14 days),
     * or if orphaned items exist without a state row. Runs off the main thread on [ioDispatcher].
     * Returns `true` if rows were wiped.
     */
    suspend fun sweepExpiredList(): Boolean = withContext(ioDispatcher) {
        val cutoffMillis = clock.instant().minus(ttl).toEpochMilli()
        transactionRunner.runInTransaction {
            val state = shoppingListDao.getState()
            when {
                state != null && state.updatedAt <= cutoffMillis -> {
                    shoppingListDao.deleteAllItems()
                    shoppingListDao.deleteState()
                    true
                }

                state == null && shoppingListDao.countItems() > 0 -> {
                    shoppingListDao.deleteAllItems()
                    true
                }

                else -> false
            }
        }
    }

    private suspend fun ensureStateExistsLocked(nowMillis: Long) {
        val updated = shoppingListDao.updateStateUpdatedAt(nowMillis)
        if (updated == 0) {
            shoppingListDao.upsertState(
                ShoppingListStateEntity(
                    sourcePlanFingerprint = null,
                    sourceMealCount = 0,
                    sourceStartDate = null,
                    sourceEndDate = null,
                    organizerMode = ShoppingListOrganizerMode.DETERMINISTIC.name,
                    generatedAt = nowMillis,
                    updatedAt = nowMillis
                )
            )
        }
    }

    private fun toSnapshot(state: ShoppingListStateEntity?, items: List<ShoppingListItemEntity>): ShoppingListSnapshot {
        val domainItems = items
            .map { it.toDomain() }
            .sortedWith(
                compareBy<ShoppingListItem> { it.isChecked }
                    .thenBy { it.category.ordinal }
                    .thenBy { it.position }
                    .thenBy { it.id }
            )
        return ShoppingListSnapshot(
            metadata = state?.toDomain(),
            items = domainItems
        )
    }

    companion object {
        val SHOPPING_LIST_TTL: Duration = Duration.ofDays(14)
    }
}

private fun ShoppingListStateEntity.toDomain(): ShoppingListMetadata = ShoppingListMetadata(
    sourcePlanFingerprint = sourcePlanFingerprint,
    sourceMealCount = sourceMealCount,
    sourceStartDate = sourceStartDate?.let(::parseLocalDateOrNull),
    sourceEndDate = sourceEndDate?.let(::parseLocalDateOrNull),
    organizerMode = ShoppingListOrganizerMode.entries.firstOrNull { it.name == organizerMode }
        ?: ShoppingListOrganizerMode.DETERMINISTIC,
    generatedAt = Instant.ofEpochMilli(generatedAt),
    updatedAt = Instant.ofEpochMilli(updatedAt)
)

private fun ShoppingListItemEntity.toDomain(): ShoppingListItem = ShoppingListItem(
    id = id,
    name = name,
    normalizedName = normalizedName,
    category = parseCategory(category),
    mealCount = mealCount,
    isChecked = isChecked,
    isManual = isManual,
    position = position,
    createdAt = Instant.ofEpochMilli(createdAt),
    updatedAt = Instant.ofEpochMilli(updatedAt)
)

private fun parseCategory(raw: String): ShoppingCategory =
    ShoppingCategory.entries.firstOrNull { it.name == raw } ?: ShoppingCategory.OTHER

private fun parseLocalDateOrNull(raw: String): LocalDate? = try {
    LocalDate.parse(raw)
} catch (_: Exception) {
    null
}
