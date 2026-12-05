package fyi.morsel.ui.sync

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import fyi.morsel.AppDependencies
import fyi.morsel.data.sync.WebDavSyncStorage
import fyi.morsel.navigation.SyncRecoveryPhraseRoute

@Composable
internal fun SyncRecoveryPhraseDestination(
    route: SyncRecoveryPhraseRoute,
    dependencies: AppDependencies,
    onDone: () -> Unit,
    onRestored: () -> Unit,
    onNavigateBack: () -> Unit
) {
    val storageFactory = dependencies.syncStorageFactory ?: { creds -> WebDavSyncStorage.create(creds) }
    val viewModel: SyncRecoveryPhraseViewModel = viewModel(
        factory = SyncRecoveryPhraseViewModel.factory(
            initialMode = route.mode,
            keyManager = dependencies.syncKeyManager,
            preferencesStore = dependencies.syncPreferencesStore,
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
        if (uiState.step == SyncRecoveryPhraseStep.RESTORED) {
            onRestored()
        }
    }

    LaunchOAuthBrowserEffect(
        url = uiState.pendingBrowserAuthUrl,
        nonce = uiState.browserLaunchNonce,
        onLaunched = viewModel::onBrowserLaunchConsumed,
        onNoBrowser = viewModel::onNoBrowserAvailable
    )

    SyncRecoveryPhraseScreen(
        uiState = uiState,
        onStartVerify3Words = viewModel::onStartVerify3Words,
        onQuizAnswerChanged = viewModel::onQuizAnswerChanged,
        onSubmitQuiz = viewModel::onSubmitQuiz,
        onBackToViewWords = viewModel::onBackToViewWords,
        onBaseUrlChanged = viewModel::onBaseUrlChanged,
        onUsernameChanged = viewModel::onUsernameChanged,
        onPasswordChanged = viewModel::onPasswordChanged,
        onTogglePasswordVisibility = viewModel::onTogglePasswordVisibility,
        onContinueWithUrlForRestore = viewModel::onContinueWithUrlForRestore,
        onOpenBrowserAgainForRestore = viewModel::onOpenBrowserAgainForRestore,
        onUsePasswordInstead = viewModel::onUsePasswordInstead,
        onConnectServerForRestore = viewModel::onConnectServerForRestore,
        onPhraseInputChanged = viewModel::onPhraseInputChanged,
        onSuggestionSelected = viewModel::onSuggestionSelected,
        onVerifyPhrase = viewModel::onVerifyPhrase,
        onSelectJoinMode = viewModel::onSelectJoinMode,
        onConfirmRestoreJoin = viewModel::onConfirmRestoreJoin,
        onCancelRestore = viewModel::onCancelRestore,
        onRetryLoadWords = viewModel::onRetryLoadWords,
        onDone = onDone,
        onNavigateBack = onNavigateBack
    )
}
