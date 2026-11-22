package fyi.morsel.ui.signals

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import fyi.morsel.AppDependencies
import java.time.ZoneId

@Composable
internal fun SignalsDestination(
    dependencies: AppDependencies,
    zoneId: ZoneId,
    timeRevision: Int,
    onNavigateBack: () -> Unit
) {
    val viewModel: SignalsViewModel = viewModel(
        factory = SignalsViewModel.factory(
            entryRepository = dependencies.entryRepository,
            signalEventRepository = dependencies.signalEventRepository,
            savedPlaceRepository = dependencies.savedPlaceRepository,
            mealReminderStore = dependencies.mealReminderStore,
            signalsPreferencesStore = dependencies.signalsPreferencesStore,
            clock = dependencies.clock,
            zoneId = zoneId
        )
    )
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()

    LaunchedEffect(viewModel, zoneId, timeRevision) {
        viewModel.onTimeChanged(zoneId)
    }

    SignalsScreen(
        uiState = uiState,
        callbacks = SignalsCallbacks(
            onSelectWindowDays = viewModel::selectWindowDays,
            onActionCollectionChange = viewModel::setActionCollectionEnabled,
            onLateNightHourChange = viewModel::setLateNightHour,
            onClearRecordedActions = viewModel::clearRecordedActions,
            onNavigateBack = onNavigateBack
        )
    )
}
