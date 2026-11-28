package fyi.morsel.ui.settings

import fyi.morsel.data.autocomplete.InMemoryAutocompletePreferencesStore
import fyi.morsel.ui.MainDispatcherRule
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class FoodSuggestionsSettingsViewModelTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    @Test
    fun toggleBundledFoodSuggestions_persistsAndUpdatesUiState() = runTest {
        val store = InMemoryAutocompletePreferencesStore()
        val viewModel = FoodSuggestionsSettingsViewModel(store)
        val collector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            viewModel.uiState.collect {}
        }
        advanceUntilIdle()

        assertTrue(viewModel.uiState.value.bundledFoodSuggestionsEnabled)

        viewModel.onBundledFoodSuggestionsChanged(false)
        advanceUntilIdle()

        assertFalse(viewModel.uiState.value.bundledFoodSuggestionsEnabled)
        assertFalse(store.preferences.value.bundledCatalogEnabled)

        viewModel.onBundledFoodSuggestionsChanged(true)
        advanceUntilIdle()

        assertTrue(viewModel.uiState.value.bundledFoodSuggestionsEnabled)
        assertTrue(store.preferences.value.bundledCatalogEnabled)

        collector.cancel()
    }
}
