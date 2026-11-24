package fyi.morsel.data.parser

import fyi.morsel.data.ItemType
import fyi.morsel.data.autocomplete.EmptyPersonalFoodHistorySource
import fyi.morsel.data.autocomplete.FoodAutocompleteQueryContext
import fyi.morsel.data.autocomplete.FoodAutocompleteRepository
import fyi.morsel.data.autocomplete.FoodCatalogItem
import fyi.morsel.data.autocomplete.FoodCatalogSource
import fyi.morsel.data.balance.MealBalanceEngine
import fyi.morsel.data.balance.ParseSource
import fyi.morsel.data.balance.PlateCategory
import fyi.morsel.data.shopping.ShoppingCategory
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class UnifiedFoodCatalogIndexTest {
    @Test
    fun index_resolvesByExactNormalizedAliasAndPluralDedupKeyInOnePass() {
        val index = UnifiedFoodCatalogIndex(
            listOf(
                FoodCatalogItem(
                    id = "frozen_blueberries",
                    name = "Frozen blueberries",
                    type = ItemType.FOOD,
                    aliases = listOf("wild blueberries"),
                    shoppingCategory = ShoppingCategory.FROZEN,
                    isIngredient = true,
                    popularityTier = 3,
                    plateCategories = listOf(PlateCategory.FRUITS)
                ),
                FoodCatalogItem(
                    id = "orange_juice",
                    name = "Orange juice",
                    type = ItemType.DRINK,
                    aliases = listOf("OJ"),
                    shoppingCategory = ShoppingCategory.BEVERAGES,
                    isIngredient = true,
                    popularityTier = 3,
                    plateCategories = listOf(PlateCategory.FRUIT_JUICE)
                )
            )
        )

        val singularLookup = index.lookupItem("frozen blueberry", ItemType.FOOD)
        assertEquals("frozen_blueberries", singularLookup?.id)
        assertEquals(ShoppingCategory.FROZEN, index.lookupShoppingCategory("frozen blueberry"))
        assertEquals(listOf(PlateCategory.FRUITS), singularLookup?.plateCategories)

        val aliasLookup = index.lookupItem("oj", ItemType.DRINK)
        assertEquals("orange_juice", aliasLookup?.id)
        assertEquals(ShoppingCategory.BEVERAGES, index.lookupShoppingCategory("OJ"))
        assertNull(index.lookupItem("nonexistent food"))
    }

    @Test
    fun registry_loadsCatalogOnceCachesSafelyAndRethrowsCancellation() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        var loadCalls = 0
        val sample = FoodCatalogItem(
            id = "quinoa",
            name = "Quinoa",
            type = ItemType.FOOD,
            shoppingCategory = ShoppingCategory.BAKERY_AND_GRAINS,
            plateCategories = listOf(PlateCategory.WHOLE_GRAINS)
        )
        val registry = FoodCatalogRegistry(
            catalogSource = object : FoodCatalogSource {
                override suspend fun loadCatalog(): List<FoodCatalogItem> {
                    loadCalls += 1
                    return listOf(sample)
                }
            },
            computationDispatcher = dispatcher
        )
        assertTrue(registry.index.value.isEmpty)

        registry.warmUp()
        registry.warmUp()
        assertEquals(1, loadCalls)
        assertEquals("quinoa", registry.index.value.lookupItem("quinoa")?.id)

        // IO error degrades gracefully to empty index.
        val failingRegistry = FoodCatalogRegistry(
            catalogSource = object : FoodCatalogSource {
                override suspend fun loadCatalog(): List<FoodCatalogItem> = throw IOException("corrupt")
            },
            computationDispatcher = dispatcher
        )
        assertTrue(failingRegistry.warmUp().isEmpty)
    }

    @Test
    fun registry_rethrowsCancellationException() {
        val cancellingRegistry = FoodCatalogRegistry(
            catalogSource = object : FoodCatalogSource {
                override suspend fun loadCatalog(): List<FoodCatalogItem> = throw CancellationException("cancelled")
            }
        )
        assertThrows(CancellationException::class.java) {
            runTest { cancellingRegistry.warmUp() }
        }
    }

    @Test
    fun autocompleteRepositoryAndMealBalanceEngine_shareSingleCatalogLoadViaRegistry() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        var loadCalls = 0
        val sample = FoodCatalogItem(
            id = "aloo_gobi",
            name = "Aloo gobi",
            type = ItemType.FOOD,
            shoppingCategory = ShoppingCategory.PRODUCE,
            plateCategories = listOf(PlateCategory.POTATOES, PlateCategory.VEGETABLES)
        )
        val registry = FoodCatalogRegistry(
            catalogSource = object : FoodCatalogSource {
                override suspend fun loadCatalog(): List<FoodCatalogItem> {
                    loadCalls += 1
                    return listOf(sample)
                }
            },
            computationDispatcher = dispatcher
        )
        val autocompleteRepo = FoodAutocompleteRepository(
            personalHistorySource = EmptyPersonalFoodHistorySource,
            catalogRegistry = registry,
            computationDispatcher = dispatcher
        )
        val balanceEngine = MealBalanceEngine(catalogRegistry = registry)

        autocompleteRepo.warmUp()
        balanceEngine.warmUp()
        assertEquals(1, loadCalls)

        val suggestions = autocompleteRepo.suggest("aloo", FoodAutocompleteQueryContext(itemType = ItemType.FOOD))
        assertEquals(listOf("Aloo gobi"), suggestions.map { it.displayText })

        val parsed = balanceEngine.parser.value.parseItem("Aloo gobi", ItemType.FOOD)
        assertEquals(ParseSource.CATALOG_MATCH, parsed.spans.single().source)
        assertEquals(listOf(PlateCategory.POTATOES, PlateCategory.VEGETABLES), parsed.spans.single().categories)
    }
}
