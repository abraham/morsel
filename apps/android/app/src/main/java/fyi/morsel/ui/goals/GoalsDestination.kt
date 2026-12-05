package fyi.morsel.ui.goals

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalLocale
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import fyi.morsel.AppDependencies
import fyi.morsel.navigation.LogHandoffViewModel
import java.time.ZoneId

@Composable
internal fun GoalsDestination(
    dependencies: AppDependencies,
    zoneId: ZoneId,
    timeRevision: Int,
    handoffViewModel: LogHandoffViewModel,
    onCreateGoal: () -> Unit,
    onEditGoal: (Long) -> Unit,
    onNavigateBack: () -> Unit
) {
    val goalRepository = dependencies.goalRepository
    if (goalRepository == null) {
        LaunchedEffect(Unit) { onNavigateBack() }
        return
    }
    val locale = LocalLocale.current.platformLocale
    val viewModel: GoalsViewModel = viewModel(
        factory = GoalsViewModel.factory(
            goalRepository = goalRepository,
            entryRepository = dependencies.entryRepository,
            plannedEntryRepository = dependencies.plannedEntryRepository,
            mealReminderStore = dependencies.mealReminderStore,
            mealBalanceEngine = dependencies.mealBalanceEngine,
            mealBalanceOverrideRepository = dependencies.mealBalanceOverrideRepository,
            signalEventCollector = dependencies.signalEventCollector,
            clock = dependencies.clock,
            zoneId = zoneId,
            locale = locale
        )
    )
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val pendingDeletedGoal by handoffViewModel.pendingDeletedGoal.collectAsStateWithLifecycle()

    SideEffect(viewModel, zoneId, locale, timeRevision) {
        viewModel.onTimeChanged(zoneId = zoneId, locale = locale)
    }

    SideEffect(pendingDeletedGoal) {
        if (pendingDeletedGoal == null) return@SideEffect
        val deleted = handoffViewModel.consumeDeletedGoal() ?: return@SideEffect
        viewModel.onGoalDeletedExternally(deleted)
    }

    GoalsScreen(
        uiState = uiState,
        callbacks = GoalsCallbacks(
            onCreateGoal = onCreateGoal,
            onCreateFromTemplate = viewModel::createFromTemplate,
            onEditGoal = onEditGoal,
            onTogglePinned = viewModel::togglePinned,
            onTogglePausedSection = viewModel::togglePausedSectionExpanded,
            onUndoDelete = viewModel::undoDelete,
            onDismissUndo = viewModel::dismissUndo,
            onDismissPinLimit = viewModel::dismissPinLimitMessage,
            onDismissActionError = viewModel::dismissActionError,
            onRetryLoad = viewModel::retryLoad,
            onNavigateBack = onNavigateBack
        )
    )
}
