package fyi.morsel.ui.meals

import fyi.morsel.data.EntrySlot
import fyi.morsel.data.MutableClock
import fyi.morsel.data.Preparation
import fyi.morsel.data.RecordingTransactionRunner
import fyi.morsel.data.db.LoggedFoodItemRow
import fyi.morsel.data.meals.FakeMealFoodHistoryDao
import fyi.morsel.data.meals.FakeSavedMealDao
import fyi.morsel.data.meals.SavedMealRepository
import fyi.morsel.ui.MainDispatcherRule
import java.time.Instant
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class MealsViewModelTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val now = Instant.parse("2026-11-28T12:00:00Z")

    @Test
    fun viewModel_aggregatesFiltersSearchesTogglesFavoritesAndSavesFromSheet() = runTest {
        val savedDao = FakeSavedMealDao()
        val historyDao = FakeMealFoodHistoryDao(
            listOf(
                LoggedFoodItemRow(
                    "Oatmeal with berries",
                    now.minusSeconds(600).toEpochMilli(),
                    EntrySlot.BREAKFAST.name
                ),
                LoggedFoodItemRow(
                    "Oatmeal with berries",
                    now.minusSeconds(3600).toEpochMilli(),
                    EntrySlot.BREAKFAST.name
                ),
                LoggedFoodItemRow(
                    "Grilled salmon and rice",
                    now.minusSeconds(1800).toEpochMilli(),
                    EntrySlot.DINNER.name
                )
            )
        )
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val repo = SavedMealRepository(
            savedMealDao = savedDao,
            foodHistoryDao = historyDao,
            transactionRunner = RecordingTransactionRunner(),
            clock = MutableClock(now),
            computationDispatcher = dispatcher
        )
        val vm = MealsViewModel(
            savedMealRepository = repo,
            computationDispatcher = dispatcher
        )
        val collector = backgroundScope.launch(dispatcher) {
            vm.uiState.collect {}
        }
        advanceUntilIdle()

        assertEquals(2, vm.uiState.value.totalMealCount)
        assertEquals(2, vm.uiState.value.mostLoggedSection.size)
        assertEquals("Oatmeal with berries", vm.uiState.value.mostLoggedSection.first().description)

        // 1-tap favorite pins Oatmeal into Favorites section.
        vm.onToggleFavorite(vm.uiState.value.mostLoggedSection.first())
        advanceUntilIdle()
        assertEquals(1, vm.uiState.value.favoriteSection.size)
        assertEquals(1, vm.uiState.value.mostLoggedSection.size)

        // Unfavoriting unnamed meal produces undo snackbar, and Undo restores it.
        vm.onToggleFavorite(vm.uiState.value.favoriteSection.first())
        advanceUntilIdle()
        assertEquals(0, vm.uiState.value.favoriteSection.size)
        assertNotNull(vm.uiState.value.pendingUndo)

        vm.onUndoDelete()
        advanceUntilIdle()
        assertEquals(1, vm.uiState.value.favoriteSection.size)

        // Open sheet on salmon, validate blank name+unfavorited error, then save with name.
        val salmon = vm.uiState.value.mostLoggedSection.single()
        vm.onOpenSheet(salmon)
        vm.onSaveSheet()
        assertEquals(SavedMealSheetError.NEED_NAME_OR_FAVORITE, vm.uiState.value.sheetDraft?.error)

        vm.onSheetNameChange("Salmon bowl")
        vm.onSheetPreparationChange(Preparation.HOMEMADE)
        vm.onSaveSheet()
        advanceUntilIdle()
        assertNull(vm.uiState.value.sheetDraft)
        assertEquals(1, vm.uiState.value.namedCount)

        // Named filter shows only Salmon bowl.
        vm.onFilterChange(MealsFilter.NAMED)
        advanceUntilIdle()
        assertEquals(1, vm.uiState.value.flatResults.size)
        assertEquals("Salmon bowl", vm.uiState.value.flatResults.single().displayTitle)

        // Search across All matches custom name.
        vm.onFilterChange(MealsFilter.ALL)
        vm.onOpenSearch()
        vm.onSearchQueryChange("bowl")
        advanceUntilIdle()
        assertFalse(vm.uiState.value.isShowingSections)
        assertEquals(1, vm.uiState.value.flatResults.size)
        assertEquals("Salmon bowl", vm.uiState.value.flatResults.single().displayTitle)

        // Remove saved meal keeps logged frequency row intact.
        vm.onOpenSheet(vm.uiState.value.flatResults.single())
        vm.onRemoveSavedMeal()
        advanceUntilIdle()
        assertEquals(0, vm.uiState.value.namedCount)
        assertTrue(vm.uiState.value.totalMealCount == 2)
        collector.cancel()
    }
}
