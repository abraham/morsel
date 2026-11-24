package fyi.morsel.data.parser

import fyi.morsel.data.ItemType
import fyi.morsel.data.autocomplete.FoodCatalogItem
import fyi.morsel.data.shopping.ShoppingCategory

data class UnifiedIndexedAlias(val raw: String, val normalized: String, val tokens: List<String>)

data class UnifiedIndexedCatalogItem(
    val item: FoodCatalogItem,
    val normalizedName: String,
    val tokens: List<String>,
    val dedupKey: String,
    val indexedAliases: List<UnifiedIndexedAlias>
)

/**
 * Single immutable process-lifetime index over Morsel's bundled offline `food_catalog_v1.tsv`,
 * shared across Autocomplete, Meal Balance, Shopping List, Goals, and Meal Planning.
 */
class UnifiedFoodCatalogIndex(items: List<FoodCatalogItem>) {
    val indexedItems: List<UnifiedIndexedCatalogItem> = items.map { item ->
        UnifiedIndexedCatalogItem(
            item = item,
            normalizedName = TextNormalizer.normalize(item.name),
            tokens = TextNormalizer.tokens(item.name),
            dedupKey = TextNormalizer.dedupKey(item.name),
            indexedAliases = item.aliases.map { alias ->
                UnifiedIndexedAlias(
                    raw = alias,
                    normalized = TextNormalizer.normalize(alias),
                    tokens = TextNormalizer.tokens(alias)
                )
            }
        )
    }

    private val exactByNormalized: Map<String, List<FoodCatalogItem>>
    private val byDedupKey: Map<String, List<FoodCatalogItem>>

    init {
        val exactMap = HashMap<String, MutableList<FoodCatalogItem>>(items.size * 2)
        val dedupMap = HashMap<String, MutableList<FoodCatalogItem>>(items.size * 2)

        // Prefer ingredient entries, higher popularity tiers, and shorter canonical names on tie-breaks.
        val ordered = indexedItems.sortedWith(
            compareByDescending<UnifiedIndexedCatalogItem> { it.item.isIngredient }
                .thenByDescending { it.item.popularityTier }
                .thenBy { it.item.name.length }
        )

        for (entry in ordered) {
            if (entry.normalizedName.isNotEmpty()) {
                exactMap.getOrPut(entry.normalizedName) { ArrayList(2) }.add(entry.item)
            }
            if (entry.dedupKey.isNotEmpty()) {
                dedupMap.getOrPut(entry.dedupKey) { ArrayList(2) }.add(entry.item)
            }
            for (alias in entry.indexedAliases) {
                if (alias.normalized.isNotEmpty()) {
                    exactMap.getOrPut(alias.normalized) { ArrayList(2) }.add(entry.item)
                }
                val aliasDedup = TextNormalizer.dedupKey(alias.raw)
                if (aliasDedup.isNotEmpty()) {
                    dedupMap.getOrPut(aliasDedup) { ArrayList(2) }.add(entry.item)
                }
            }
        }

        exactByNormalized = exactMap
        byDedupKey = dedupMap
    }

    val isEmpty: Boolean
        get() = indexedItems.isEmpty()

    /**
     * O(1) lookup by exact normalized name/alias first, then plural-folded [dedupKey].
     * When [preferredType] is provided, matching [ItemType] entries win over cross-type entries.
     */
    fun lookupItem(normalized: String, dedupKey: String, preferredType: ItemType? = null): FoodCatalogItem? {
        val exact = exactByNormalized[normalized]
        if (!exact.isNullOrEmpty()) return selectBest(exact, preferredType)
        if (dedupKey.isEmpty()) return null
        val dedup = byDedupKey[dedupKey]
        if (!dedup.isNullOrEmpty()) return selectBest(dedup, preferredType)
        return null
    }

    /** Convenience lookup normalizing [rawName] and returning the best matching [FoodCatalogItem]. */
    fun lookupItem(rawName: String, preferredType: ItemType? = null): FoodCatalogItem? {
        val normalized = TextNormalizer.normalize(rawName)
        if (normalized.isEmpty()) return null
        return lookupItem(
            normalized = normalized,
            dedupKey = TextNormalizer.dedupKey(normalized),
            preferredType = preferredType
        )
    }

    /** Returns the catalog's grocery aisle for an exact or plural-folded match, or `null` if unknown. */
    fun lookupShoppingCategory(rawName: String, preferredType: ItemType? = null): ShoppingCategory? =
        lookupItem(rawName = rawName, preferredType = preferredType)?.shoppingCategory

    private fun selectBest(candidates: List<FoodCatalogItem>, preferredType: ItemType?): FoodCatalogItem {
        if (preferredType != null) {
            candidates.firstOrNull { it.type == preferredType && it.plateCategories.isNotEmpty() }?.let { return it }
            candidates.firstOrNull { it.type == preferredType }?.let { return it }
        }
        return candidates.firstOrNull { it.plateCategories.isNotEmpty() } ?: candidates.first()
    }

    companion object {
        val EMPTY = UnifiedFoodCatalogIndex(emptyList())
    }
}
