package fyi.morsel.ui.plan

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import fyi.morsel.AppDependencies
import fyi.morsel.navigation.LogHandoffViewModel
import fyi.morsel.navigation.PendingPlanHandoff
import fyi.morsel.navigation.PlanMealRoute
import java.time.LocalDate
import java.time.ZoneId

@Composable
internal fun PlanMealDestination(
    route: PlanMealRoute,
    dependencies: AppDependencies,
    zoneId: ZoneId,
    handoffViewModel: LogHandoffViewModel,
    onNavigateToPlanNextWeek: () -> Unit,
    onNavigateBack: () -> Unit
) {
    val planRepo = dependencies.plannedEntryRepository
    if (planRepo == null) {
        LaunchedEffect(Unit) { onNavigateBack() }
        return
    }

    val initialDate = route.initialDateIso?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
    val mealPrefill = remember(route.plannedEntryId, route.savedMealId) {
        if (route.plannedEntryId == null && route.savedMealId == null) {
            handoffViewModel.consumeMealPrefill()
        } else {
            null
        }
    }
    val viewModel: PlanMealViewModel = viewModel(
        factory = PlanMealViewModel.factory(
            plannedEntryId = route.plannedEntryId,
            initialDate = initialDate,
            initialSlot = route.initialSlot ?: mealPrefill?.defaultSlot,
            plannedEntryRepository = planRepo,
            mealReminderStore = dependencies.mealReminderStore,
            mealPlanAiParser = dependencies.mealPlanAiParser,
            foodAutocompleteRepository = dependencies.foodAutocompleteRepository,
            mealBalanceEngine = dependencies.mealBalanceEngine,
            mealBalancePreferencesStore = dependencies.mealBalancePreferencesStore,
            mealBalanceOverrideRepository = dependencies.mealBalanceOverrideRepository,
            savedMealRepository = dependencies.savedMealRepository,
            savedMealId = route.savedMealId,
            prefillDescription = mealPrefill?.description,
            clock = dependencies.clock,
            zoneId = zoneId
        )
    )
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()

    LaunchedEffect(viewModel) {
        viewModel.events.collect { event ->
            when (event) {
                is PlanMealEvent.BatchCreated -> {
                    handoffViewModel.setPendingPlan(
                        PendingPlanHandoff.BatchCreated(batchId = event.batchId, count = event.count)
                    )
                    onNavigateBack()
                }

                PlanMealEvent.Updated,
                PlanMealEvent.NotFound -> onNavigateBack()

                is PlanMealEvent.Deleted -> {
                    handoffViewModel.setPendingPlan(
                        PendingPlanHandoff.DeletedPlannedEntry(entry = event.entry)
                    )
                    onNavigateBack()
                }
            }
        }
    }

    PlanMealScreen(
        uiState = uiState,
        callbacks = PlanMealCallbacks(
            onQuickInputChange = viewModel::onQuickInputChange,
            onApplyQuickInput = { viewModel.applyQuickInput() },
            onItemFocused = viewModel::onItemFocused,
            onItemFocusLost = viewModel::onItemFocusLost,
            onSelectAutocompleteSuggestion = viewModel::onSelectAutocompleteSuggestion,
            onItemTypeChange = viewModel::onItemTypeChange,
            onItemDescriptionChange = viewModel::onItemDescriptionChange,
            onAddItem = { viewModel.onAddItem() },
            onRemoveItem = viewModel::onRemoveItem,
            onSelectRecentSuggestion = viewModel::onSelectRecentSuggestion,
            onSlotChange = viewModel::onSlotChange,
            onTimeChange = viewModel::onTimeChange,
            onScheduleModeChange = viewModel::onScheduleModeChange,
            onStartDateChange = viewModel::onStartDateChange,
            onDayCountChange = viewModel::onDayCountChange,
            onSelectTodayPreset = viewModel::onSelectTodayPreset,
            onSelectTomorrowPreset = viewModel::onSelectTomorrowPreset,
            onSelectNextDaysPreset = viewModel::onSelectNextDaysPreset,
            onToggleWeekday = viewModel::onToggleWeekday,
            onSelectMonFriPreset = viewModel::onSelectMonFriPreset,
            onWeekCountChange = viewModel::onWeekCountChange,
            onSave = viewModel::save,
            onDelete = viewModel::delete,
            onNavigateBack = onNavigateBack,
            onPlanNextWeek = if (route.plannedEntryId == null) onNavigateToPlanNextWeek else null,
            onParseWithGemma = viewModel::parseQuickInputWithGemma,
            onCancelGemmaParse = viewModel::cancelGemmaParse,
            onRetryLoad = viewModel::retryLoad
        )
    )
}
