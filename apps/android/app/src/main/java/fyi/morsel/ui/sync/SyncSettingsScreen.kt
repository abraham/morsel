package fyi.morsel.ui.sync

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import fyi.morsel.R
import fyi.morsel.data.sync.SyncCadence
import fyi.morsel.ui.common.MaxContentWidth
import fyi.morsel.ui.common.MorselDelayedLoadingIndicator
import fyi.morsel.ui.common.MorselLoadErrorState
import fyi.morsel.ui.common.morselScaffoldWindowInsets
import java.time.LocalDate
import java.time.ZoneId

@Composable
fun SyncSettingsScreen(
    uiState: SyncSettingsUiState,
    today: LocalDate,
    zoneId: ZoneId,
    onSetUpWebDav: () -> Unit,
    onJoinExistingVault: () -> Unit,
    onSyncNow: () -> Unit,
    onPairAnotherDevice: () -> Unit,
    onCadenceSelected: (SyncCadence) -> Unit,
    onWifiOnlyPhotosChanged: (Boolean) -> Unit,
    onOpenWebDavServer: () -> Unit,
    onOpenRecoveryPhrase: () -> Unit,
    onRekeyVault: () -> Unit,
    onTurnOffSync: () -> Unit,
    onDeleteRemoteData: () -> Unit,
    onNavigateBack: () -> Unit,
    modifier: Modifier = Modifier,
    onRemoveDevice: (String) -> Unit = {},
    onWebDavUrlChanged: (String) -> Unit = {},
    onWebDavUsernameChanged: (String) -> Unit = {},
    onWebDavPasswordChanged: (String) -> Unit = {},
    onToggleWebDavPasswordVisibility: () -> Unit = {},
    onSaveWebDavCredentials: () -> Unit = {},
    onDismissWebDavDialog: () -> Unit = {},
    onContinueWebDavUrl: () -> Unit = onSaveWebDavCredentials,
    onOpenWebDavBrowserAgain: () -> Unit = {},
    onWebDavUsePasswordInstead: () -> Unit = {},
    onDownloadPendingPhotosThenRekey: () -> Unit = {},
    onDismissManagementDialog: () -> Unit = {},
    onRetryLoad: () -> Unit = {}
) {
    var showCadenceDialog by rememberSaveable { mutableStateOf(false) }
    var removeDeviceCandidate by remember { mutableStateOf<SyncPairedDeviceItem?>(null) }
    var removeConfirmStep by rememberSaveable { mutableIntStateOf(0) }
    var rekeyConfirmStep by rememberSaveable { mutableIntStateOf(0) }
    var showTurnOffDialog by rememberSaveable { mutableStateOf(false) }
    var deleteRemoteConfirmStep by rememberSaveable { mutableIntStateOf(0) }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        contentWindowInsets = morselScaffoldWindowInsets(),
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = stringResource(R.string.settings_sync_title),
                        style = MaterialTheme.typography.titleLarge
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.action_navigate_back)
                        )
                    }
                }
            )
        }
    ) { innerPadding ->
        when {
            uiState.isLoading -> {
                MorselDelayedLoadingIndicator(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding)
                )
            }

            uiState.loadError -> {
                MorselLoadErrorState(
                    onRetry = onRetryLoad,
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding)
                )
            }

            else -> {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding)
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp, vertical = 16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .widthIn(max = MaxContentWidth),
                        verticalArrangement = Arrangement.spacedBy(16.dp)
                    ) {
                        if (!uiState.enabled) {
                            SyncOffContent(
                                onSetUpWebDav = onSetUpWebDav,
                                onJoinExistingVault = onJoinExistingVault
                            )
                        } else {
                            SyncStatusCard(
                                uiState = uiState,
                                today = today,
                                zoneId = zoneId,
                                onSyncNow = onSyncNow,
                                onPairAnotherDevice = onPairAnotherDevice,
                                onJoinExistingVault = onJoinExistingVault
                            )

                            if (uiState.checkDeviceClockWarning) {
                                ClockWarningCard(
                                    title = stringResource(R.string.sync_hub_clock_warning_device_title),
                                    body = stringResource(R.string.sync_hub_clock_warning_device_body)
                                )
                            }
                            if (uiState.peerClockAheadWarning) {
                                ClockWarningCard(
                                    title = stringResource(R.string.sync_hub_clock_warning_peer_title),
                                    body = stringResource(R.string.sync_hub_clock_warning_peer_body)
                                )
                            }

                            PairedDevicesSection(
                                devices = uiState.pairedDevices,
                                today = today,
                                zoneId = zoneId,
                                onRequestRemoveDevice = { device ->
                                    removeDeviceCandidate = device
                                    removeConfirmStep = 1
                                }
                            )

                            SyncOptionsSection(
                                cadence = uiState.cadence,
                                wifiOnlyPhotos = uiState.wifiOnlyPhotos,
                                webDavHost = uiState.webDavHost,
                                onOpenCadencePicker = { showCadenceDialog = true },
                                onWifiOnlyPhotosChanged = onWifiOnlyPhotosChanged,
                                onOpenWebDavServer = onOpenWebDavServer
                            )

                            RecoveryAndSafetySection(
                                recoveryPhraseBackedUp = uiState.recoveryPhraseBackedUp,
                                onOpenRecoveryPhrase = onOpenRecoveryPhrase,
                                onRekeyVault = { rekeyConfirmStep = 1 },
                                onTurnOffSync = { showTurnOffDialog = true },
                                onDeleteRemoteData = { deleteRemoteConfirmStep = 1 }
                            )
                        }
                    }
                }
            }
        }
    }

    SyncSettingsDialogs(
        uiState = uiState,
        showCadenceDialog = showCadenceDialog,
        onDismissCadenceDialog = { showCadenceDialog = false },
        onCadenceSelected = onCadenceSelected,
        removeDeviceCandidate = removeDeviceCandidate,
        removeConfirmStep = removeConfirmStep,
        onAdvanceRemoveConfirm = { removeConfirmStep = 2 },
        onDismissRemoveConfirm = {
            removeDeviceCandidate = null
            removeConfirmStep = 0
        },
        onConfirmRemoveDevice = onRemoveDevice,
        rekeyConfirmStep = rekeyConfirmStep,
        onAdvanceRekeyConfirm = { rekeyConfirmStep = 2 },
        onDismissRekeyConfirm = { rekeyConfirmStep = 0 },
        onConfirmRekeyVault = onRekeyVault,
        showTurnOffDialog = showTurnOffDialog,
        onDismissTurnOffDialog = { showTurnOffDialog = false },
        onConfirmTurnOffSync = onTurnOffSync,
        deleteRemoteConfirmStep = deleteRemoteConfirmStep,
        onAdvanceDeleteRemoteConfirm = { deleteRemoteConfirmStep = 2 },
        onDismissDeleteRemoteConfirm = { deleteRemoteConfirmStep = 0 },
        onConfirmDeleteRemoteData = onDeleteRemoteData,
        onOpenRecoveryPhrase = onOpenRecoveryPhrase,
        onDownloadPendingPhotosThenRekey = onDownloadPendingPhotosThenRekey,
        onDismissManagementDialog = onDismissManagementDialog,
        onWebDavUrlChanged = onWebDavUrlChanged,
        onWebDavUsernameChanged = onWebDavUsernameChanged,
        onWebDavPasswordChanged = onWebDavPasswordChanged,
        onToggleWebDavPasswordVisibility = onToggleWebDavPasswordVisibility,
        onContinueWebDavUrl = onContinueWebDavUrl,
        onOpenWebDavBrowserAgain = onOpenWebDavBrowserAgain,
        onWebDavUsePasswordInstead = onWebDavUsePasswordInstead,
        onSaveWebDavCredentials = onSaveWebDavCredentials,
        onDismissWebDavDialog = onDismissWebDavDialog
    )
}
