package fyi.morsel.ui.shopping

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import fyi.morsel.AppDependencies
import java.time.ZoneId

@Composable
internal fun ShoppingListDestination(
    dependencies: AppDependencies,
    zoneId: ZoneId,
    timeRevision: Int,
    onNavigateToPlanMeal: () -> Unit,
    onNavigateToPlanNextWeek: () -> Unit,
    onNavigateToMeals: () -> Unit = {},
    onNavigateBack: () -> Unit
) {
    val shoppingRepo = dependencies.shoppingListRepository
    if (shoppingRepo == null) {
        LaunchedEffect(Unit) { onNavigateBack() }
        return
    }

    val viewModel: ShoppingListViewModel = viewModel(
        factory = ShoppingListViewModel.factory(
            shoppingListRepository = shoppingRepo,
            plannedEntryRepository = dependencies.plannedEntryRepository,
            shoppingListAiOrganizer = dependencies.shoppingListAiOrganizer,
            foodAutocompleteRepository = dependencies.foodAutocompleteRepository,
            clock = dependencies.clock,
            zoneId = zoneId
        )
    )
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()

    SideEffect(viewModel, zoneId, timeRevision) {
        viewModel.onTimeChanged(zoneId)
    }

    ShoppingListScreen(
        uiState = uiState,
        callbacks = ShoppingListCallbacks(
            onToggleItemChecked = viewModel::toggleItemChecked,
            onManualInputChange = viewModel::onManualInputQueryChange,
            onManualInputFocusChanged = viewModel::onManualInputFocusChanged,
            onSelectManualSuggestion = viewModel::onManualAutocompleteSelected,
            onAddManualItem = viewModel::addManualItem,
            onDeleteItem = viewModel::deleteItem,
            onClearCheckedItems = viewModel::clearCheckedItems,
            onClearAll = viewModel::clearAll,
            onUndo = viewModel::undo,
            onDismissUndo = viewModel::dismissUndo,
            onRegenerateFromPlans = viewModel::regenerateFromPlans,
            onOrganizeWithAi = viewModel::organizeWithAi,
            onCancelAiOrganization = viewModel::cancelAiOrganization,
            onDismissAiError = viewModel::dismissAiError,
            onDismissActionError = viewModel::dismissActionError,
            onRetryLoad = viewModel::retryLoad,
            onToggleCheckedSectionExpanded = viewModel::toggleCheckedSectionExpanded,
            onPlanMeal = if (dependencies.plannedEntryRepository != null) onNavigateToPlanMeal else null,
            onPlanNextWeek = if (dependencies.plannedEntryRepository != null) onNavigateToPlanNextWeek else null,
            onOpenMeals = if (dependencies.savedMealRepository != null) onNavigateToMeals else null,
            onNavigateBack = onNavigateBack
        )
    )
}
