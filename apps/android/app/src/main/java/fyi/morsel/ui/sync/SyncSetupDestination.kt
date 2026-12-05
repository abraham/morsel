package fyi.morsel.ui.sync

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import fyi.morsel.AppDependencies
import fyi.morsel.data.sync.WebDavSyncStorage

@Composable
internal fun SyncSetupDestination(
    dependencies: AppDependencies,
    onBackupRecoveryPhrase: () -> Unit,
    onPairAnotherDevice: () -> Unit,
    onJoinWithRecoveryPhrase: () -> Unit,
    onJoinWithQrCode: () -> Unit,
    onDone: () -> Unit,
    onNavigateBack: () -> Unit
) {
    val storageFactory = dependencies.syncStorageFactory ?: { creds -> WebDavSyncStorage.create(creds) }
    val viewModel: SyncSetupViewModel = viewModel(
        factory = SyncSetupViewModel.factory(
            storageFactory = storageFactory,
            syncEngine = dependencies.syncEngine,
            syncScheduler = dependencies.syncScheduler,
            oauthClient = dependencies.webDavOAuthClient,
            oauthSessionBus = dependencies.webDavOAuthSessionBus,
            oauthRedirectUri = dependencies.webDavOAuthRedirectUri,
            deviceDisplayName = dependencies.deviceDisplayName
        )
    )
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()

    LaunchOAuthBrowserEffect(
        url = uiState.pendingBrowserAuthUrl,
        nonce = uiState.browserLaunchNonce,
        onLaunched = viewModel::onBrowserLaunchConsumed,
        onNoBrowser = viewModel::onNoBrowserAvailable
    )

    SyncSetupScreen(
        uiState = uiState,
        onBaseUrlChanged = viewModel::onBaseUrlChanged,
        onUsernameChanged = viewModel::onUsernameChanged,
        onPasswordChanged = viewModel::onPasswordChanged,
        onTogglePasswordVisibility = viewModel::onTogglePasswordVisibility,
        onContinueWithUrl = viewModel::onContinueWithUrl,
        onOpenBrowserAgain = viewModel::onOpenBrowserAgain,
        onUsePasswordInstead = viewModel::onUsePasswordInstead,
        onTestConnection = viewModel::onTestConnection,
        onCreateVault = viewModel::onCreateVault,
        onChangeServer = viewModel::onChangeServer,
        onBackupRecoveryPhrase = onBackupRecoveryPhrase,
        onPairAnotherDevice = onPairAnotherDevice,
        onJoinWithRecoveryPhrase = onJoinWithRecoveryPhrase,
        onJoinWithQrCode = onJoinWithQrCode,
        onDone = onDone,
        onNavigateBack = onNavigateBack
    )
}
