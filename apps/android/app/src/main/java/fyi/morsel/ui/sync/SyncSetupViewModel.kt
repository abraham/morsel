package fyi.morsel.ui.sync

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import fyi.morsel.data.sync.CreateVaultResult
import fyi.morsel.data.sync.SyncEngine
import fyi.morsel.data.sync.SyncProbeFailureReason
import fyi.morsel.data.sync.SyncProbeResult
import fyi.morsel.data.sync.SyncScheduler
import fyi.morsel.data.sync.SyncStorage
import fyi.morsel.data.sync.SyncStoragePaths
import fyi.morsel.data.sync.SyncVaultPointer
import fyi.morsel.data.sync.SyncWebDavCredentials
import fyi.morsel.data.sync.WebDavOAuthClient
import fyi.morsel.data.sync.WebDavOAuthDiscoveryResult
import fyi.morsel.data.sync.WebDavOAuthException
import fyi.morsel.data.sync.WebDavOAuthServerMetadata
import fyi.morsel.data.sync.WebDavOAuthSessionBus
import fyi.morsel.data.sync.WebDavOAuthTokenResult
import java.io.IOException
import java.net.URI
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class SyncSetupStep {
    CONNECT,
    CREATE_READY,
    EXISTING_VAULT_FOUND,
    CREATED
}

enum class SyncSetupError {
    HTTPS_REQUIRED,
    INVALID_URL,
    EMBEDDED_CREDENTIALS,
    CERTIFICATE_ERROR,
    AUTH_FAILED,
    NOT_FOUND,
    READ_ONLY,
    REDIRECT_REJECTED,
    NETWORK_ERROR,
    SERVER_ERROR,
    CREATE_FAILED,
    OAUTH_CANCELLED,
    OAUTH_FAILED,
    OAUTH_NO_BROWSER,
    OAUTH_RATE_LIMITED
}

data class SyncSetupUiState(
    val step: SyncSetupStep = SyncSetupStep.CONNECT,
    val authStage: WebDavAuthStage = WebDavAuthStage.URL_ONLY,
    val baseUrl: String = "",
    val username: String = "",
    val passwordOrToken: String = "",
    val passwordVisible: Boolean = false,
    val showBasicFallbackHint: Boolean = false,
    val oauthAwaitingCallback: Boolean = false,
    val pendingBrowserAuthUrl: String? = null,
    val browserLaunchNonce: Int = 0,
    val isBusy: Boolean = false,
    val error: SyncSetupError? = null,
    val connectedHost: String? = null,
    val existingVaultIdPrefix: String? = null,
    val createdVaultId: String? = null
)

/**
 * Holds WebDAV setup credentials strictly in ViewModel memory (never in route arguments or `SavedStateHandle`)
 * and clears them in [onCleared] (specs/device-sync.md Section 8.1 & 8.2).
 */
class SyncSetupViewModel(
    private val storageFactory: (SyncWebDavCredentials) -> SyncStorage,
    private val syncEngine: SyncEngine?,
    private val syncScheduler: SyncScheduler?,
    private val oauthClient: WebDavOAuthClient? = null,
    private val oauthSessionBus: WebDavOAuthSessionBus? = null,
    private val oauthRedirectUri: String = DEFAULT_OAUTH_REDIRECT_URI,
    private val deviceDisplayName: String = "Android"
) : ViewModel() {

    private val oauthOwnerId = "sync-setup-${UUID.randomUUID()}"
    private var discoveredOAuth: WebDavOAuthServerMetadata? = null
    private var lastBrowserAuthUrl: String? = null
    private var activeOAuthCredentials: SyncWebDavCredentials? = null

    private val _uiState = MutableStateFlow(
        SyncSetupUiState(
            authStage = if (oauthClient != null) WebDavAuthStage.URL_ONLY else WebDavAuthStage.BASIC_CREDENTIALS
        )
    )
    val uiState: StateFlow<SyncSetupUiState> = _uiState.asStateFlow()

    init {
        if (oauthSessionBus != null && oauthClient != null) {
            viewModelScope.launch {
                oauthSessionBus.pendingCallback.collect { entry ->
                    if (entry != null && entry.first == oauthOwnerId) {
                        handleOAuthCallback()
                    }
                }
            }
        }
    }

    fun onBaseUrlChanged(value: String) {
        val resetStage = oauthClient != null && _uiState.value.authStage != WebDavAuthStage.URL_ONLY
        if (resetStage) {
            clearPendingOAuthState()
        }
        _uiState.update {
            it.copy(
                baseUrl = value,
                authStage = if (resetStage) WebDavAuthStage.URL_ONLY else it.authStage,
                showBasicFallbackHint = if (resetStage) false else it.showBasicFallbackHint,
                oauthAwaitingCallback = if (resetStage) false else it.oauthAwaitingCallback,
                pendingBrowserAuthUrl = if (resetStage) null else it.pendingBrowserAuthUrl,
                error = null
            )
        }
    }

    fun onUsernameChanged(value: String) {
        _uiState.update { it.copy(username = value, error = null) }
    }

    fun onPasswordChanged(value: String) {
        _uiState.update { it.copy(passwordOrToken = value, error = null) }
    }

    fun onTogglePasswordVisibility() {
        _uiState.update { it.copy(passwordVisible = !it.passwordVisible) }
    }

    fun onBrowserLaunchConsumed() {
        _uiState.update { it.copy(pendingBrowserAuthUrl = null) }
    }

    fun onNoBrowserAvailable() {
        clearPendingOAuthState()
        _uiState.update {
            it.copy(
                authStage = WebDavAuthStage.BASIC_CREDENTIALS,
                showBasicFallbackHint = false,
                oauthAwaitingCallback = false,
                pendingBrowserAuthUrl = null,
                error = SyncSetupError.OAUTH_NO_BROWSER
            )
        }
    }

    fun onUsePasswordInstead() {
        clearPendingOAuthState()
        _uiState.update {
            it.copy(
                authStage = WebDavAuthStage.BASIC_CREDENTIALS,
                showBasicFallbackHint = false,
                oauthAwaitingCallback = false,
                pendingBrowserAuthUrl = null,
                error = null
            )
        }
    }

    fun onContinueWithUrl() {
        val client = oauthClient
        if (client == null) {
            onTestConnection()
            return
        }
        var snapshot: SyncSetupUiState? = null
        _uiState.update { current ->
            if (current.isBusy) return@update current
            val urlValidationError = validateUrlInput(current.baseUrl)
            if (urlValidationError != null) {
                return@update current.copy(error = urlValidationError)
            }
            snapshot = current
            current.copy(isBusy = true, error = null)
        }
        val activeSnapshot = snapshot ?: return
        val trimmedUrl = activeSnapshot.baseUrl.trim()
        val host = runCatching { URI(trimmedUrl).host }.getOrNull().orEmpty()

        viewModelScope.launch {
            var completed = false
            try {
                when (val discovery = client.discover(trimmedUrl)) {
                    is WebDavOAuthDiscoveryResult.Supported -> {
                        discoveredOAuth = discovery.metadata
                        startBrowserAuthorizationLocked(client, discovery.metadata, trimmedUrl, host)
                    }

                    WebDavOAuthDiscoveryResult.NotSupported -> {
                        clearPendingOAuthState()
                        _uiState.update {
                            it.copy(
                                isBusy = false,
                                authStage = WebDavAuthStage.BASIC_CREDENTIALS,
                                showBasicFallbackHint = true,
                                connectedHost = host,
                                error = null
                            )
                        }
                    }

                    is WebDavOAuthDiscoveryResult.Failure -> {
                        _uiState.update {
                            it.copy(isBusy = false, error = discovery.reason.toSetupError())
                        }
                    }
                }
                completed = true
            } catch (e: CancellationException) {
                throw e
            } catch (e: WebDavOAuthException) {
                _uiState.update { it.copy(isBusy = false, error = e.kind.toSetupError()) }
                completed = true
            } catch (_: Exception) {
                _uiState.update { it.copy(isBusy = false, error = SyncSetupError.NETWORK_ERROR) }
                completed = true
            } finally {
                if (!completed) {
                    _uiState.update { it.copy(isBusy = false) }
                }
            }
        }
    }

    fun onOpenBrowserAgain() {
        val existingUrl = lastBrowserAuthUrl
        if (existingUrl != null && _uiState.value.oauthAwaitingCallback) {
            _uiState.update {
                it.copy(
                    pendingBrowserAuthUrl = existingUrl,
                    browserLaunchNonce = it.browserLaunchNonce + 1,
                    error = null
                )
            }
            return
        }
        val client = oauthClient ?: return
        val metadata = discoveredOAuth
        if (metadata == null) {
            onContinueWithUrl()
            return
        }
        val current = _uiState.value
        if (current.isBusy) return
        val trimmedUrl = current.baseUrl.trim()
        val host = runCatching { URI(trimmedUrl).host }.getOrNull().orEmpty()
        _uiState.update { it.copy(isBusy = true, error = null) }
        viewModelScope.launch {
            var completed = false
            try {
                startBrowserAuthorizationLocked(client, metadata, trimmedUrl, host)
                completed = true
            } catch (e: CancellationException) {
                throw e
            } catch (e: WebDavOAuthException) {
                _uiState.update { it.copy(isBusy = false, error = e.kind.toSetupError()) }
                completed = true
            } catch (_: Exception) {
                _uiState.update { it.copy(isBusy = false, error = SyncSetupError.OAUTH_FAILED) }
                completed = true
            } finally {
                if (!completed) {
                    _uiState.update { it.copy(isBusy = false) }
                }
            }
        }
    }

    fun onChangeServer() {
        clearPendingOAuthState()
        _uiState.update {
            it.copy(
                step = SyncSetupStep.CONNECT,
                authStage = if (oauthClient != null) WebDavAuthStage.URL_ONLY else WebDavAuthStage.BASIC_CREDENTIALS,
                showBasicFallbackHint = false,
                oauthAwaitingCallback = false,
                pendingBrowserAuthUrl = null,
                error = null,
                connectedHost = null,
                existingVaultIdPrefix = null
            )
        }
    }

    fun onTestConnection() {
        var snapshot: SyncSetupUiState? = null
        _uiState.update { current ->
            if (current.isBusy) return@update current
            val urlValidationError = validateUrlInput(current.baseUrl)
            if (urlValidationError != null) {
                return@update current.copy(error = urlValidationError)
            }
            snapshot = current
            current.copy(isBusy = true, error = null)
        }
        val activeSnapshot = snapshot ?: return

        val trimmedUrl = activeSnapshot.baseUrl.trim()
        val host = runCatching { URI(trimmedUrl).host }.getOrNull().orEmpty()

        viewModelScope.launch {
            var completed = false
            try {
                val credentials = try {
                    SyncWebDavCredentials.fromStrings(
                        baseUrl = trimmedUrl,
                        username = activeSnapshot.username,
                        passwordOrToken = activeSnapshot.passwordOrToken
                    )
                } catch (_: IllegalArgumentException) {
                    _uiState.update { it.copy(isBusy = false, error = SyncSetupError.INVALID_URL) }
                    completed = true
                    return@launch
                }

                credentials.use { creds ->
                    clearActiveOAuthCredentials()
                    probeAndAdvance(creds, host)
                    completed = true
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                _uiState.update { it.copy(isBusy = false, error = SyncSetupError.NETWORK_ERROR) }
                completed = true
            } finally {
                if (!completed) {
                    _uiState.update { it.copy(isBusy = false) }
                }
            }
        }
    }

    fun onCreateVault() {
        val engine = syncEngine
        if (engine == null) {
            _uiState.update { it.copy(error = SyncSetupError.CREATE_FAILED) }
            return
        }
        var snapshot: SyncSetupUiState? = null
        _uiState.update { current ->
            if (current.isBusy) return@update current
            snapshot = current
            current.copy(isBusy = true, error = null)
        }
        val activeSnapshot = snapshot ?: return

        val trimmedUrl = activeSnapshot.baseUrl.trim()

        viewModelScope.launch {
            var completed = false
            try {
                val credentials = activeOAuthCredentials?.copy() ?: try {
                    SyncWebDavCredentials.fromStrings(
                        baseUrl = trimmedUrl,
                        username = activeSnapshot.username,
                        passwordOrToken = activeSnapshot.passwordOrToken
                    )
                } catch (_: IllegalArgumentException) {
                    _uiState.update { it.copy(isBusy = false, error = SyncSetupError.INVALID_URL) }
                    completed = true
                    return@launch
                }

                credentials.use { creds ->
                    when (val result = engine.createVault(creds)) {
                        is CreateVaultResult.Created -> {
                            clearPendingOAuthState()
                            syncScheduler?.refreshPeriodicSchedule()
                            _uiState.update {
                                it.copy(
                                    isBusy = false,
                                    step = SyncSetupStep.CREATED,
                                    createdVaultId = result.vaultId,
                                    // Clear sensitive credential input fields once wrapped into morsel_sync.key.
                                    passwordOrToken = "",
                                    passwordVisible = false,
                                    error = null
                                )
                            }
                        }

                        is CreateVaultResult.ProbeFailed -> {
                            _uiState.update {
                                it.copy(isBusy = false, error = result.failure.reason.toSetupError())
                            }
                        }

                        is CreateVaultResult.VaultAlreadyExists -> {
                            _uiState.update {
                                it.copy(
                                    isBusy = false,
                                    step = SyncSetupStep.EXISTING_VAULT_FOUND,
                                    existingVaultIdPrefix = result.existingPointer?.vaultId?.take(8),
                                    error = null
                                )
                            }
                        }

                        is CreateVaultResult.ConcurrentCreationLost -> {
                            _uiState.update {
                                it.copy(
                                    isBusy = false,
                                    step = SyncSetupStep.EXISTING_VAULT_FOUND,
                                    existingVaultIdPrefix = result.winningPointer?.vaultId?.take(8),
                                    error = null
                                )
                            }
                        }

                        is CreateVaultResult.Failed -> {
                            _uiState.update {
                                it.copy(isBusy = false, error = SyncSetupError.CREATE_FAILED)
                            }
                        }
                    }
                    completed = true
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                _uiState.update { it.copy(isBusy = false, error = SyncSetupError.CREATE_FAILED) }
                completed = true
            } finally {
                if (!completed) {
                    _uiState.update { it.copy(isBusy = false) }
                }
            }
        }
    }

    private suspend fun startBrowserAuthorizationLocked(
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
        _uiState.update {
            it.copy(
                isBusy = false,
                authStage = WebDavAuthStage.OAUTH_PENDING,
                connectedHost = host,
                oauthAwaitingCallback = true,
                pendingBrowserAuthUrl = request.authorizationUrl,
                browserLaunchNonce = it.browserLaunchNonce + 1,
                error = null
            )
        }
    }

    private suspend fun handleOAuthCallback() {
        val client = oauthClient ?: return
        val consumed = oauthSessionBus?.consumeForOwner(oauthOwnerId) ?: return
        val (request, callback) = consumed
        lastBrowserAuthUrl = null
        _uiState.update { it.copy(isBusy = true, oauthAwaitingCallback = false, error = null) }

        var completed = false
        try {
            val tokenResult = request.use { activeReq ->
                client.exchangeCode(activeReq, callback)
            }
            when (tokenResult) {
                is WebDavOAuthTokenResult.Success -> {
                    val creds = tokenResult.credentials
                    val host = runCatching { URI(creds.baseUrl).host }.getOrNull().orEmpty()
                    clearActiveOAuthCredentials()
                    activeOAuthCredentials = creds
                    _uiState.update { it.copy(baseUrl = creds.baseUrl, connectedHost = host) }
                    val advanced = probeAndAdvance(creds, host)
                    if (!advanced) {
                        client.revokeGrant(creds)
                        clearActiveOAuthCredentials()
                    }
                }

                is WebDavOAuthTokenResult.Failure -> {
                    _uiState.update {
                        it.copy(
                            isBusy = false,
                            authStage = WebDavAuthStage.OAUTH_PENDING,
                            error = tokenResult.kind.toSetupError()
                        )
                    }
                }
            }
            completed = true
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            _uiState.update { it.copy(isBusy = false, error = SyncSetupError.OAUTH_FAILED) }
            completed = true
        } finally {
            if (!completed) {
                _uiState.update { it.copy(isBusy = false) }
            }
        }
    }

    private suspend fun probeAndAdvance(creds: SyncWebDavCredentials, host: String): Boolean {
        val storage = storageFactory(creds)
        when (val probe = storage.probe()) {
            is SyncProbeResult.Failure -> {
                _uiState.update { it.copy(isBusy = false, error = probe.reason.toSetupError()) }
                return false
            }

            is SyncProbeResult.Success -> Unit
        }

        val pointerBytes = try {
            storage.get(SyncStoragePaths.VAULT_POINTER_PATH)
        } catch (_: IOException) {
            _uiState.update { it.copy(isBusy = false, error = SyncSetupError.NETWORK_ERROR) }
            return false
        }

        if (pointerBytes == null) {
            _uiState.update {
                it.copy(
                    isBusy = false,
                    step = SyncSetupStep.CREATE_READY,
                    connectedHost = host,
                    existingVaultIdPrefix = null,
                    error = null
                )
            }
        } else {
            val pointer = try {
                SyncVaultPointer.fromCanonicalBytes(pointerBytes)
            } catch (_: IllegalArgumentException) {
                null
            }
            _uiState.update {
                it.copy(
                    isBusy = false,
                    step = SyncSetupStep.EXISTING_VAULT_FOUND,
                    connectedHost = host,
                    existingVaultIdPrefix = pointer?.vaultId?.take(8),
                    error = null
                )
            }
        }
        return true
    }

    private fun clearActiveOAuthCredentials() {
        activeOAuthCredentials?.close()
        activeOAuthCredentials = null
    }

    private fun clearPendingOAuthState() {
        clearActiveOAuthCredentials()
        discoveredOAuth = null
        lastBrowserAuthUrl = null
        oauthSessionBus?.clearOwner(oauthOwnerId)
    }

    public override fun onCleared() {
        clearPendingOAuthState()
        _uiState.value = SyncSetupUiState()
    }

    companion object {
        const val DEFAULT_OAUTH_REDIRECT_URI = "fyi.morsel://oauth/callback"

        internal fun validateUrlInput(raw: String): SyncSetupError? {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) return SyncSetupError.INVALID_URL
            val uri = try {
                URI(trimmed)
            } catch (_: Exception) {
                return SyncSetupError.INVALID_URL
            }
            val scheme = uri.scheme?.lowercase()
            if (scheme == "http") return SyncSetupError.HTTPS_REQUIRED
            if (scheme != "https") return SyncSetupError.HTTPS_REQUIRED
            if (uri.host.isNullOrBlank()) return SyncSetupError.INVALID_URL
            if (uri.rawUserInfo != null) return SyncSetupError.EMBEDDED_CREDENTIALS
            if (uri.rawQuery != null || uri.rawFragment != null) return SyncSetupError.INVALID_URL
            return null
        }

        internal fun SyncProbeFailureReason.toSetupError(): SyncSetupError = when (this) {
            SyncProbeFailureReason.HTTPS_REQUIRED -> SyncSetupError.HTTPS_REQUIRED
            SyncProbeFailureReason.INVALID_URL -> SyncSetupError.INVALID_URL
            SyncProbeFailureReason.CERTIFICATE_ERROR -> SyncSetupError.CERTIFICATE_ERROR
            SyncProbeFailureReason.AUTH_FAILED -> SyncSetupError.AUTH_FAILED
            SyncProbeFailureReason.NOT_FOUND -> SyncSetupError.NOT_FOUND
            SyncProbeFailureReason.READ_ONLY -> SyncSetupError.READ_ONLY
            SyncProbeFailureReason.REDIRECT_REJECTED -> SyncSetupError.REDIRECT_REJECTED
            SyncProbeFailureReason.NETWORK_ERROR -> SyncSetupError.NETWORK_ERROR
            SyncProbeFailureReason.SERVER_ERROR -> SyncSetupError.SERVER_ERROR
        }

        fun factory(
            storageFactory: (SyncWebDavCredentials) -> SyncStorage,
            syncEngine: SyncEngine?,
            syncScheduler: SyncScheduler?,
            oauthClient: WebDavOAuthClient? = null,
            oauthSessionBus: WebDavOAuthSessionBus? = null,
            oauthRedirectUri: String = DEFAULT_OAUTH_REDIRECT_URI,
            deviceDisplayName: String = "Android"
        ): ViewModelProvider.Factory = viewModelFactory {
            initializer {
                SyncSetupViewModel(
                    storageFactory = storageFactory,
                    syncEngine = syncEngine,
                    syncScheduler = syncScheduler,
                    oauthClient = oauthClient,
                    oauthSessionBus = oauthSessionBus,
                    oauthRedirectUri = oauthRedirectUri,
                    deviceDisplayName = deviceDisplayName
                )
            }
        }
    }
}
