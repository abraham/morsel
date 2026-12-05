package fyi.morsel.ui.sync

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import fyi.morsel.AppDependencies
import fyi.morsel.data.sync.WebDavSyncStorage
import fyi.morsel.navigation.SyncPairDeviceRoute

@Composable
internal fun SyncPairDeviceDestination(
    route: SyncPairDeviceRoute,
    dependencies: AppDependencies,
    onUseRecoveryPhraseInstead: () -> Unit,
    onJoined: () -> Unit,
    onNavigateBack: () -> Unit
) {
    val storageFactory = dependencies.syncStorageFactory ?: { creds -> WebDavSyncStorage.create(creds) }
    val viewModel: SyncPairDeviceViewModel = viewModel(
        factory = SyncPairDeviceViewModel.factory(
            initialMode = route.mode,
            keyManager = dependencies.syncKeyManager,
            storageFactory = storageFactory,
            syncEngine = dependencies.syncEngine,
            syncScheduler = dependencies.syncScheduler,
            hasExistingUserData = {
                dependencies.entryRepository.hasAnyEntries() ||
                    (dependencies.plannedEntryRepository?.hasAnyPlannedEntries() == true) ||
                    (dependencies.goalRepository?.hasAnyGoals() == true)
            },
            oauthClient = dependencies.webDavOAuthClient,
            oauthSessionBus = dependencies.webDavOAuthSessionBus,
            oauthRedirectUri = dependencies.webDavOAuthRedirectUri,
            deviceDisplayName = dependencies.deviceDisplayName
        )
    )
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()

    LaunchedEffect(uiState.step) {
        if (uiState.step == SyncPairStep.JOINED) {
            onJoined()
        }
    }

    LaunchOAuthBrowserEffect(
        url = uiState.pendingBrowserAuthUrl,
        nonce = uiState.browserLaunchNonce,
        onLaunched = viewModel::onBrowserLaunchConsumed,
        onNoBrowser = viewModel::onNoBrowserAvailable
    )

    SyncPairDeviceScreen(
        uiState = uiState,
        hasCamera = dependencies.hasCamera,
        onToggleIncludePassword = viewModel::onToggleIncludePassword,
        onShowNewQrCode = viewModel::onShowNewQrCode,
        onQrCodeScanned = viewModel::onQrCodeScanned,
        onUsernameInputChanged = viewModel::onUsernameInputChanged,
        onPasswordInputChanged = viewModel::onPasswordInputChanged,
        onTogglePasswordVisibility = viewModel::onTogglePasswordVisibility,
        onStartOrRetryOAuthSignIn = viewModel::onStartOrRetryOAuthSignIn,
        onUsePasswordInstead = viewModel::onUsePasswordInstead,
        onSubmitPassword = viewModel::onSubmitPassword,
        onSelectJoinMode = viewModel::onSelectJoinMode,
        onConfirmJoin = viewModel::onConfirmJoin,
        onCancelJoin = viewModel::onCancelJoin,
        onUseRecoveryPhraseInstead = onUseRecoveryPhraseInstead,
        onNavigateBack = onNavigateBack
    )
}
