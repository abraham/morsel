package fyi.morsel.ui.meals

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import fyi.morsel.AppDependencies
import fyi.morsel.data.EntryRepository
import fyi.morsel.data.ItemType
import fyi.morsel.navigation.CaptureRoute
import fyi.morsel.navigation.EditorRoute
import fyi.morsel.navigation.LogHandoffViewModel
import fyi.morsel.navigation.PendingMealPrefill
import fyi.morsel.navigation.PlanMealRoute
import java.time.ZoneId

@Composable
internal fun MealsDestination(
    dependencies: AppDependencies,
    zoneId: ZoneId,
    handoffViewModel: LogHandoffViewModel,
    onNavigateToCapture: (CaptureRoute) -> Unit,
    onNavigateToEditor: (EditorRoute) -> Unit,
    onNavigateToPlanMeal: (PlanMealRoute) -> Unit,
    onNavigateToLog: () -> Unit,
    onNavigateToShoppingList: () -> Unit,
    onNavigateToSettings: () -> Unit
) {
    val savedMealRepo = dependencies.savedMealRepository
    if (savedMealRepo == null) {
        LaunchedEffect(Unit) { onNavigateToLog() }
        return
    }

    val viewModel: MealsViewModel = viewModel(
        factory = MealsViewModel.factory(
            savedMealRepository = savedMealRepo,
            shoppingListRepository = dependencies.shoppingListRepository,
            mealBalanceEngine = dependencies.mealBalanceEngine,
            mealBalancePreferencesStore = dependencies.mealBalancePreferencesStore
        )
    )
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()

    val canUseShopping = dependencies.plannedEntryRepository != null && dependencies.shoppingListRepository != null
    val canPlanMeal = dependencies.plannedEntryRepository != null

    MealsScreen(
        uiState = uiState,
        clock = dependencies.clock,
        zoneId = zoneId,
        canPlanMeal = canPlanMeal,
        callbacks = MealsCallbacks(
            onFilterChange = viewModel::onFilterChange,
            onOpenSearch = viewModel::onOpenSearch,
            onCloseSearch = viewModel::onCloseSearch,
            onSearchQueryChange = viewModel::onSearchQueryChange,
            onClearSearch = viewModel::onClearSearch,
            onToggleFavorite = viewModel::onToggleFavorite,
            onOpenSheet = viewModel::onOpenSheet,
            onDismissSheet = viewModel::onDismissSheet,
            onSheetNameChange = viewModel::onSheetNameChange,
            onSheetDescriptionChange = viewModel::onSheetDescriptionChange,
            onSheetFavoriteChange = viewModel::onSheetFavoriteChange,
            onSheetSlotChange = viewModel::onSheetSlotChange,
            onSheetPreparationChange = viewModel::onSheetPreparationChange,
            onSaveSheet = viewModel::onSaveSheet,
            onRemoveSavedMeal = viewModel::onRemoveSavedMeal,
            onUndoDelete = viewModel::onUndoDelete,
            onDismissUndo = viewModel::onDismissUndo,
            onLogNow = { draft ->
                viewModel.onDismissSheet()
                val savedId = draft.savedMealId
                if (savedId != null) {
                    onNavigateToEditor(
                        EditorRoute(
                            initialItemType = ItemType.FOOD,
                            initialSlot = draft.defaultSlot,
                            savedMealId = savedId
                        )
                    )
                } else {
                    handoffViewModel.setPendingMealPrefill(
                        PendingMealPrefill(
                            description = draft.description.trim(),
                            defaultSlot = draft.defaultSlot,
                            defaultPreparation = draft.defaultPreparation
                        )
                    )
                    onNavigateToEditor(
                        EditorRoute(
                            initialItemType = ItemType.FOOD,
                            initialSlot = draft.defaultSlot
                        )
                    )
                }
            },
            onPlanMeal = { draft ->
                viewModel.onDismissSheet()
                val savedId = draft.savedMealId
                if (savedId != null) {
                    onNavigateToPlanMeal(
                        PlanMealRoute(
                            initialSlot = draft.defaultSlot,
                            savedMealId = savedId
                        )
                    )
                } else {
                    handoffViewModel.setPendingMealPrefill(
                        PendingMealPrefill(
                            description = draft.description.trim(),
                            defaultSlot = draft.defaultSlot,
                            defaultPreparation = draft.defaultPreparation
                        )
                    )
                    onNavigateToPlanMeal(PlanMealRoute(initialSlot = draft.defaultSlot))
                }
            },
            onLogFood = {
                if (dependencies.photoStore != null && dependencies.hasCamera) {
                    onNavigateToCapture(
                        CaptureRoute(
                            itemType = ItemType.FOOD,
                            maxPhotos = EntryRepository.MAX_PHOTOS_PER_ITEM
                        )
                    )
                } else {
                    onNavigateToEditor(EditorRoute(initialItemType = ItemType.FOOD))
                }
            },
            onSelectLog = onNavigateToLog,
            onSelectShopping = if (canUseShopping) onNavigateToShoppingList else null,
            onOpenSettings = onNavigateToSettings,
            onRetryLoad = viewModel::retryLoad
        )
    )
}
