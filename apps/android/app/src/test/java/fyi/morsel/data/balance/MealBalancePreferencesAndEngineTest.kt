package fyi.morsel.data.balance

import fyi.morsel.data.ItemType
import fyi.morsel.data.autocomplete.FoodCatalogItem
import fyi.morsel.data.autocomplete.FoodCatalogSource
import fyi.morsel.data.shopping.ShoppingCategory
import java.io.IOException
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MealBalancePreferencesAndEngineTest {
    @Test
    fun preferencesStore_defaultsEnabledTogglesAndResetsOnClear() = runTest {
        val store = InMemoryMealBalancePreferencesStore()
        assertTrue(store.getPreferences().highlightsEnabled)

        store.setHighlightsEnabled(false)
        assertFalse(store.preferences.value.highlightsEnabled)

        store.clear()
        assertTrue(store.preferences.value.highlightsEnabled)
    }

    @Test
    fun engine_providesImmediateDeterministicParserAndUpgradesWithCatalogOnWarmUp() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val catalogItem = FoodCatalogItem(
            id = "aloo_gobi",
            name = "Aloo gobi",
            type = ItemType.FOOD,
            shoppingCategory = ShoppingCategory.PRODUCE,
            plateCategories = listOf(PlateCategory.POTATOES, PlateCategory.VEGETABLES)
        )
        var loadCount = 0
        val engine = MealBalanceEngine(
            catalogSource = object : FoodCatalogSource {
                override suspend fun loadCatalog(): List<FoodCatalogItem> {
                    loadCount += 1
                    return listOf(catalogItem)
                }
            },
            computationDispatcher = dispatcher
        )

        // Immediate deterministic parse works before warmUp.
        val beforeWarmUp = engine.parser.value.parseItem("Salmon and broccoli", ItemType.FOOD)
        assertEquals(2, beforeWarmUp.spans.size)

        // Calling warmUp twice loads catalog only once and enables catalog-only dishes.
        engine.warmUp()
        engine.warmUp()
        assertEquals(1, loadCount)

        val afterWarmUp = engine.parser.value.parseItem("Aloo gobi", ItemType.FOOD)
        assertEquals(ParseSource.CATALOG_MATCH, afterWarmUp.spans.single().source)
        assertEquals(listOf(PlateCategory.POTATOES, PlateCategory.VEGETABLES), afterWarmUp.spans.single().categories)
    }

    @Test
    fun engine_degradesGracefullyWhenCatalogSourceThrows() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val engine = MealBalanceEngine(
            catalogSource = object : FoodCatalogSource {
                override suspend fun loadCatalog(): List<FoodCatalogItem> = throw IOException("asset failure")
            },
            computationDispatcher = dispatcher
        )
        engine.warmUp()

        val parsed = engine.parser.value.parseItem("Oatmeal", ItemType.FOOD)
        assertEquals(listOf(PlateCategory.WHOLE_GRAINS), parsed.spans.single().categories)
    }
}
