package fyi.morsel.ui.goals

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import fyi.morsel.AppDependencies
import fyi.morsel.navigation.GoalEditorRoute
import fyi.morsel.navigation.LogHandoffViewModel
import java.time.ZoneId

@Composable
internal fun GoalEditorDestination(
    route: GoalEditorRoute,
    dependencies: AppDependencies,
    zoneId: ZoneId,
    handoffViewModel: LogHandoffViewModel,
    onNavigateBack: () -> Unit
) {
    val goalRepository = dependencies.goalRepository
    if (goalRepository == null) {
        LaunchedEffect(Unit) { onNavigateBack() }
        return
    }
    val viewModel: GoalEditorViewModel = viewModel(
        factory = GoalEditorViewModel.factory(
            goalId = route.goalId,
            goalRepository = goalRepository,
            entryRepository = dependencies.entryRepository,
            plannedEntryRepository = dependencies.plannedEntryRepository,
            mealReminderStore = dependencies.mealReminderStore,
            goalAiParser = dependencies.goalAiParser,
            foodAutocompleteRepository = dependencies.foodAutocompleteRepository,
            mealBalanceEngine = dependencies.mealBalanceEngine,
            mealBalanceOverrideRepository = dependencies.mealBalanceOverrideRepository,
            signalEventCollector = dependencies.signalEventCollector,
            clock = dependencies.clock,
            zoneId = zoneId
        )
    )
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()

    LaunchedEffect(viewModel) {
        viewModel.events.collect { event ->
            when (event) {
                GoalEditorEvent.Saved,
                GoalEditorEvent.NotFound -> onNavigateBack()

                is GoalEditorEvent.Deleted -> {
                    handoffViewModel.setPendingDeletedGoal(event.goal)
                    onNavigateBack()
                }
            }
        }
    }

    GoalEditorScreen(
        uiState = uiState,
        callbacks = GoalEditorCallbacks(
            onQuickInputChange = viewModel::onQuickInputChange,
            onApplyQuickInput = viewModel::applyQuickInput,
            onParseWithGemma = viewModel::parseWithGemma,
            onCategoryChange = viewModel::onCategoryChange,
            onOperatorChange = viewModel::onOperatorChange,
            onTargetCountChange = viewModel::onTargetCountChange,
            onTargetUnitChange = viewModel::onTargetUnitChange,
            onPeriodChange = viewModel::onPeriodChange,
            onTogglePreparation = viewModel::onTogglePreparation,
            onSlotChange = viewModel::onSlotChange,
            onMaxDriftMinutesChange = viewModel::onMaxDriftMinutesChange,
            onEatingWindowRuleTypeChange = viewModel::onEatingWindowRuleTypeChange,
            onCutoffHourChange = viewModel::onCutoffHourChange,
            onMaxWindowHoursChange = viewModel::onMaxWindowHoursChange,
            onKeywordChange = viewModel::onKeywordChange,
            onKeywordFocusChanged = viewModel::onKeywordFocusChanged,
            onSelectKeywordSuggestion = viewModel::onSelectKeywordSuggestion,
            onItemTypeFilterChange = viewModel::onItemTypeFilterChange,
            onRequireFlagChange = viewModel::onRequireFlagChange,
            onPlateBalanceRuleTypeChange = viewModel::onPlateBalanceRuleTypeChange,
            onPlateBalanceCategoryChange = viewModel::onPlateBalanceCategoryChange,
            onPlateBalanceSlotChange = viewModel::onPlateBalanceSlotChange,
            onDurationPresetChange = viewModel::onDurationPresetChange,
            onCustomEndDateSelected = viewModel::onCustomEndDateSelected,
            onTitleChange = viewModel::onTitleChange,
            onMotivationNoteChange = viewModel::onMotivationNoteChange,
            onPinnedChange = viewModel::onPinnedChange,
            onSave = viewModel::save,
            onTogglePauseResume = viewModel::togglePauseResume,
            onArchive = viewModel::archive,
            onDelete = viewModel::delete,
            onRetryLoad = viewModel::retryLoad,
            onNavigateBack = onNavigateBack
        )
    )
}
