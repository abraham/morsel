package fyi.morsel.ui.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import fyi.morsel.AppDependencies

@Composable
internal fun MealBalanceSettingsDestination(dependencies: AppDependencies, onNavigateBack: () -> Unit) {
    val viewModel: MealBalanceSettingsViewModel = viewModel(
        factory = MealBalanceSettingsViewModel.factory(
            mealBalancePreferencesStore = dependencies.mealBalancePreferencesStore,
            mealBalanceOverrideRepository = dependencies.mealBalanceOverrideRepository
        )
    )
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()

    MealBalanceSettingsScreen(
        mealBalanceHighlightsEnabled = uiState.mealBalanceHighlightsEnabled,
        onMealBalanceHighlightsChange = viewModel::onMealBalanceHighlightsChanged,
        personalPlateRules = uiState.personalPlateRules,
        onDeletePersonalPlateRule = viewModel::onDeletePersonalPlateRule,
        onNavigateBack = onNavigateBack,
        isLoading = uiState.isLoading,
        loadError = uiState.loadError,
        onRetryLoad = viewModel::onRetryLoad
    )
}
