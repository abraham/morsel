package fyi.morsel.ui.settings

import fyi.morsel.data.MutableClock
import fyi.morsel.data.RecordingTransactionRunner
import fyi.morsel.data.balance.FakeMealBalanceDao
import fyi.morsel.data.balance.InMemoryMealBalancePreferencesStore
import fyi.morsel.data.balance.MealBalanceOverrideRepository
import fyi.morsel.data.balance.PlateCategory
import fyi.morsel.ui.MainDispatcherRule
import java.time.Instant
import java.time.ZoneOffset
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class MealBalanceSettingsViewModelTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    @Test
    fun highlightsToggleAndPersonalPlateRuleDeletion_updateUiStateAndStores() = runTest {
        val prefsStore = InMemoryMealBalancePreferencesStore()
        val clock = MutableClock(Instant.parse("2026-11-23T12:00:00Z"), ZoneOffset.UTC)
        val overrideRepo = MealBalanceOverrideRepository(
            mealBalanceDao = FakeMealBalanceDao(),
            transactionRunner = RecordingTransactionRunner(),
            clock = clock
        )
        overrideRepo.savePhraseOverride("Sourdough toast", listOf(PlateCategory.WHOLE_GRAINS))

        val viewModel = MealBalanceSettingsViewModel(
            mealBalancePreferencesStore = prefsStore,
            mealBalanceOverrideRepository = overrideRepo
        )
        val collector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            viewModel.uiState.collect {}
        }
        advanceUntilIdle()

        assertTrue(viewModel.uiState.value.mealBalanceHighlightsEnabled)
        assertEquals(1, viewModel.uiState.value.personalPlateRules.size)
        val savedRule = viewModel.uiState.value.personalPlateRules.single()
        assertEquals("Sourdough toast", savedRule.displayPhrase)

        viewModel.onMealBalanceHighlightsChanged(false)
        advanceUntilIdle()
        assertFalse(viewModel.uiState.value.mealBalanceHighlightsEnabled)
        assertFalse(prefsStore.preferences.value.highlightsEnabled)

        viewModel.onDeletePersonalPlateRule(savedRule)
        advanceUntilIdle()
        assertTrue(viewModel.uiState.value.personalPlateRules.isEmpty())

        collector.cancel()
    }
}
