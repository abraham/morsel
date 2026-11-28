package fyi.morsel.ui.sync

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import fyi.morsel.data.db.SyncBlobQueueDao
import fyi.morsel.data.db.SyncLocalStateDao
import fyi.morsel.data.db.SyncPeerDao
import fyi.morsel.data.db.SyncPeerEntity
import fyi.morsel.data.sync.RekeyVaultResult
import fyi.morsel.data.sync.SyncCadence
import fyi.morsel.data.sync.SyncEngine
import fyi.morsel.data.sync.SyncEngineStatus
import fyi.morsel.data.sync.SyncKeyManager
import fyi.morsel.data.sync.SyncPauseReason
import fyi.morsel.data.sync.SyncPeerStatuses
import fyi.morsel.data.sync.SyncPreferences
import fyi.morsel.data.sync.SyncPreferencesStore
import fyi.morsel.data.sync.SyncScheduler
import fyi.morsel.data.sync.SyncWebDavCredentials
import fyi.morsel.data.sync.UpdateCredentialsResult
import fyi.morsel.ui.sync.SyncSetupViewModel.Companion.toSetupError
import java.net.URI
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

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
    val baseUrl: String = "",
    val username: String = "",
    val passwordOrToken: String = "",
    val passwordVisible: Boolean = false,
    val isTesting: Boolean = false,
    val setupError: SyncSetupError? = null,
    val vaultMismatch: Boolean = false,
    val genericFailure: Boolean = false
)

data class SyncSettingsUiState(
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

class SyncSettingsViewModel(
    private val preferencesStore: SyncPreferencesStore,
    private val syncEngine: SyncEngine?,
    private val syncScheduler: SyncScheduler?,
    private val syncKeyManager: SyncKeyManager?,
    private val syncPeerDao: SyncPeerDao?,
    private val syncLocalStateDao: SyncLocalStateDao?,
    private val syncBlobQueueDao: SyncBlobQueueDao?,
    private val deviceDisplayName: String
) : ViewModel() {

    private val fallbackEngineStatus = MutableStateFlow<SyncEngineStatus>(SyncEngineStatus.Idle)
    private val webDavHost = MutableStateFlow<String?>(null)
    private val selfDeviceId = MutableStateFlow("self")
    private val managementState = MutableStateFlow<SyncManagementState>(SyncManagementState.Idle)
    private val webDavDialogState = MutableStateFlow(WebDavEditDialogState())

    val uiState: StateFlow<SyncSettingsUiState> = combine(
        preferencesStore.preferences,
        syncEngine?.status ?: fallbackEngineStatus,
        syncPeerDao?.observeAllPeers() ?: flowOf(emptyList()),
        syncLocalStateDao?.observeState() ?: flowOf(null),
        combine(
            syncBlobQueueDao?.observePendingCount() ?: flowOf(0),
            webDavHost,
            selfDeviceId,
            managementState,
            webDavDialogState
        ) { pending, host, selfId, mgmt, dialog ->
            SettingsAuxState(pending, host, selfId, mgmt, dialog)
        }
    ) { prefs, engineStatus, peers, localState, aux ->
        buildUiState(
            prefs = prefs,
            engineStatus = engineStatus,
            peers = peers,
            lastSyncedAtMs = localState?.lastSyncedAt,
            pendingPhotos = aux.pendingPhotos,
            host = aux.host,
            selfId = aux.selfId,
            managementState = aux.managementState,
            webDavDialog = aux.webDavDialog
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS),
        initialValue = SyncSettingsUiState()
    )

    init {
        viewModelScope.launch {
            preferencesStore.getPreferences()
            refreshHostMetadata()
        }
    }

    fun onRefreshMetadata() {
        viewModelScope.launch {
            preferencesStore.getPreferences()
            refreshHostMetadata()
        }
    }

    fun onSyncNow() {
        viewModelScope.launch {
            val scheduler = syncScheduler
            if (scheduler != null) {
                scheduler.syncNow()
            } else {
                syncEngine?.runSyncCycle()
            }
        }
    }

    fun onCadenceSelected(cadence: SyncCadence) {
        viewModelScope.launch {
            val updated = preferencesStore.setCadence(cadence)
            syncScheduler?.refreshPeriodicSchedule(updated)
        }
    }

    fun onWifiOnlyPhotosChanged(enabled: Boolean) {
        viewModelScope.launch {
            val updated = preferencesStore.setWifiOnlyPhotos(enabled)
            syncScheduler?.refreshPeriodicSchedule(updated)
        }
    }

    fun onOpenWebDavDialog() {
        val prefill = runCatching {
            syncKeyManager?.withBundle { bundle ->
                val userChars = bundle.webDav.usernameCopy()
                try {
                    bundle.webDav.baseUrl to String(userChars)
                } finally {
                    userChars.fill('\u0000')
                }
            }
        }.getOrNull()
        webDavDialogState.value = WebDavEditDialogState(
            visible = true,
            baseUrl = prefill?.first.orEmpty(),
            username = prefill?.second.orEmpty(),
            passwordOrToken = ""
        )
    }

    fun onDismissWebDavDialog() {
        webDavDialogState.value = WebDavEditDialogState()
    }

    fun onWebDavUrlChanged(value: String) {
        webDavDialogState.update {
            it.copy(baseUrl = value, setupError = null, vaultMismatch = false, genericFailure = false)
        }
    }

    fun onWebDavUsernameChanged(value: String) {
        webDavDialogState.update {
            it.copy(username = value, setupError = null, vaultMismatch = false, genericFailure = false)
        }
    }

    fun onWebDavPasswordChanged(value: String) {
        webDavDialogState.update {
            it.copy(passwordOrToken = value, setupError = null, vaultMismatch = false, genericFailure = false)
        }
    }

    fun onToggleWebDavPasswordVisibility() {
        webDavDialogState.update { it.copy(passwordVisible = !it.passwordVisible) }
    }

    fun onSaveWebDavCredentials() {
        val dialog = webDavDialogState.value
        if (dialog.isTesting) return
        val engine = syncEngine ?: return

        val urlErr = SyncSetupViewModel.validateUrlInput(dialog.baseUrl)
        if (urlErr != null) {
            webDavDialogState.update { it.copy(setupError = urlErr) }
            return
        }

        webDavDialogState.update {
            it.copy(isTesting = true, setupError = null, vaultMismatch = false, genericFailure = false)
        }
        viewModelScope.launch {
            val creds = try {
                SyncWebDavCredentials.fromStrings(dialog.baseUrl.trim(), dialog.username, dialog.passwordOrToken)
            } catch (_: IllegalArgumentException) {
                webDavDialogState.update { it.copy(isTesting = false, setupError = SyncSetupError.INVALID_URL) }
                return@launch
            }
            creds.use { active ->
                when (val result = engine.updateWebDavCredentials(active)) {
                    UpdateCredentialsResult.Updated -> {
                        webDavDialogState.value = WebDavEditDialogState()
                        refreshHostMetadata()
                    }

                    is UpdateCredentialsResult.ProbeFailed -> {
                        webDavDialogState.update {
                            it.copy(isTesting = false, setupError = result.failure.reason.toSetupError())
                        }
                    }

                    UpdateCredentialsResult.VaultMismatch -> {
                        webDavDialogState.update { it.copy(isTesting = false, vaultMismatch = true) }
                    }

                    is UpdateCredentialsResult.Failed -> {
                        webDavDialogState.update { it.copy(isTesting = false, genericFailure = true) }
                    }
                }
            }
        }
    }

    fun onRemoveDevice(peerDeviceId: String) {
        val engine = syncEngine ?: return
        managementState.value = SyncManagementState.Busy
        viewModelScope.launch {
            engine.removeDevice(peerDeviceId)
            managementState.value = SyncManagementState.Idle
        }
    }

    fun onRekeyVault() {
        val engine = syncEngine ?: return
        managementState.value = SyncManagementState.Busy
        viewModelScope.launch {
            when (val result = engine.rekeyVault()) {
                is RekeyVaultResult.Rekeyed -> {
                    refreshHostMetadata()
                    managementState.value = SyncManagementState.RekeySucceeded
                }

                is RekeyVaultResult.PendingPhotosRemaining -> {
                    managementState.value = SyncManagementState.RekeyPendingPhotos(result.pendingCount)
                }

                is RekeyVaultResult.Failed -> {
                    managementState.value = SyncManagementState.Error(result.message)
                }
            }
        }
    }

    fun onDownloadPendingPhotosThenRekey() {
        val engine = syncEngine ?: return
        managementState.value = SyncManagementState.Busy
        viewModelScope.launch {
            engine.downloadAllPendingPhotosIgnoringWifi()
            when (val result = engine.rekeyVault()) {
                is RekeyVaultResult.Rekeyed -> {
                    refreshHostMetadata()
                    managementState.value = SyncManagementState.RekeySucceeded
                }

                is RekeyVaultResult.PendingPhotosRemaining -> {
                    managementState.value = SyncManagementState.RekeyPendingPhotos(result.pendingCount)
                }

                is RekeyVaultResult.Failed -> {
                    managementState.value = SyncManagementState.Error(result.message)
                }
            }
        }
    }

    fun onDismissManagementDialog() {
        managementState.value = SyncManagementState.Idle
    }

    fun onTurnOffSync() {
        val engine = syncEngine ?: return
        managementState.value = SyncManagementState.Busy
        viewModelScope.launch {
            syncScheduler?.cancelAll()
            engine.turnOffSync()
            webDavHost.value = null
            managementState.value = SyncManagementState.Idle
        }
    }

    fun onDeleteRemoteSyncData() {
        val engine = syncEngine ?: return
        managementState.value = SyncManagementState.Busy
        viewModelScope.launch {
            syncScheduler?.cancelAll()
            engine.deleteRemoteSyncData()
            webDavHost.value = null
            managementState.value = SyncManagementState.Idle
        }
    }

    public override fun onCleared() {
        webDavDialogState.value = WebDavEditDialogState()
    }

    private fun refreshHostMetadata() {
        val km = syncKeyManager ?: return
        val metadata = runCatching {
            km.withBundle { bundle ->
                val host = runCatching { URI(bundle.webDav.baseUrl).host }.getOrNull()
                bundle.deviceId to host
            }
        }.getOrNull()
        if (metadata != null) {
            selfDeviceId.value = metadata.first
            webDavHost.value = metadata.second
        } else {
            webDavHost.value = null
        }
    }

    private fun buildUiState(
        prefs: SyncPreferences,
        engineStatus: SyncEngineStatus,
        peers: List<SyncPeerEntity>,
        lastSyncedAtMs: Long?,
        pendingPhotos: Int,
        host: String?,
        selfId: String,
        managementState: SyncManagementState,
        webDavDialog: WebDavEditDialogState
    ): SyncSettingsUiState {
        if (!prefs.enabled) {
            return SyncSettingsUiState(
                enabled = false,
                hubStatus = SyncHubStatus.Off,
                cadence = prefs.cadence,
                wifiOnlyPhotos = prefs.wifiOnlyPhotos,
                managementState = managementState
            )
        }

        val hubStatus: SyncHubStatus
        var checkDeviceClock = false
        var peerClockAhead = false
        var effectiveSyncedAt = lastSyncedAtMs

        when (engineStatus) {
            SyncEngineStatus.Syncing -> {
                hubStatus = SyncHubStatus.Syncing
            }

            is SyncEngineStatus.Synced -> {
                effectiveSyncedAt = engineStatus.syncedAtEpochMs
                checkDeviceClock = engineStatus.checkDeviceClockWarning
                peerClockAhead = engineStatus.peerClockAheadWarning
                hubStatus = if (engineStatus.readOnlyMode) {
                    SyncHubStatus.UpdateRequired
                } else {
                    SyncHubStatus.Synced(syncedAtEpochMs = engineStatus.syncedAtEpochMs)
                }
            }

            is SyncEngineStatus.Paused -> {
                hubStatus = SyncHubStatus.Paused(engineStatus.reason)
            }

            is SyncEngineStatus.Error -> {
                hubStatus = SyncHubStatus.Error(engineStatus.message)
            }

            SyncEngineStatus.Idle -> {
                hubStatus = SyncHubStatus.Synced(syncedAtEpochMs = lastSyncedAtMs)
            }
        }

        val activePeers = peers
            .filter { it.status == SyncPeerStatuses.ACTIVE && it.deviceId != selfId }
            .map { peer ->
                SyncPairedDeviceItem(
                    deviceId = peer.deviceId,
                    displayName = peer.displayName,
                    isThisDevice = false,
                    lastSyncedAtEpochMs = peer.lastSeenAt
                )
            }
        val allDevices = buildList {
            add(
                SyncPairedDeviceItem(
                    deviceId = selfId,
                    displayName = deviceDisplayName,
                    isThisDevice = true,
                    lastSyncedAtEpochMs = effectiveSyncedAt
                )
            )
            addAll(activePeers)
        }

        return SyncSettingsUiState(
            enabled = true,
            hubStatus = hubStatus,
            webDavHost = host,
            cadence = prefs.cadence,
            wifiOnlyPhotos = prefs.wifiOnlyPhotos,
            recoveryPhraseBackedUp = prefs.recoveryPhraseBackedUp,
            pendingPhotoCount = pendingPhotos,
            checkDeviceClockWarning = checkDeviceClock,
            peerClockAheadWarning = peerClockAhead,
            pairedDevices = allDevices,
            managementState = managementState,
            webDavDialog = webDavDialog
        )
    }

    private data class SettingsAuxState(
        val pendingPhotos: Int,
        val host: String?,
        val selfId: String,
        val managementState: SyncManagementState,
        val webDavDialog: WebDavEditDialogState
    )

    companion object {
        private const val STOP_TIMEOUT_MS = 5_000L

        fun factory(
            preferencesStore: SyncPreferencesStore,
            syncEngine: SyncEngine?,
            syncScheduler: SyncScheduler?,
            syncKeyManager: SyncKeyManager?,
            syncPeerDao: SyncPeerDao?,
            syncLocalStateDao: SyncLocalStateDao?,
            syncBlobQueueDao: SyncBlobQueueDao?,
            deviceDisplayName: String
        ): ViewModelProvider.Factory = viewModelFactory {
            initializer {
                SyncSettingsViewModel(
                    preferencesStore = preferencesStore,
                    syncEngine = syncEngine,
                    syncScheduler = syncScheduler,
                    syncKeyManager = syncKeyManager,
                    syncPeerDao = syncPeerDao,
                    syncLocalStateDao = syncLocalStateDao,
                    syncBlobQueueDao = syncBlobQueueDao,
                    deviceDisplayName = deviceDisplayName
                )
            }
        }
    }
}
