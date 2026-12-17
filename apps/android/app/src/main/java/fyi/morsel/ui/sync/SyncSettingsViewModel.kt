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
import fyi.morsel.data.sync.WebDavOAuthClient
import fyi.morsel.data.sync.WebDavOAuthDiscoveryResult
import fyi.morsel.data.sync.WebDavOAuthException
import fyi.morsel.data.sync.WebDavOAuthServerMetadata
import fyi.morsel.data.sync.WebDavOAuthSessionBus
import fyi.morsel.data.sync.WebDavOAuthTokenResult
import fyi.morsel.ui.sync.SyncSetupViewModel.Companion.toSetupError
import java.net.URI
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class SyncSettingsViewModel(
    private val preferencesStore: SyncPreferencesStore,
    private val syncEngine: SyncEngine?,
    private val syncScheduler: SyncScheduler?,
    private val syncKeyManager: SyncKeyManager?,
    private val syncPeerDao: SyncPeerDao?,
    private val syncLocalStateDao: SyncLocalStateDao?,
    private val syncBlobQueueDao: SyncBlobQueueDao?,
    private val deviceDisplayName: String,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val oauthClient: WebDavOAuthClient? = null,
    private val oauthSessionBus: WebDavOAuthSessionBus? = null,
    private val oauthRedirectUri: String = SyncSetupViewModel.DEFAULT_OAUTH_REDIRECT_URI
) : ViewModel() {

    private val oauthOwnerId = "sync-settings-${UUID.randomUUID()}"
    private var discoveredOAuth: WebDavOAuthServerMetadata? = null
    private var lastBrowserAuthUrl: String? = null

    private val fallbackEngineStatus = MutableStateFlow<SyncEngineStatus>(SyncEngineStatus.Idle)
    private val webDavHost = MutableStateFlow<String?>(null)
    private val selfDeviceId = MutableStateFlow("self")
    private val managementState = MutableStateFlow<SyncManagementState>(SyncManagementState.Idle)
    private val webDavDialogState = MutableStateFlow(WebDavEditDialogState())
    private val prefsLoaded = MutableStateFlow(false)
    private val initLoadError = MutableStateFlow(false)
    private val retryTrigger = MutableStateFlow(0L)

    @OptIn(ExperimentalCoroutinesApi::class)
    val uiState: StateFlow<SyncSettingsUiState> = retryTrigger.flatMapLatest {
        combine(
            preferencesStore.preferences,
            syncEngine?.status ?: fallbackEngineStatus,
            syncPeerDao?.observeAllPeers() ?: flowOf(emptyList()),
            syncLocalStateDao?.observeState() ?: flowOf(null),
            combine(
                syncBlobQueueDao?.observePendingCount() ?: flowOf(0),
                webDavHost,
                selfDeviceId,
                managementState,
                combine(webDavDialogState, prefsLoaded, initLoadError) { dialog, loaded, loadErr ->
                    Triple(dialog, loaded, loadErr)
                }
            ) { pending, host, selfId, mgmt, (dialog, loaded, loadErr) ->
                SettingsAuxState(pending, host, selfId, mgmt, dialog, loaded, loadErr)
            }
        ) { prefs, engineStatus, peers, localState, aux ->
            when {
                aux.loadError -> SyncSettingsUiState(isLoading = false, loadError = true)

                !aux.loaded -> SyncSettingsUiState(isLoading = true)

                else -> buildUiState(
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
            }
        }.catch { e ->
            if (e is CancellationException) throw e
            emit(SyncSettingsUiState(isLoading = false, loadError = true))
        }
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS),
        initialValue = SyncSettingsUiState(isLoading = true)
    )

    init {
        loadInitialMetadata()
        if (oauthSessionBus != null && oauthClient != null) {
            viewModelScope.launch {
                oauthSessionBus.pendingCallback.collect { entry ->
                    if (entry != null && entry.first == oauthOwnerId) {
                        handleWebDavOAuthCallback()
                    }
                }
            }
        }
    }

    fun onRetryLoad() {
        initLoadError.value = false
        prefsLoaded.value = false
        retryTrigger.update { it + 1L }
        loadInitialMetadata()
    }

    fun onRefreshMetadata() {
        viewModelScope.launch {
            try {
                preferencesStore.getPreferences()
                refreshHostMetadata()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Keep existing hub state visible if background refresh fails transiently.
            }
        }
    }

    fun onSyncNow() {
        viewModelScope.launch {
            try {
                val scheduler = syncScheduler
                if (scheduler != null) {
                    scheduler.syncNow()
                } else {
                    syncEngine?.runSyncCycle()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                managementState.value = SyncManagementState.Error(e.message ?: "Sync failed")
            }
        }
    }

    fun onCadenceSelected(cadence: SyncCadence) {
        viewModelScope.launch {
            try {
                val updated = preferencesStore.setCadence(cadence)
                syncScheduler?.refreshPeriodicSchedule(updated)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                managementState.value = SyncManagementState.Error(e.message ?: "Failed to update sync schedule")
            }
        }
    }

    fun onWifiOnlyPhotosChanged(enabled: Boolean) {
        viewModelScope.launch {
            try {
                val updated = preferencesStore.setWifiOnlyPhotos(enabled)
                syncScheduler?.refreshPeriodicSchedule(updated)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                managementState.value = SyncManagementState.Error(e.message ?: "Failed to update photo sync setting")
            }
        }
    }

    fun onOpenWebDavDialog() {
        clearWebDavOAuthState()
        val initialStage = if (oauthClient != null) WebDavAuthStage.URL_ONLY else WebDavAuthStage.BASIC_CREDENTIALS
        webDavDialogState.value = WebDavEditDialogState(visible = true, authStage = initialStage)
        viewModelScope.launch {
            val prefill = readWebDavPrefill()
            webDavDialogState.update { current ->
                if (!current.visible) {
                    current
                } else {
                    current.copy(
                        baseUrl = if (current.baseUrl.isEmpty()) prefill?.first.orEmpty() else current.baseUrl,
                        username = if (current.username.isEmpty()) prefill?.second.orEmpty() else current.username
                    )
                }
            }
        }
    }

    fun onDismissWebDavDialog() {
        clearWebDavOAuthState()
        webDavDialogState.value = WebDavEditDialogState()
    }

    fun onWebDavUrlChanged(value: String) {
        val resetStage = oauthClient != null && webDavDialogState.value.authStage != WebDavAuthStage.URL_ONLY
        if (resetStage) clearWebDavOAuthState()
        webDavDialogState.update {
            it.copy(
                baseUrl = value,
                authStage = if (resetStage) WebDavAuthStage.URL_ONLY else it.authStage,
                showBasicFallbackHint = if (resetStage) false else it.showBasicFallbackHint,
                oauthAwaitingCallback = if (resetStage) false else it.oauthAwaitingCallback,
                pendingBrowserAuthUrl = if (resetStage) null else it.pendingBrowserAuthUrl,
                setupError = null,
                vaultMismatch = false,
                genericFailure = false
            )
        }
    }

    fun onWebDavBrowserLaunchConsumed() {
        webDavDialogState.update { it.copy(pendingBrowserAuthUrl = null) }
    }

    fun onWebDavNoBrowserAvailable() {
        clearWebDavOAuthState()
        webDavDialogState.update {
            it.copy(
                authStage = WebDavAuthStage.BASIC_CREDENTIALS,
                showBasicFallbackHint = false,
                oauthAwaitingCallback = false,
                pendingBrowserAuthUrl = null,
                setupError = SyncSetupError.OAUTH_NO_BROWSER
            )
        }
    }

    fun onWebDavUsePasswordInstead() {
        clearWebDavOAuthState()
        webDavDialogState.update {
            it.copy(
                authStage = WebDavAuthStage.BASIC_CREDENTIALS,
                showBasicFallbackHint = false,
                oauthAwaitingCallback = false,
                pendingBrowserAuthUrl = null,
                setupError = null,
                vaultMismatch = false,
                genericFailure = false
            )
        }
    }

    fun onContinueWebDavUrl() {
        val client = oauthClient
        if (client == null) {
            onSaveWebDavCredentials()
            return
        }
        var snapshot: WebDavEditDialogState? = null
        webDavDialogState.update { current ->
            if (current.isTesting) return@update current
            val urlErr = SyncSetupViewModel.validateUrlInput(current.baseUrl)
            if (urlErr != null) return@update current.copy(setupError = urlErr)
            snapshot = current
            current.copy(isTesting = true, setupError = null, vaultMismatch = false, genericFailure = false)
        }
        val dialog = snapshot ?: return
        val trimmedUrl = dialog.baseUrl.trim()
        val host = runCatching { URI(trimmedUrl).host }.getOrNull().orEmpty()

        viewModelScope.launch {
            var completed = false
            try {
                when (val discovery = client.discover(trimmedUrl)) {
                    is WebDavOAuthDiscoveryResult.Supported -> {
                        discoveredOAuth = discovery.metadata
                        startWebDavBrowserAuth(client, discovery.metadata, trimmedUrl, host)
                    }

                    WebDavOAuthDiscoveryResult.NotSupported -> {
                        clearWebDavOAuthState()
                        webDavDialogState.update {
                            it.copy(
                                isTesting = false,
                                authStage = WebDavAuthStage.BASIC_CREDENTIALS,
                                showBasicFallbackHint = true,
                                connectedHost = host,
                                setupError = null
                            )
                        }
                    }

                    is WebDavOAuthDiscoveryResult.Failure -> {
                        webDavDialogState.update {
                            it.copy(isTesting = false, setupError = discovery.reason.toSetupError())
                        }
                    }
                }
                completed = true
            } catch (e: CancellationException) {
                throw e
            } catch (e: WebDavOAuthException) {
                webDavDialogState.update { it.copy(isTesting = false, setupError = e.kind.toSetupError()) }
                completed = true
            } catch (_: Exception) {
                webDavDialogState.update { it.copy(isTesting = false, setupError = SyncSetupError.NETWORK_ERROR) }
                completed = true
            } finally {
                if (!completed) webDavDialogState.update { it.copy(isTesting = false) }
            }
        }
    }

    fun onOpenWebDavBrowserAgain() {
        val existingUrl = lastBrowserAuthUrl
        if (existingUrl != null && webDavDialogState.value.oauthAwaitingCallback) {
            webDavDialogState.update {
                it.copy(
                    pendingBrowserAuthUrl = existingUrl,
                    browserLaunchNonce = it.browserLaunchNonce + 1,
                    setupError = null
                )
            }
            return
        }
        val client = oauthClient ?: return
        val metadata = discoveredOAuth
        if (metadata == null) {
            onContinueWebDavUrl()
            return
        }
        val dialog = webDavDialogState.value
        if (dialog.isTesting) return
        val trimmedUrl = dialog.baseUrl.trim()
        val host = runCatching { URI(trimmedUrl).host }.getOrNull().orEmpty()
        webDavDialogState.update { it.copy(isTesting = true, setupError = null) }
        viewModelScope.launch {
            var completed = false
            try {
                startWebDavBrowserAuth(client, metadata, trimmedUrl, host)
                completed = true
            } catch (e: CancellationException) {
                throw e
            } catch (e: WebDavOAuthException) {
                webDavDialogState.update { it.copy(isTesting = false, setupError = e.kind.toSetupError()) }
                completed = true
            } catch (_: Exception) {
                webDavDialogState.update { it.copy(isTesting = false, setupError = SyncSetupError.OAUTH_FAILED) }
                completed = true
            } finally {
                if (!completed) webDavDialogState.update { it.copy(isTesting = false) }
            }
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
        val engine = syncEngine ?: return
        var dialogSnapshot: WebDavEditDialogState? = null
        webDavDialogState.update { current ->
            if (current.isTesting) return@update current
            val urlErr = SyncSetupViewModel.validateUrlInput(current.baseUrl)
            if (urlErr != null) {
                return@update current.copy(setupError = urlErr)
            }
            dialogSnapshot = current
            current.copy(isTesting = true, setupError = null, vaultMismatch = false, genericFailure = false)
        }
        val dialog = dialogSnapshot ?: return

        viewModelScope.launch {
            var completed = false
            try {
                val creds = try {
                    SyncWebDavCredentials.fromStrings(dialog.baseUrl.trim(), dialog.username, dialog.passwordOrToken)
                } catch (_: IllegalArgumentException) {
                    webDavDialogState.update { it.copy(isTesting = false, setupError = SyncSetupError.INVALID_URL) }
                    completed = true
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
                    completed = true
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                webDavDialogState.update { it.copy(isTesting = false, genericFailure = true) }
                completed = true
            } finally {
                if (!completed) {
                    webDavDialogState.update { it.copy(isTesting = false) }
                }
            }
        }
    }

    fun onRemoveDevice(peerDeviceId: String) {
        val engine = syncEngine ?: return
        runManagementAction {
            engine.removeDevice(peerDeviceId)
            SyncManagementState.Idle
        }
    }

    fun onRekeyVault() {
        val engine = syncEngine ?: return
        runManagementAction {
            when (val result = engine.rekeyVault()) {
                is RekeyVaultResult.Rekeyed -> {
                    refreshHostMetadata()
                    SyncManagementState.RekeySucceeded
                }

                is RekeyVaultResult.PendingPhotosRemaining ->
                    SyncManagementState.RekeyPendingPhotos(result.pendingCount)

                is RekeyVaultResult.Failed -> SyncManagementState.Error(result.message)
            }
        }
    }

    fun onDownloadPendingPhotosThenRekey() {
        val engine = syncEngine ?: return
        runManagementAction {
            engine.downloadAllPendingPhotosIgnoringWifi()
            when (val result = engine.rekeyVault()) {
                is RekeyVaultResult.Rekeyed -> {
                    refreshHostMetadata()
                    SyncManagementState.RekeySucceeded
                }

                is RekeyVaultResult.PendingPhotosRemaining ->
                    SyncManagementState.RekeyPendingPhotos(result.pendingCount)

                is RekeyVaultResult.Failed -> SyncManagementState.Error(result.message)
            }
        }
    }

    fun onDismissManagementDialog() {
        if (managementState.value != SyncManagementState.Busy) {
            managementState.value = SyncManagementState.Idle
        }
    }

    fun onTurnOffSync() {
        val engine = syncEngine ?: return
        runManagementAction {
            withContext(ioDispatcher) { syncScheduler?.cancelAll() }
            engine.turnOffSync()
            webDavHost.value = null
            SyncManagementState.Idle
        }
    }

    fun onDeleteRemoteSyncData() {
        val engine = syncEngine ?: return
        runManagementAction {
            withContext(ioDispatcher) { syncScheduler?.cancelAll() }
            engine.deleteRemoteSyncData()
            webDavHost.value = null
            SyncManagementState.Idle
        }
    }

    public override fun onCleared() {
        clearWebDavOAuthState()
        webDavDialogState.value = WebDavEditDialogState()
    }

    private suspend fun startWebDavBrowserAuth(
        client: WebDavOAuthClient,
        metadata: WebDavOAuthServerMetadata,
        trimmedUrl: String,
        host: String
    ) {
        val request = client.startAuthorization(
            metadata = metadata,
            requestedBaseUrl = trimmedUrl,
            redirectUri = oauthRedirectUri,
            clientName = deviceDisplayName
        )
        oauthSessionBus?.registerPendingRequest(oauthOwnerId, request)
        lastBrowserAuthUrl = request.authorizationUrl
        webDavDialogState.update {
            it.copy(
                isTesting = false,
                authStage = WebDavAuthStage.OAUTH_PENDING,
                connectedHost = host,
                oauthAwaitingCallback = true,
                pendingBrowserAuthUrl = request.authorizationUrl,
                browserLaunchNonce = it.browserLaunchNonce + 1,
                setupError = null,
                vaultMismatch = false,
                genericFailure = false
            )
        }
    }

    private suspend fun handleWebDavOAuthCallback() {
        val client = oauthClient ?: return
        val engine = syncEngine ?: return
        val consumed = oauthSessionBus?.consumeForOwner(oauthOwnerId) ?: return
        val (request, callback) = consumed
        lastBrowserAuthUrl = null
        webDavDialogState.update {
            it.copy(
                isTesting = true,
                oauthAwaitingCallback = false,
                setupError = null,
                vaultMismatch = false,
                genericFailure = false
            )
        }

        var completed = false
        try {
            val tokenResult = request.use { activeReq -> client.exchangeCode(activeReq, callback) }
            when (tokenResult) {
                is WebDavOAuthTokenResult.Success -> {
                    tokenResult.credentials.use { oauthCreds ->
                        when (val result = engine.updateWebDavCredentials(oauthCreds)) {
                            UpdateCredentialsResult.Updated -> {
                                clearWebDavOAuthState()
                                webDavDialogState.value = WebDavEditDialogState()
                                refreshHostMetadata()
                            }

                            is UpdateCredentialsResult.ProbeFailed -> {
                                client.revokeGrant(oauthCreds)
                                webDavDialogState.update {
                                    it.copy(isTesting = false, setupError = result.failure.reason.toSetupError())
                                }
                            }

                            UpdateCredentialsResult.VaultMismatch -> {
                                client.revokeGrant(oauthCreds)
                                webDavDialogState.update { it.copy(isTesting = false, vaultMismatch = true) }
                            }

                            is UpdateCredentialsResult.Failed -> {
                                client.revokeGrant(oauthCreds)
                                webDavDialogState.update { it.copy(isTesting = false, genericFailure = true) }
                            }
                        }
                    }
                }

                is WebDavOAuthTokenResult.Failure -> {
                    webDavDialogState.update {
                        it.copy(
                            isTesting = false,
                            authStage = WebDavAuthStage.OAUTH_PENDING,
                            setupError = tokenResult.kind.toSetupError()
                        )
                    }
                }
            }
            completed = true
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            webDavDialogState.update { it.copy(isTesting = false, genericFailure = true) }
            completed = true
        } finally {
            if (!completed) webDavDialogState.update { it.copy(isTesting = false) }
        }
    }

    private fun clearWebDavOAuthState() {
        discoveredOAuth = null
        lastBrowserAuthUrl = null
        oauthSessionBus?.clearOwner(oauthOwnerId)
    }

    private fun loadInitialMetadata() {
        viewModelScope.launch {
            try {
                preferencesStore.getPreferences()
                refreshHostMetadata()
                initLoadError.value = false
                prefsLoaded.value = true
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                initLoadError.value = true
            }
        }
    }

    private fun runManagementAction(block: suspend () -> SyncManagementState) {
        var started = false
        managementState.update { current ->
            if (current == SyncManagementState.Busy) {
                current
            } else {
                started = true
                SyncManagementState.Busy
            }
        }
        if (!started) return

        viewModelScope.launch {
            var nextState: SyncManagementState = SyncManagementState.Idle
            try {
                nextState = block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                nextState = SyncManagementState.Error(e.message ?: "Operation failed")
            } finally {
                managementState.value = nextState
            }
        }
    }

    private suspend fun readWebDavPrefill(): Pair<String, String>? {
        val km = syncKeyManager ?: return null
        return withContext(ioDispatcher) {
            try {
                km.withBundle { bundle ->
                    val userChars = bundle.webDav.usernameCopy()
                    try {
                        bundle.webDav.baseUrl to String(userChars)
                    } finally {
                        userChars.fill('\u0000')
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
        }
    }

    private suspend fun refreshHostMetadata() {
        val km = syncKeyManager ?: return
        val metadata = withContext(ioDispatcher) {
            try {
                km.withBundle { bundle ->
                    val host = runCatching { URI(bundle.webDav.baseUrl).host }.getOrNull()
                    bundle.deviceId to host
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
        }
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
        val webDavDialog: WebDavEditDialogState,
        val loaded: Boolean,
        val loadError: Boolean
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
            deviceDisplayName: String,
            oauthClient: WebDavOAuthClient? = null,
            oauthSessionBus: WebDavOAuthSessionBus? = null,
            oauthRedirectUri: String = SyncSetupViewModel.DEFAULT_OAUTH_REDIRECT_URI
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
                    deviceDisplayName = deviceDisplayName,
                    oauthClient = oauthClient,
                    oauthSessionBus = oauthSessionBus,
                    oauthRedirectUri = oauthRedirectUri
                )
            }
        }
    }
}
