package fyi.morsel.ui.sync

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import fyi.morsel.AppDependencies
import java.time.ZoneId

@Composable
internal fun SyncSettingsDestination(
    dependencies: AppDependencies,
    zoneId: ZoneId,
    onSetUpWebDav: () -> Unit,
    onJoinExistingVault: () -> Unit,
    onPairAnotherDevice: () -> Unit,
    onOpenRecoveryPhrase: () -> Unit,
    onNavigateBack: () -> Unit
) {
    val viewModel: SyncSettingsViewModel = viewModel(
        factory = SyncSettingsViewModel.factory(
            preferencesStore = dependencies.syncPreferencesStore,
            syncEngine = dependencies.syncEngine,
            syncScheduler = dependencies.syncScheduler,
            syncKeyManager = dependencies.syncKeyManager,
            syncPeerDao = dependencies.syncPeerDao,
            syncLocalStateDao = dependencies.syncLocalStateDao,
            syncBlobQueueDao = dependencies.syncBlobQueueDao,
            deviceDisplayName = dependencies.deviceDisplayName
        )
    )
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        viewModel.onRefreshMetadata()
    }

    val today = dependencies.clock.instant().atZone(zoneId).toLocalDate()
    SyncSettingsScreen(
        uiState = uiState,
        today = today,
        zoneId = zoneId,
        onSetUpWebDav = onSetUpWebDav,
        onJoinExistingVault = onJoinExistingVault,
        onSyncNow = viewModel::onSyncNow,
        onPairAnotherDevice = onPairAnotherDevice,
        onCadenceSelected = viewModel::onCadenceSelected,
        onWifiOnlyPhotosChanged = viewModel::onWifiOnlyPhotosChanged,
        onOpenWebDavServer = {},
        onOpenRecoveryPhrase = onOpenRecoveryPhrase,
        onRekeyVault = {},
        onTurnOffSync = {},
        onDeleteRemoteData = {},
        onNavigateBack = onNavigateBack
    )
}
