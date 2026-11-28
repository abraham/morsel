package fyi.morsel.data.autocomplete

import fyi.morsel.data.EntrySlot
import fyi.morsel.data.ItemType
import fyi.morsel.data.db.FoodHistoryDao
import fyi.morsel.data.db.FoodHistoryRow
import fyi.morsel.data.db.LoggedFoodItemRow
import fyi.morsel.data.shopping.ShoppingCategory
import java.io.IOException
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class FoodAutocompleteRepositoryTest {
    private val now = Instant.parse("2026-11-22T12:00:00Z")
    private val clock = Clock.fixed(now, ZoneOffset.UTC)

    private val catalog = listOf(
        FoodCatalogItem(
            id = "greek_yogurt",
            name = "Greek yogurt",
            type = ItemType.FOOD,
            shoppingCategory = ShoppingCategory.DAIRY_AND_EGGS,
            typicalSlots = setOf(EntrySlot.BREAKFAST),
            isIngredient = true,
            popularityTier = 3
        ),
        FoodCatalogItem(
            id = "granola",
            name = "Granola",
            type = ItemType.FOOD,
            shoppingCategory = ShoppingCategory.BAKERY_AND_GRAINS,
            typicalSlots = setOf(EntrySlot.BREAKFAST),
            isIngredient = true,
            popularityTier = 3
        ),
        FoodCatalogItem(
            id = "orange_juice",
            name = "Orange juice",
            type = ItemType.DRINK,
            aliases = listOf("oj"),
            shoppingCategory = ShoppingCategory.BEVERAGES,
            isIngredient = true,
            popularityTier = 3
        )
    )

    private val catalogSource = object : FoodCatalogSource {
        override suspend fun loadCatalog(): List<FoodCatalogItem> = catalog
    }

    @Test
    fun roomPersonalHistorySource_mergesLoggedAndPlannedRowsAndFailsClosedWhenLocked() = runTest {
        val loggedFlow = MutableStateFlow(
            listOf(
                FoodHistoryRow(
                    description = "greek yogurt",
                    type = ItemType.FOOD.name,
                    useCount = 3,
                    lastUsedAt = now.minusSeconds(3_600).toEpochMilli(),
                    preferredSlot = EntrySlot.BREAKFAST.name
                ),
                FoodHistoryRow(
                    description = "Avocado toast",
                    type = ItemType.FOOD.name,
                    useCount = 2,
                    lastUsedAt = now.minusSeconds(7_200).toEpochMilli(),
                    preferredSlot = EntrySlot.BREAKFAST.name
                )
            )
        )
        val plannedFlow = MutableStateFlow(
            listOf(
                FoodHistoryRow(
                    description = "Greek Yogurt",
                    type = ItemType.FOOD.name,
                    useCount = 4,
                    lastUsedAt = now.minusSeconds(600).toEpochMilli(),
                    preferredSlot = null
                )
            )
        )
        val fakeDao = object : FoodHistoryDao {
            override fun observeLoggedFoodItemsForFrequency(): Flow<List<LoggedFoodItemRow>> =
                MutableStateFlow(emptyList())

            override fun observeLoggedFoodHistory(limit: Int): Flow<List<FoodHistoryRow>> = loggedFlow
            override fun observePlannedFoodHistory(limit: Int): Flow<List<FoodHistoryRow>> = plannedFlow
        }

        // Locked storage fails closed with empty history without throwing.
        val lockedSource = RoomPersonalFoodHistorySource(fakeDao, isStorageReady = { false })
        assertTrue(lockedSource.observePersonalHistory().first().isEmpty())

        // Ready storage merges counts, preserves newer casing, and retains non-null slot.
        val readySource = RoomPersonalFoodHistorySource(fakeDao, isStorageReady = { true })
        val merged = readySource.observePersonalHistory().first()
        assertEquals(2, merged.size)
        val yogurt = merged.first()
        assertEquals("Greek Yogurt", yogurt.description)
        assertEquals(7, yogurt.useCount)
        assertEquals(EntrySlot.BREAKFAST, yogurt.preferredSlot)
    }

    @Test
    fun observeSuggestions_blendsPersonalAndCatalogDebouncesAndHonorsPreferenceToggle() = runTest {
        val testDispatcher = StandardTestDispatcher(testScheduler)
        val historyFlow = MutableStateFlow(
            listOf(
                PersonalFoodItem(
                    description = "Granola bowl",
                    type = ItemType.FOOD,
                    useCount = 5,
                    lastUsedAt = now.minusSeconds(1_800),
                    preferredSlot = EntrySlot.BREAKFAST
                )
            )
        )
        val prefsStore = InMemoryAutocompletePreferencesStore()
        val repository = FoodAutocompleteRepository(
            personalHistorySource = object : PersonalFoodHistorySource {
                override fun observePersonalHistory(): Flow<List<PersonalFoodItem>> = historyFlow
            },
            catalogSource = catalogSource,
            preferencesStore = prefsStore,
            clock = clock,
            computationDispatcher = testDispatcher,
            debounceMillis = 75L
        )

        val queryFlow = MutableStateFlow("")
        val contextFlow = MutableStateFlow(
            FoodAutocompleteQueryContext(
                itemType = ItemType.FOOD,
                slot = EntrySlot.BREAKFAST,
                surface = FoodAutocompleteSurface.ITEM_EDITOR
            )
        )

        val emissions = ArrayList<List<FoodAutocompleteSuggestion>>()
        val job = backgroundScope.launch(testDispatcher) {
            repository.observeSuggestions(queryFlow, contextFlow).collect { emissions += it }
        }

        // Empty query emits immediately (0 ms debounce) with personal recents only.
        runCurrent()
        assertEquals(listOf("Granola bowl"), emissions.last().map { it.displayText })

        // Rapid typing inside debounce window skips intermediate "g" and emits only for "gr".
        queryFlow.value = "g"
        advanceTimeBy(30L)
        queryFlow.value = "gr"
        advanceTimeBy(80L)
        advanceUntilIdle()
        assertEquals(
            listOf("Granola bowl", "Granola", "Greek yogurt"),
            emissions.last().map { it.displayText }
        )

        // Disabling bundled catalog preference immediately hides catalog suggestions, keeping personal history.
        prefsStore.setBundledCatalogEnabled(false)
        runCurrent()
        assertEquals(listOf("Granola bowl"), emissions.last().map { it.displayText })

        // Deleting personal history immediately removes it from live emissions.
        historyFlow.value = emptyList()
        runCurrent()
        assertTrue(emissions.last().isEmpty())

        job.cancel()
    }

    @Test
    fun suggestAndLookupShoppingCategory_degradeSafelyOnPersonalHistoryError() = runTest {
        val throwingHistory = object : PersonalFoodHistorySource {
            override fun observePersonalHistory(): Flow<List<PersonalFoodItem>> = flow {
                throw IOException("database locked")
            }
        }
        val repository = FoodAutocompleteRepository(
            personalHistorySource = throwingHistory,
            catalogSource = catalogSource,
            clock = clock,
            computationDispatcher = UnconfinedTestDispatcher(testScheduler)
        )

        repository.warmUp()
        val hits = repository.suggest(
            rawInput = "oj",
            context = FoodAutocompleteQueryContext(itemType = ItemType.DRINK)
        )
        assertEquals(1, hits.size)
        assertEquals("Orange juice", hits.single().displayText)
        assertEquals(FoodAutocompleteSource.CATALOG, hits.single().source)

        assertEquals(ShoppingCategory.BEVERAGES, repository.lookupShoppingCategory("OJ"))
        assertEquals(ShoppingCategory.DAIRY_AND_EGGS, repository.lookupShoppingCategory("Greek yogurt"))
        assertFalse(repository.lookupShoppingCategory("unknown mystery item") != null)
    }
}
