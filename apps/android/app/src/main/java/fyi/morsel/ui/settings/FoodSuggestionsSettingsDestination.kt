package fyi.morsel.ui.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import fyi.morsel.AppDependencies

@Composable
internal fun FoodSuggestionsSettingsDestination(dependencies: AppDependencies, onNavigateBack: () -> Unit) {
    val viewModel: FoodSuggestionsSettingsViewModel = viewModel(
        factory = FoodSuggestionsSettingsViewModel.factory(
            autocompletePreferencesStore = dependencies.autocompletePreferencesStore
        )
    )
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()

    FoodSuggestionsSettingsScreen(
        bundledFoodSuggestionsEnabled = uiState.bundledFoodSuggestionsEnabled,
        onBundledFoodSuggestionsChange = viewModel::onBundledFoodSuggestionsChanged,
        onNavigateBack = onNavigateBack,
        isLoading = uiState.isLoading
    )
}
