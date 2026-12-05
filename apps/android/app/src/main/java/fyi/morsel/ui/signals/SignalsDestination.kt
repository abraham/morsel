package fyi.morsel.ui.signals

import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalLocale
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import fyi.morsel.AppDependencies
import java.time.ZoneId

@Composable
internal fun SignalsDestination(
    dependencies: AppDependencies,
    zoneId: ZoneId,
    timeRevision: Int,
    onOpenGoals: () -> Unit,
    onNavigateBack: () -> Unit
) {
    val locale = LocalLocale.current.platformLocale
    val viewModel: SignalsViewModel = viewModel(
        factory = SignalsViewModel.factory(
            entryRepository = dependencies.entryRepository,
            signalEventRepository = dependencies.signalEventRepository,
            savedPlaceRepository = dependencies.savedPlaceRepository,
            mealReminderStore = dependencies.mealReminderStore,
            signalsPreferencesStore = dependencies.signalsPreferencesStore,
            goalRepository = dependencies.goalRepository,
            plannedEntryRepository = dependencies.plannedEntryRepository,
            mealBalanceEngine = dependencies.mealBalanceEngine,
            mealBalanceOverrideRepository = dependencies.mealBalanceOverrideRepository,
            clock = dependencies.clock,
            zoneId = zoneId,
            locale = locale
        )
    )
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()

    SideEffect(viewModel, zoneId, locale, timeRevision) {
        viewModel.onTimeChanged(zoneId = zoneId, locale = locale)
    }

    SignalsScreen(
        uiState = uiState,
        callbacks = SignalsCallbacks(
            onSelectWindowDays = viewModel::selectWindowDays,
            onActionCollectionChange = viewModel::setActionCollectionEnabled,
            onLateNightHourChange = viewModel::setLateNightHour,
            onClearRecordedActions = viewModel::clearRecordedActions,
            onDismissActionError = viewModel::dismissActionError,
            onRetryLoad = viewModel::retryLoad,
            onOpenGoals = if (dependencies.goalRepository != null) onOpenGoals else null,
            onNavigateBack = onNavigateBack
        )
    )
}
