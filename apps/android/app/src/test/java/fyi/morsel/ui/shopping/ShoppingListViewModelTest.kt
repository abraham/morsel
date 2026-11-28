package fyi.morsel.ui.shopping

import fyi.morsel.data.EntryRepository
import fyi.morsel.data.EntrySlot
import fyi.morsel.data.FakeEntryDao
import fyi.morsel.data.FakePlannedEntryDao
import fyi.morsel.data.ItemType
import fyi.morsel.data.MutableClock
import fyi.morsel.data.PlannedEntry
import fyi.morsel.data.PlannedEntryRepository
import fyi.morsel.data.PlannedItemInput
import fyi.morsel.data.RecordingTransactionRunner
import fyi.morsel.data.ai.ShoppingListAiOrganizer
import fyi.morsel.data.ai.ShoppingListAiResult
import fyi.morsel.data.autocomplete.EmptyPersonalFoodHistorySource
import fyi.morsel.data.autocomplete.FoodAutocompleteRepository
import fyi.morsel.data.autocomplete.FoodCatalogItem
import fyi.morsel.data.autocomplete.FoodCatalogSource
import fyi.morsel.data.shopping.FakeShoppingListDao
import fyi.morsel.data.shopping.OrganizedShoppingItem
import fyi.morsel.data.shopping.ShoppingCategory
import fyi.morsel.data.shopping.ShoppingListOrganizerMode
import fyi.morsel.data.shopping.ShoppingListRepository
import fyi.morsel.ui.MainDispatcherRule
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ShoppingListViewModelTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val utc = ZoneOffset.UTC
    private val today = LocalDate.of(2026, 11, 22)
    private val now = today.atTime(9, 0).atZone(utc).toInstant()

    @Test
    fun autoGeneratesOnFirstOpenDetectsPlanDriftAndRegeneratesPreservingChecksAndManualItems() = runTest {
        val clock = MutableClock(now, utc)
        val (shoppingRepo, plannedRepo) = createRepositories(clock)

        plannedRepo.createPlannedEntries(
            dates = listOf(today, today.plusDays(1)),
            slot = EntrySlot.BREAKFAST,
            items = listOf(PlannedItemInput(ItemType.FOOD, "Granola and greek yogurt"))
        )

        val viewModel = ShoppingListViewModel(
            shoppingListRepository = shoppingRepo,
            plannedEntryRepository = plannedRepo,
            clock = clock,
            initialZoneId = utc,
            computationDispatcher = UnconfinedTestDispatcher(testScheduler)
        )
        val collector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            viewModel.uiState.collect {}
        }
        advanceUntilIdle()

        val initial = viewModel.uiState.value
        assertFalse(initial.isLoading)
        assertFalse(initial.hasPlansDrifted)
        assertEquals(2, initial.upcomingPlannedMealCount)
        assertEquals(2, initial.uncheckedCount)
        assertEquals(ShoppingListOrganizerMode.DETERMINISTIC, initial.metadata?.organizerMode)

        // Check off Granola and add a manual item.
        val granola = initial.uncheckedSections
            .flatMap { it.items }
            .first { it.normalizedName == "granola" }
        viewModel.toggleItemChecked(granola.id, true)
        assertTrue(viewModel.addManualItem("Paper towels"))
        advanceUntilIdle()

        assertEquals(1, viewModel.uiState.value.checkedCount)
        assertEquals(2, viewModel.uiState.value.uncheckedCount)

        // Adding a new planned meal triggers drift banner without overwriting the active list yet.
        clock.advance(Duration.ofMinutes(5))
        plannedRepo.createPlannedEntries(
            dates = listOf(today.plusDays(2)),
            slot = EntrySlot.DINNER,
            items = listOf(PlannedItemInput(ItemType.FOOD, "Salmon and broccoli"))
        )
        advanceUntilIdle()

        assertTrue(viewModel.uiState.value.hasPlansDrifted)
        assertEquals(3, viewModel.uiState.value.upcomingPlannedMealCount)

        // Tapping regenerate merges new meals, preserves Granola's checkmark, and retains manual Paper towels.
        viewModel.regenerateFromPlans()
        advanceUntilIdle()

        val afterRegen = viewModel.uiState.value
        assertFalse(afterRegen.hasPlansDrifted)
        assertEquals(listOf("granola"), afterRegen.checkedItems.map { it.normalizedName })
        val uncheckedKeys = afterRegen.uncheckedSections.flatMap { it.items }.map { it.normalizedName }.toSet()
        assertEquals(setOf("greek yogurt", "salmon", "broccoli", "paper towels"), uncheckedKeys)

        collector.cancel()
    }

    @Test
    fun organizeWithAi_mergesNonDestructivelyFallsBackOnFailureAndSupportsCancellation() = runTest {
        val clock = MutableClock(now, utc)
        val (shoppingRepo, plannedRepo) = createRepositories(clock)
        plannedRepo.createPlannedEntries(
            dates = listOf(today),
            slot = EntrySlot.DINNER,
            items = listOf(PlannedItemInput(ItemType.FOOD, "Chicken Caesar salad"))
        )

        var aiHandler: suspend (List<PlannedEntry>) -> ShoppingListAiResult = {
            ShoppingListAiResult.Failed
        }
        val aiOrganizer = object : ShoppingListAiOrganizer {
            override suspend fun isAvailable(): Boolean = true
            override suspend fun organize(plannedEntries: List<PlannedEntry>): ShoppingListAiResult =
                aiHandler(plannedEntries)
        }

        val viewModel = ShoppingListViewModel(
            shoppingListRepository = shoppingRepo,
            plannedEntryRepository = plannedRepo,
            shoppingListAiOrganizer = aiOrganizer,
            clock = clock,
            initialZoneId = utc,
            computationDispatcher = UnconfinedTestDispatcher(testScheduler)
        )
        val collector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            viewModel.uiState.collect {}
        }
        advanceUntilIdle()

        assertTrue(viewModel.uiState.value.canOrganizeWithAi)
        assertTrue(viewModel.addManualItem("Olive oil"))
        val originalItem = viewModel.uiState.value.uncheckedSections
            .flatMap { it.items }
            .first { it.normalizedName == "olive oil" }
        viewModel.toggleItemChecked(originalItem.id, true)
        advanceUntilIdle()

        // AI failure keeps existing list and checkmarks intact and surfaces non-blocking aiError.
        viewModel.organizeWithAi()
        advanceUntilIdle()
        assertTrue(viewModel.uiState.value.aiError)
        assertFalse(viewModel.uiState.value.isOrganizingWithAi)
        assertEquals(listOf("olive oil"), viewModel.uiState.value.checkedItems.map { it.normalizedName })

        // Cancellable in-flight AI organization does not mark aiError.
        val deferred = CompletableDeferred<ShoppingListAiResult>()
        aiHandler = { deferred.await() }
        viewModel.organizeWithAi()
        assertTrue(viewModel.uiState.value.isOrganizingWithAi)
        viewModel.cancelAiOrganization()
        advanceUntilIdle()
        assertFalse(viewModel.uiState.value.isOrganizingWithAi)
        assertFalse(viewModel.uiState.value.aiError)

        // Successful AI organization decomposes composite meal while keeping manual checked Olive oil.
        aiHandler = {
            ShoppingListAiResult.Success(
                listOf(
                    OrganizedShoppingItem("Romaine lettuce", "romaine lettuce", ShoppingCategory.PRODUCE, 1),
                    OrganizedShoppingItem("Chicken breast", "chicken breast", ShoppingCategory.MEAT_AND_SEAFOOD, 1)
                )
            )
        }
        viewModel.organizeWithAi()
        advanceUntilIdle()

        val afterAi = viewModel.uiState.value
        assertFalse(afterAi.aiError)
        assertEquals(ShoppingListOrganizerMode.GEMMA_AI, afterAi.metadata?.organizerMode)
        assertEquals(listOf("olive oil"), afterAi.checkedItems.map { it.normalizedName })
        assertEquals(
            setOf("romaine lettuce", "chicken breast"),
            afterAi.uncheckedSections.flatMap { it.items }.map { it.normalizedName }.toSet()
        )

        collector.cancel()
    }

    @Test
    fun deleteClearCheckedUndoAndClearAll_behavePredictablyWithoutReAutoGeneratingAfterClear() = runTest {
        val clock = MutableClock(now, utc)
        val (shoppingRepo, plannedRepo) = createRepositories(clock)
        plannedRepo.createPlannedEntries(
            dates = listOf(today),
            slot = EntrySlot.LUNCH,
            items = listOf(PlannedItemInput(ItemType.FOOD, "Apples and bread"))
        )

        val viewModel = ShoppingListViewModel(
            shoppingListRepository = shoppingRepo,
            plannedEntryRepository = plannedRepo,
            clock = clock,
            initialZoneId = utc,
            computationDispatcher = UnconfinedTestDispatcher(testScheduler)
        )
        val collector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            viewModel.uiState.collect {}
        }
        advanceUntilIdle()

        val apples = viewModel.uiState.value.uncheckedSections.flatMap { it.items }
            .first { it.normalizedName == "apples" }
        val bread = viewModel.uiState.value.uncheckedSections.flatMap { it.items }
            .first { it.normalizedName == "bread" }

        // Single-item delete + Undo.
        viewModel.deleteItem(apples.id)
        advanceUntilIdle()
        assertEquals(1, viewModel.uiState.value.totalCount)
        assertTrue(viewModel.uiState.value.pendingUndo is ShoppingListUndo.SingleItem)
        viewModel.undo()
        advanceUntilIdle()
        assertEquals(2, viewModel.uiState.value.totalCount)

        // Check bread, clear checked + Undo.
        viewModel.toggleItemChecked(bread.id, true)
        advanceUntilIdle()
        viewModel.clearCheckedItems()
        advanceUntilIdle()
        assertEquals(1, viewModel.uiState.value.totalCount)
        assertTrue(viewModel.uiState.value.pendingUndo is ShoppingListUndo.ClearedChecked)
        viewModel.undo()
        advanceUntilIdle()
        assertEquals(2, viewModel.uiState.value.totalCount)

        // Explicit Clear all empties the list and does NOT auto-regenerate it immediately.
        viewModel.clearAll()
        advanceUntilIdle()
        assertTrue(viewModel.uiState.value.isEmpty)
        assertNull(viewModel.uiState.value.metadata)
        assertNull(viewModel.uiState.value.pendingUndo)

        collector.cancel()
    }

    @Test
    fun manualAutocomplete_suggestsClearsOnBlurAndUsesCatalogCategoryOnAdd() = runTest {
        val clock = MutableClock(Instant.parse("2026-11-22T09:00:00Z"), ZoneOffset.UTC)
        val (shoppingRepo, plannedRepo) = createRepositories(clock)
        val autocompleteRepo = FoodAutocompleteRepository(
            personalHistorySource = EmptyPersonalFoodHistorySource,
            catalogSource = object : FoodCatalogSource {
                override suspend fun loadCatalog(): List<FoodCatalogItem> = listOf(
                    FoodCatalogItem(
                        id = "yuzu",
                        name = "Yuzu",
                        type = ItemType.FOOD,
                        shoppingCategory = ShoppingCategory.PRODUCE,
                        isIngredient = true,
                        popularityTier = 2
                    )
                )
            },
            clock = clock,
            computationDispatcher = UnconfinedTestDispatcher(testScheduler),
            debounceMillis = 0L
        )
        val viewModel = ShoppingListViewModel(
            shoppingListRepository = shoppingRepo,
            plannedEntryRepository = plannedRepo,
            foodAutocompleteRepository = autocompleteRepo,
            clock = clock,
            initialZoneId = ZoneOffset.UTC,
            computationDispatcher = UnconfinedTestDispatcher(testScheduler)
        )
        val collector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            viewModel.uiState.collect {}
        }
        advanceUntilIdle()

        viewModel.onManualInputFocusChanged(true)
        viewModel.onManualInputQueryChange("yu")
        advanceUntilIdle()
        assertEquals(listOf("Yuzu"), viewModel.uiState.value.autocompleteSuggestions.map { it.displayText })

        // Losing focus clears suggestions immediately.
        viewModel.onManualInputFocusChanged(false)
        advanceUntilIdle()
        assertTrue(viewModel.uiState.value.autocompleteSuggestions.isEmpty())

        // Adding manual item leverages the catalog's ShoppingCategory (PRODUCE).
        assertTrue(viewModel.addManualItem("Yuzu"))
        advanceUntilIdle()
        assertEquals(
            ShoppingCategory.PRODUCE,
            viewModel.uiState.value.uncheckedSections.single().category
        )

        collector.cancel()
    }

    private fun createRepositories(clock: MutableClock): Pair<ShoppingListRepository, PlannedEntryRepository> {
        lateinit var plannedDaoRef: FakePlannedEntryDao
        val entryDao = FakeEntryDao(onEntryDeleted = { plannedDaoRef.onLoggedEntryDeleted(it) })
        val plannedDao = FakePlannedEntryDao(entryDao).also { plannedDaoRef = it }
        val txRunner = RecordingTransactionRunner()
        val entryRepo = EntryRepository(entryDao, txRunner, clock)
        val plannedRepo = PlannedEntryRepository(plannedDao, entryRepo, txRunner, clock)
        val shoppingRepo = ShoppingListRepository(FakeShoppingListDao(), txRunner, clock)
        return shoppingRepo to plannedRepo
    }
}
