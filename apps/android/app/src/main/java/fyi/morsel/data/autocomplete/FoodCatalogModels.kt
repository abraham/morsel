package fyi.morsel.data.autocomplete

import fyi.morsel.data.EntrySlot
import fyi.morsel.data.ItemType
import fyi.morsel.data.Preparation
import fyi.morsel.data.balance.PlateCategory
import fyi.morsel.data.shopping.ShoppingCategory
import java.time.Instant
import kotlinx.coroutines.CancellationException

/**
 * A single static entry in Morsel's bundled offline food & drink catalog.
 * Contains names, aliases, and organization metadata only — never calories, macros, or nutrition data.
 */
data class FoodCatalogItem(
    val id: String,
    val name: String,
    val type: ItemType,
    val aliases: List<String> = emptyList(),
    val shoppingCategory: ShoppingCategory,
    val typicalSlots: Set<EntrySlot> = emptySet(),
    val isIngredient: Boolean = false,
    val popularityTier: Int = 2,
    val plateCategories: List<PlateCategory> = emptyList()
)

/**
 * Aggregated personal food/drink phrase projected from encrypted `morsel.db` (`items` and
 * `planned_entry_items`). Lives only in memory during autocomplete ranking.
 */
data class PersonalFoodItem(
    val description: String,
    val type: ItemType,
    val useCount: Int,
    val lastUsedAt: Instant,
    val preferredSlot: EntrySlot? = null
)

enum class FoodAutocompleteSource {
    PERSONAL,
    CATALOG
}

enum class FoodAutocompleteSurface {
    ITEM_EDITOR,
    MEAL_PLAN,
    SHOPPING_LIST,
    GOAL_KEYWORD
}

/**
 * Contextual parameters used to filter, boost, and bound autocomplete suggestions for a surface.
 */
data class FoodAutocompleteQueryContext(
    val itemType: ItemType? = null,
    val slot: EntrySlot? = null,
    val surface: FoodAutocompleteSurface = FoodAutocompleteSurface.ITEM_EDITOR,
    val limit: Int = DEFAULT_LIMIT,
    val includeCatalog: Boolean = true
) {
    companion object {
        const val DEFAULT_LIMIT = 5
        const val DEFAULT_EMPTY_RECENTS_LIMIT = 6
    }
}

/**
 * One autocomplete suggestion ready to display and insert into an input field.
 */
data class FoodAutocompleteSuggestion(
    val displayText: String,
    val insertText: String,
    val matchedAlias: String? = null,
    val supportingText: String? = null,
    val type: ItemType,
    val source: FoodAutocompleteSource,
    val shoppingCategory: ShoppingCategory? = null,
    val isFavorite: Boolean = false,
    val defaultSlot: EntrySlot? = null,
    val defaultPreparation: Preparation? = null
)

/**
 * Abstraction over the read-only bundled food catalog so v1's in-memory asset loader can later
 * swap to a prebuilt read-only SQLite FTS5 store without changing the engine, repository, or UI.
 */
interface FoodCatalogSource {
    suspend fun loadCatalog(): List<FoodCatalogItem>
}

/**
 * Loads the catalog safely, rethrowing [CancellationException] while degrading gracefully to an
 * empty list on read or parse errors so food logging is never blocked.
 */
suspend fun FoodCatalogSource.loadCatalogOrEmpty(): List<FoodCatalogItem> = try {
    loadCatalog()
} catch (e: CancellationException) {
    throw e
} catch (_: Exception) {
    emptyList()
}
