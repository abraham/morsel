package fyi.morsel.data.balance

import fyi.morsel.data.ItemType
import java.util.concurrent.ConcurrentHashMap

/**
 * [MealBalanceParser] that remembers the items it has parsed with [delegate], so projecting a whole log
 * again only parses descriptions that are new or whose overrides changed.
 *
 * Results are held in memory only. Create a new instance when the catalog behind [delegate] changes.
 */
class CachingMealBalanceParser(val delegate: MealBalanceParser, private val maxItems: Int = DEFAULT_MAX_ITEMS) :
    MealBalanceParser() {
    private data class Key(val description: String, val itemType: ItemType, val itemOverride: ItemPlateOverride?)

    // Phrase overrides can affect any item, so each distinct set of them gets a cache of its own.
    private class Generation(
        val phraseOverrides: Map<String, List<PlateCategory>>,
        val items: ConcurrentHashMap<Key, ParsedItemBalance> = ConcurrentHashMap()
    )

    @Volatile
    private var generation = Generation(emptyMap())

    override fun parseItem(
        description: String,
        itemType: ItemType,
        itemId: Long?,
        overrides: MealBalanceOverrides
    ): ParsedItemBalance {
        val items = itemsFor(overrides.phraseOverrides)
        val key = Key(description, itemType, itemId?.let { overrides.itemOverrides[it] })
        val cached = items[key]
        if (cached != null) return if (cached.itemId == itemId) cached else cached.copy(itemId = itemId)

        val parsed = delegate.parseItem(description, itemType, itemId, overrides)
        if (items.size >= maxItems) items.clear()
        items[key] = parsed
        return parsed
    }

    private fun itemsFor(phraseOverrides: Map<String, List<PlateCategory>>): ConcurrentHashMap<Key, ParsedItemBalance> {
        val current = generation
        if (current.phraseOverrides === phraseOverrides) return current.items
        // Keep the newest equal instance so the next items take the identity check above.
        val next = if (current.phraseOverrides == phraseOverrides) {
            Generation(phraseOverrides, current.items)
        } else {
            Generation(phraseOverrides)
        }
        generation = next
        return next.items
    }

    private companion object {
        const val DEFAULT_MAX_ITEMS = 10_000
    }
}
