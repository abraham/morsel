package fyi.morsel.data.autocomplete

import fyi.morsel.data.EntrySlot
import fyi.morsel.data.ItemType
import fyi.morsel.data.db.FoodHistoryDao
import fyi.morsel.data.db.FoodHistoryRow
import fyi.morsel.data.parser.TextNormalizer
import java.time.Instant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf

/**
 * Supplies personal food/drink autocomplete candidates projected live from encrypted storage.
 */
interface PersonalFoodHistorySource {
    fun observePersonalHistory(): Flow<List<PersonalFoodItem>>
}

object EmptyPersonalFoodHistorySource : PersonalFoodHistorySource {
    override fun observePersonalHistory(): Flow<List<PersonalFoodItem>> = flowOf(emptyList())
}

/**
 * Projects personal autocomplete history directly from encrypted `items` and `planned_entry_items`
 * in `morsel.db`. Fails closed to an empty list when encrypted storage is locked or unavailable.
 */
class RoomPersonalFoodHistorySource(
    private val foodHistoryDao: FoodHistoryDao,
    private val isStorageReady: () -> Boolean = { true },
    private val maxItems: Int = MAX_PERSONAL_HISTORY_ITEMS
) : PersonalFoodHistorySource {
    override fun observePersonalHistory(): Flow<List<PersonalFoodItem>> {
        if (!isStorageReady()) return flowOf(emptyList())
        return combine(
            foodHistoryDao.observeLoggedFoodHistory(maxItems),
            foodHistoryDao.observePlannedFoodHistory(maxItems)
        ) { logged, planned ->
            mergeFoodHistoryRows(logged, planned, maxItems)
        }.catch { e ->
            if (e is CancellationException) throw e
            emit(emptyList())
        }
    }

    companion object {
        const val MAX_PERSONAL_HISTORY_ITEMS = FoodHistoryDao.DEFAULT_LIMIT

        internal fun mergeFoodHistoryRows(
            logged: List<FoodHistoryRow>,
            planned: List<FoodHistoryRow>,
            maxItems: Int = MAX_PERSONAL_HISTORY_ITEMS
        ): List<PersonalFoodItem> {
            val merged = LinkedHashMap<Pair<String, ItemType>, PersonalFoodItem>()
            for (row in logged + planned) {
                val parsed = row.toPersonalFoodItem() ?: continue
                val key = TextNormalizer.normalize(parsed.description) to parsed.type
                if (key.first.isEmpty()) continue
                val existing = merged[key]
                merged[key] = if (existing == null) {
                    parsed
                } else {
                    val useNewAsPrimary = parsed.lastUsedAt.isAfter(existing.lastUsedAt)
                    PersonalFoodItem(
                        description = if (useNewAsPrimary) parsed.description else existing.description,
                        type = parsed.type,
                        useCount = existing.useCount + parsed.useCount,
                        lastUsedAt = if (useNewAsPrimary) parsed.lastUsedAt else existing.lastUsedAt,
                        preferredSlot = if (useNewAsPrimary) {
                            parsed.preferredSlot ?: existing.preferredSlot
                        } else {
                            existing.preferredSlot ?: parsed.preferredSlot
                        }
                    )
                }
            }
            return merged.values
                .sortedByDescending { it.lastUsedAt }
                .take(maxItems.coerceAtLeast(1))
        }

        private fun FoodHistoryRow.toPersonalFoodItem(): PersonalFoodItem? {
            val trimmed = description.trim()
            if (trimmed.isEmpty()) return null
            val itemType = runCatching { ItemType.valueOf(type) }.getOrNull() ?: return null
            val slot = preferredSlot?.let { runCatching { EntrySlot.valueOf(it) }.getOrNull() }
            return PersonalFoodItem(
                description = trimmed,
                type = itemType,
                useCount = useCount.coerceAtLeast(1),
                lastUsedAt = Instant.ofEpochMilli(lastUsedAt),
                preferredSlot = slot
            )
        }
    }
}
