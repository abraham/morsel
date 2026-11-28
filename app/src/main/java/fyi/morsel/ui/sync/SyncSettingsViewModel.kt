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
import fyi.morsel.data.sync.SyncCadence
import fyi.morsel.data.sync.SyncEngine
import fyi.morsel.data.sync.SyncEngineStatus
import fyi.morsel.data.sync.SyncKeyManager
import fyi.morsel.data.sync.SyncPauseReason
import fyi.morsel.data.sync.SyncPeerStatuses
import fyi.morsel.data.sync.SyncPreferences
import fyi.morsel.data.sync.SyncPreferencesStore
import fyi.morsel.data.sync.SyncScheduler
import java.net.URI
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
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
    val pairedDevices: List<SyncPairedDeviceItem> = emptyList()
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

    val uiState: StateFlow<SyncSettingsUiState> = combine(
        preferencesStore.preferences,
        syncEngine?.status ?: fallbackEngineStatus,
        syncPeerDao?.observeAllPeers() ?: flowOf(emptyList()),
        syncLocalStateDao?.observeState() ?: flowOf(null),
        combine(
            syncBlobQueueDao?.observePendingCount() ?: flowOf(0),
            webDavHost,
            selfDeviceId
        ) { pending, host, selfId -> Triple(pending, host, selfId) }
    ) { prefs, engineStatus, peers, localState, (pendingPhotos, host, selfId) ->
        buildUiState(
            prefs = prefs,
            engineStatus = engineStatus,
            peers = peers,
            lastSyncedAtMs = localState?.lastSyncedAt,
            pendingPhotos = pendingPhotos,
            host = host,
            selfId = selfId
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
        selfId: String
    ): SyncSettingsUiState {
        if (!prefs.enabled) {
            return SyncSettingsUiState(
                enabled = false,
                hubStatus = SyncHubStatus.Off,
                cadence = prefs.cadence,
                wifiOnlyPhotos = prefs.wifiOnlyPhotos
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
            pairedDevices = allDevices
        )
    }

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
