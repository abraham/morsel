package fyi.morsel.ui.plan

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalLocale
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import fyi.morsel.AppDependencies
import fyi.morsel.navigation.LogHandoffViewModel
import fyi.morsel.navigation.PendingPlanHandoff
import fyi.morsel.navigation.PlanNextWeekRoute
import java.time.ZoneId

@Composable
internal fun PlanNextWeekDestination(
    route: PlanNextWeekRoute,
    dependencies: AppDependencies,
    zoneId: ZoneId,
    handoffViewModel: LogHandoffViewModel,
    onNavigateToShoppingList: () -> Unit,
    onNavigateBack: () -> Unit
) {
    val plannedRepo = dependencies.plannedEntryRepository
    if (plannedRepo == null) {
        LaunchedEffect(Unit) { onNavigateBack() }
        return
    }

    val locale = LocalLocale.current.platformLocale
    val viewModel: PlanNextWeekViewModel = viewModel(
        factory = PlanNextWeekViewModel.factory(
            initialTargetWeekStartIso = route.targetWeekStartIso,
            entryRepository = dependencies.entryRepository,
            plannedEntryRepository = plannedRepo,
            mealReminderStore = dependencies.mealReminderStore,
            foodAutocompleteRepository = dependencies.foodAutocompleteRepository,
            mealBalanceEngine = dependencies.mealBalanceEngine,
            mealBalancePreferencesStore = dependencies.mealBalancePreferencesStore,
            mealBalanceOverrideRepository = dependencies.mealBalanceOverrideRepository,
            savedMealRepository = dependencies.savedMealRepository,
            clock = dependencies.clock,
            zoneId = zoneId,
            locale = locale
        )
    )
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val balanceParser = dependencies.mealBalanceEngine?.parser?.collectAsStateWithLifecycle()?.value

    LaunchedEffect(viewModel) {
        viewModel.events.collect { event ->
            when (event) {
                is PlanNextWeekEvent.Saved -> {
                    handoffViewModel.setPendingPlan(
                        PendingPlanHandoff.WeekPlanReplaced(
                            batchId = event.result.batchId,
                            savedCount = event.result.savedCount,
                            targetWeekStart = event.targetWeekStart,
                            previousPlans = event.result.previousPlans
                        )
                    )
                    if (event.openShoppingList) {
                        onNavigateToShoppingList()
                    } else {
                        onNavigateBack()
                    }
                }
            }
        }
    }

    PlanNextWeekScreen(
        uiState = uiState,
        balanceParser = balanceParser,
        showSaveAndShop = dependencies.shoppingListRepository != null,
        callbacks = PlanNextWeekCallbacks(
            onStepTargetWeek = viewModel::onStepTargetWeek,
            onSelectBaseSource = viewModel::onSelectBaseSource,
            onResetEdits = viewModel::onResetEdits,
            onSaveSlotEdits = viewModel::onSaveSlotEdits,
            onClearSlot = viewModel::onClearSlot,
            onUndoSlotClear = viewModel::onUndoSlotClear,
            onDismissSlotClearUndo = viewModel::onDismissSlotClearUndo,
            onStartSwap = viewModel::onStartSwap,
            onCompleteSwap = viewModel::onCompleteSwap,
            onCancelSwap = viewModel::onCancelSwap,
            onSlotAutocompleteQueryChange = viewModel::onSlotAutocompleteQueryChange,
            onBuildAutocompleteInsert = viewModel::buildAutocompleteInsertText,
            onSave = viewModel::save,
            onNavigateBack = onNavigateBack
        )
    )
}
