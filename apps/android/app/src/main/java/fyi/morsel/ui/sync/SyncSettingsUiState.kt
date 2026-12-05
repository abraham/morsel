package fyi.morsel.ui.sync

import fyi.morsel.data.sync.SyncCadence
import fyi.morsel.data.sync.SyncPauseReason

sealed interface SyncHubStatus {
    data object Off : SyncHubStatus
    data object Syncing : SyncHubStatus
    data class Synced(val syncedAtEpochMs: Long?) : SyncHubStatus
    data object UpdateRequired : SyncHubStatus
    data class Error(val detail: String?) : SyncHubStatus
    data class Paused(val reason: SyncPauseReason) : SyncHubStatus
}

data class SyncPairedDeviceItem(
    val deviceId: String,
    val displayName: String,
    val isThisDevice: Boolean,
    val lastSyncedAtEpochMs: Long?
)

sealed interface SyncManagementState {
    data object Idle : SyncManagementState
    data object Busy : SyncManagementState
    data class RekeyPendingPhotos(val pendingCount: Int) : SyncManagementState
    data object RekeySucceeded : SyncManagementState
    data class Error(val message: String) : SyncManagementState
}

data class WebDavEditDialogState(
    val visible: Boolean = false,
    val authStage: WebDavAuthStage = WebDavAuthStage.URL_ONLY,
    val baseUrl: String = "",
    val username: String = "",
    val passwordOrToken: String = "",
    val passwordVisible: Boolean = false,
    val showBasicFallbackHint: Boolean = false,
    val oauthAwaitingCallback: Boolean = false,
    val pendingBrowserAuthUrl: String? = null,
    val browserLaunchNonce: Int = 0,
    val connectedHost: String? = null,
    val isTesting: Boolean = false,
    val setupError: SyncSetupError? = null,
    val vaultMismatch: Boolean = false,
    val genericFailure: Boolean = false
)

data class SyncSettingsUiState(
    val isLoading: Boolean = false,
    val loadError: Boolean = false,
    val enabled: Boolean = false,
    val hubStatus: SyncHubStatus = SyncHubStatus.Off,
    val webDavHost: String? = null,
    val cadence: SyncCadence = SyncCadence.EVERY_6_HOURS,
    val wifiOnlyPhotos: Boolean = true,
    val recoveryPhraseBackedUp: Boolean = false,
    val pendingPhotoCount: Int = 0,
    val checkDeviceClockWarning: Boolean = false,
    val peerClockAheadWarning: Boolean = false,
    val pairedDevices: List<SyncPairedDeviceItem> = emptyList(),
    val managementState: SyncManagementState = SyncManagementState.Idle,
    val webDavDialog: WebDavEditDialogState = WebDavEditDialogState()
)
