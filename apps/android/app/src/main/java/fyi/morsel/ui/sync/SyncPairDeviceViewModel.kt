package fyi.morsel.ui.sync

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.google.zxing.common.BitMatrix
import fyi.morsel.data.sync.JoinVaultResult
import fyi.morsel.data.sync.SyncEngine
import fyi.morsel.data.sync.SyncJoinMode
import fyi.morsel.data.sync.SyncKeyHierarchy
import fyi.morsel.data.sync.SyncKeyManager
import fyi.morsel.data.sync.SyncPairingPayload
import fyi.morsel.data.sync.SyncProbeResult
import fyi.morsel.data.sync.SyncQrCodec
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
import fyi.morsel.navigation.SyncPairMode
import java.io.IOException
import java.net.URI
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class SyncPairStep {
    SHOW_QR,
    QR_HIDDEN,
    SCAN_QR,
    ENTER_PASSWORD,
    CONFIRM_JOIN,
    JOINED
}

enum class SyncPairError {
    INVALID_QR,
    WRONG_KEY,
    VAULT_NOT_FOUND,
    AUTH_FAILED,
    JOIN_FAILED
}

data class SyncPairUiState(
    val mode: SyncPairMode = SyncPairMode.SHOW_QR,
    val step: SyncPairStep = SyncPairStep.SHOW_QR,
    val qrMatrix: BitMatrix? = null,
    val remainingSeconds: Int = SyncPairDeviceViewModel.AUTO_HIDE_SECONDS,
    val includePasswordInQr: Boolean = false,
    val isOAuthSource: Boolean = false,
    val scannedHost: String? = null,
    val scannedUsername: String? = null,
    val scannedVaultIdPrefix: String? = null,
    val usernameInput: String = "",
    val passwordInput: String = "",
    val passwordVisible: Boolean = false,
    val authStage: WebDavAuthStage = WebDavAuthStage.BASIC_CREDENTIALS,
    val oauthAwaitingCallback: Boolean = false,
    val pendingBrowserAuthUrl: String? = null,
    val browserLaunchNonce: Int = 0,
    val hasExistingLocalData: Boolean = false,
    val selectedJoinMode: SyncJoinMode = SyncJoinMode.MERGE,
    val isBusy: Boolean = false,
    val error: SyncPairError? = null
)

/**
 * Manages offline QR pairing display (`120 s` auto-hide, optional password omission) and scanning/joining
 * (pointer MAC verification, host + 8-char vault ID confirmation, Merge/Replace/Cancel prompt).
 *
 * All pairing secrets live strictly in ViewModel memory and are zeroed in [onCleared] and on auto-hide
 * (specs/device-sync.md Sections 3.1, 7.4, and 8.2).
 */
class SyncPairDeviceViewModel(
    initialMode: SyncPairMode,
    private val keyManager: SyncKeyManager?,
    private val storageFactory: (SyncWebDavCredentials) -> SyncStorage,
    private val syncEngine: SyncEngine?,
    private val syncScheduler: SyncScheduler?,
    private val hasExistingUserData: suspend () -> Boolean = { false },
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val oauthClient: WebDavOAuthClient? = null,
    private val oauthSessionBus: WebDavOAuthSessionBus? = null,
    private val oauthRedirectUri: String = SyncSetupViewModel.DEFAULT_OAUTH_REDIRECT_URI,
    private val deviceDisplayName: String = "Android"
) : ViewModel() {

    private val oauthOwnerId = "sync-pair-${UUID.randomUUID()}"
    private var discoveredOAuth: WebDavOAuthServerMetadata? = null
    private var lastBrowserAuthUrl: String? = null
    private var activeOAuthCredentials: SyncWebDavCredentials? = null

    private val _uiState = MutableStateFlow(
        SyncPairUiState(
            mode = initialMode,
            step = if (initialMode == SyncPairMode.SHOW_QR) SyncPairStep.SHOW_QR else SyncPairStep.SCAN_QR
        )
    )
    val uiState: StateFlow<SyncPairUiState> = _uiState.asStateFlow()

    private var qrJob: Job? = null
    private var countdownJob: Job? = null
    private var pendingPayload: SyncPairingPayload? = null

    init {
        if (initialMode == SyncPairMode.SHOW_QR) {
            generateAndShowQr(includePassword = false)
        }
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

    fun onToggleIncludePassword(include: Boolean) {
        if (_uiState.value.mode != SyncPairMode.SHOW_QR) return
        generateAndShowQr(includePassword = include)
    }

    fun onShowNewQrCode() {
        if (_uiState.value.mode != SyncPairMode.SHOW_QR) return
        generateAndShowQr(includePassword = _uiState.value.includePasswordInQr)
    }

    fun onQrCodeScanned(rawText: String) {
        if (_uiState.value.step != SyncPairStep.SCAN_QR || _uiState.value.isBusy) return
        val decoded = try {
            SyncPairingPayload.decodeUri(rawText)
        } catch (_: IllegalArgumentException) {
            _uiState.update { it.copy(error = SyncPairError.INVALID_QR) }
            return
        }

        clearPendingPayload()
        clearPendingOAuthState()
        pendingPayload = decoded
        val host = runCatching { URI(decoded.baseUrl).host }.getOrNull().orEmpty()

        if (!decoded.hasPasswordOrToken) {
            val client = oauthClient
            if (client == null) {
                _uiState.update {
                    it.copy(
                        step = SyncPairStep.ENTER_PASSWORD,
                        authStage = WebDavAuthStage.BASIC_CREDENTIALS,
                        scannedHost = host,
                        scannedUsername = decoded.username,
                        usernameInput = decoded.username,
                        scannedVaultIdPrefix = decoded.vaultId.take(8),
                        passwordInput = "",
                        passwordVisible = false,
                        error = null
                    )
                }
            } else {
                discoverOAuthForScannedPayload(client, decoded, host)
            }
        } else {
            val pwdChars = decoded.passwordOrTokenCopy()
            val pwd = try {
                pwdChars?.let(::String).orEmpty()
            } finally {
                pwdChars?.fill('\u0000')
            }
            verifyScannedVault(decoded, host, decoded.username, pwd)
        }
    }

    fun onUsernameInputChanged(value: String) {
        _uiState.update { it.copy(usernameInput = value, error = null) }
    }

    fun onPasswordInputChanged(value: String) {
        _uiState.update { it.copy(passwordInput = value, error = null) }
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
                oauthAwaitingCallback = false,
                pendingBrowserAuthUrl = null,
                error = SyncPairError.AUTH_FAILED
            )
        }
    }

    fun onUsePasswordInstead() {
        clearPendingOAuthState()
        _uiState.update {
            it.copy(
                authStage = WebDavAuthStage.BASIC_CREDENTIALS,
                oauthAwaitingCallback = false,
                pendingBrowserAuthUrl = null,
                error = null
            )
        }
    }

    fun onStartOrRetryOAuthSignIn() {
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
        val metadata = discoveredOAuth ?: return
        val payload = pendingPayload ?: return
        if (_uiState.value.isBusy) return
        _uiState.update { it.copy(isBusy = true, error = null) }
        viewModelScope.launch {
            var completed = false
            try {
                val request = client.startAuthorization(
                    metadata = metadata,
                    requestedBaseUrl = payload.baseUrl,
                    redirectUri = oauthRedirectUri,
                    clientName = deviceDisplayName
                )
                oauthSessionBus?.registerPendingRequest(oauthOwnerId, request)
                lastBrowserAuthUrl = request.authorizationUrl
                _uiState.update {
                    it.copy(
                        isBusy = false,
                        authStage = WebDavAuthStage.OAUTH_PENDING,
                        oauthAwaitingCallback = true,
                        pendingBrowserAuthUrl = request.authorizationUrl,
                        browserLaunchNonce = it.browserLaunchNonce + 1,
                        error = null
                    )
                }
                completed = true
            } catch (e: CancellationException) {
                throw e
            } catch (_: WebDavOAuthException) {
                _uiState.update { it.copy(isBusy = false, error = SyncPairError.AUTH_FAILED) }
                completed = true
            } catch (_: Exception) {
                _uiState.update { it.copy(isBusy = false, error = SyncPairError.JOIN_FAILED) }
                completed = true
            } finally {
                if (!completed) _uiState.update { it.copy(isBusy = false) }
            }
        }
    }

    fun onSubmitPassword() {
        val payload = pendingPayload ?: return
        val snapshot = _uiState.value
        if (snapshot.isBusy) return
        val host = snapshot.scannedHost.orEmpty()
        val effectiveUser = snapshot.usernameInput.ifBlank { payload.username }
        verifyScannedVault(payload, host, effectiveUser, snapshot.passwordInput)
    }

    fun onSelectJoinMode(mode: SyncJoinMode) {
        _uiState.update { it.copy(selectedJoinMode = mode) }
    }

    fun onConfirmJoin() {
        val payload = pendingPayload ?: return
        val engine = syncEngine
        if (engine == null) {
            _uiState.update { it.copy(error = SyncPairError.JOIN_FAILED) }
            return
        }
        var snapshot: SyncPairUiState? = null
        _uiState.update { current ->
            if (current.isBusy) return@update current
            val resolvedMode = if (current.hasExistingLocalData) current.selectedJoinMode else SyncJoinMode.REPLACE
            if (resolvedMode == SyncJoinMode.CANCEL) {
                snapshot = current
                return@update current
            }
            snapshot = current
            current.copy(isBusy = true, error = null)
        }
        val activeSnapshot = snapshot ?: return

        val joinMode = if (activeSnapshot.hasExistingLocalData) {
            activeSnapshot.selectedJoinMode
        } else {
            SyncJoinMode.REPLACE
        }
        if (joinMode == SyncJoinMode.CANCEL) {
            clearPendingPayload()
            _uiState.update { it.copy(step = SyncPairStep.SCAN_QR, passwordInput = "", error = null) }
            return
        }

        viewModelScope.launch {
            var completed = false
            val pwdChars = payload.passwordOrTokenCopy()
            val password = try {
                if (pwdChars != null && pwdChars.isNotEmpty()) String(pwdChars) else activeSnapshot.passwordInput
            } finally {
                pwdChars?.fill('\u0000')
            }
            val keyCopy = payload.vaultKeyCopy()
            try {
                val effectiveUser = activeSnapshot.usernameInput.ifBlank { payload.username }
                val credentials = activeOAuthCredentials?.copy()
                    ?: SyncWebDavCredentials.fromStrings(payload.baseUrl, effectiveUser, password)
                credentials.use { creds ->
                    when (val result = engine.joinVault(creds, keyCopy, joinMode)) {
                        is JoinVaultResult.Joined -> {
                            clearPendingOAuthState()
                            syncScheduler?.refreshPeriodicSchedule()
                            clearPendingPayload()
                            _uiState.update {
                                it.copy(
                                    isBusy = false,
                                    step = SyncPairStep.JOINED,
                                    passwordInput = "",
                                    passwordVisible = false,
                                    error = null
                                )
                            }
                        }

                        JoinVaultResult.Cancelled -> {
                            clearPendingPayload()
                            _uiState.update { it.copy(isBusy = false, step = SyncPairStep.SCAN_QR, passwordInput = "") }
                        }

                        JoinVaultResult.InvalidVaultKey -> {
                            _uiState.update { it.copy(isBusy = false, error = SyncPairError.WRONG_KEY) }
                        }

                        JoinVaultResult.VaultNotFound -> {
                            _uiState.update { it.copy(isBusy = false, error = SyncPairError.VAULT_NOT_FOUND) }
                        }

                        is JoinVaultResult.ProbeFailed,
                        is JoinVaultResult.Failed -> {
                            _uiState.update { it.copy(isBusy = false, error = SyncPairError.JOIN_FAILED) }
                        }
                    }
                    completed = true
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                _uiState.update { it.copy(isBusy = false, error = SyncPairError.JOIN_FAILED) }
                completed = true
            } finally {
                keyCopy.fill(0)
                if (!completed) {
                    _uiState.update { it.copy(isBusy = false) }
                }
            }
        }
    }

    fun onCancelJoin() {
        clearPendingPayload()
        clearPendingOAuthState()
        _uiState.update {
            it.copy(
                step = SyncPairStep.SCAN_QR,
                usernameInput = "",
                passwordInput = "",
                passwordVisible = false,
                authStage = WebDavAuthStage.BASIC_CREDENTIALS,
                oauthAwaitingCallback = false,
                pendingBrowserAuthUrl = null,
                error = null
            )
        }
    }

    private fun generateAndShowQr(includePassword: Boolean) {
        qrJob?.cancel()
        countdownJob?.cancel()
        _uiState.update {
            it.copy(
                step = SyncPairStep.SHOW_QR,
                qrMatrix = null,
                includePasswordInQr = includePassword,
                isBusy = true,
                error = null
            )
        }
        qrJob = viewModelScope.launch {
            val generated = withContext(ioDispatcher) {
                try {
                    keyManager?.withBundle { bundle ->
                        val isOAuth = bundle.webDav.isOAuth
                        SyncPairingPayload.fromSecretBundle(bundle, includePassword = includePassword).use { payload ->
                            SyncQrCodec.encodeMatrix(payload.encodeUri()) to isOAuth
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                }
            }

            if (generated == null) {
                _uiState.update {
                    it.copy(
                        step = SyncPairStep.QR_HIDDEN,
                        qrMatrix = null,
                        remainingSeconds = 0,
                        includePasswordInQr = includePassword,
                        isBusy = false
                    )
                }
                return@launch
            }

            val (matrix, isOAuth) = generated
            _uiState.update {
                it.copy(
                    step = SyncPairStep.SHOW_QR,
                    qrMatrix = matrix,
                    remainingSeconds = AUTO_HIDE_SECONDS,
                    includePasswordInQr = if (isOAuth) false else includePassword,
                    isOAuthSource = isOAuth,
                    isBusy = false,
                    error = null
                )
            }

            countdownJob = viewModelScope.launch {
                var remaining = AUTO_HIDE_SECONDS
                while (remaining > 0) {
                    delay(1_000L)
                    remaining -= 1
                    if (remaining > 0) {
                        _uiState.update { it.copy(remainingSeconds = remaining) }
                    } else {
                        // Section 3.1 step 1: clear QR from screen and memory after 120 s.
                        _uiState.update {
                            it.copy(
                                step = SyncPairStep.QR_HIDDEN,
                                qrMatrix = null,
                                remainingSeconds = 0
                            )
                        }
                    }
                }
            }
        }
    }

    private fun discoverOAuthForScannedPayload(client: WebDavOAuthClient, payload: SyncPairingPayload, host: String) {
        _uiState.update {
            it.copy(
                isBusy = true,
                scannedHost = host,
                scannedUsername = payload.username,
                usernameInput = payload.username,
                scannedVaultIdPrefix = payload.vaultId.take(8),
                passwordInput = "",
                passwordVisible = false,
                error = null
            )
        }
        viewModelScope.launch {
            var completed = false
            try {
                when (val discovery = client.discover(payload.baseUrl)) {
                    is WebDavOAuthDiscoveryResult.Supported -> {
                        discoveredOAuth = discovery.metadata
                        _uiState.update {
                            it.copy(
                                isBusy = false,
                                step = SyncPairStep.ENTER_PASSWORD,
                                authStage = WebDavAuthStage.OAUTH_PENDING,
                                oauthAwaitingCallback = false,
                                error = null
                            )
                        }
                    }

                    WebDavOAuthDiscoveryResult.NotSupported,
                    is WebDavOAuthDiscoveryResult.Failure -> {
                        _uiState.update {
                            it.copy(
                                isBusy = false,
                                step = SyncPairStep.ENTER_PASSWORD,
                                authStage = WebDavAuthStage.BASIC_CREDENTIALS,
                                error = null
                            )
                        }
                    }
                }
                completed = true
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                _uiState.update {
                    it.copy(
                        isBusy = false,
                        step = SyncPairStep.ENTER_PASSWORD,
                        authStage = WebDavAuthStage.BASIC_CREDENTIALS,
                        error = null
                    )
                }
                completed = true
            } finally {
                if (!completed) _uiState.update { it.copy(isBusy = false) }
            }
        }
    }

    private suspend fun handleOAuthCallback() {
        val client = oauthClient ?: return
        val payload = pendingPayload ?: return
        val consumed = oauthSessionBus?.consumeForOwner(oauthOwnerId) ?: return
        val (request, callback) = consumed
        lastBrowserAuthUrl = null
        _uiState.update { it.copy(isBusy = true, oauthAwaitingCallback = false, error = null) }

        var completed = false
        try {
            val tokenResult = request.use { activeReq -> client.exchangeCode(activeReq, callback) }
            when (tokenResult) {
                is WebDavOAuthTokenResult.Success -> {
                    val creds = tokenResult.credentials
                    val host = runCatching { URI(creds.baseUrl).host }.getOrNull().orEmpty()
                    clearActiveOAuthCredentials()
                    activeOAuthCredentials = creds
                    val verified = verifyScannedVaultWithCredentials(payload, host, creds)
                    if (!verified) {
                        client.revokeGrant(creds)
                        clearActiveOAuthCredentials()
                    }
                }

                is WebDavOAuthTokenResult.Failure -> {
                    _uiState.update { it.copy(isBusy = false, error = SyncPairError.AUTH_FAILED) }
                }
            }
            completed = true
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            _uiState.update { it.copy(isBusy = false, error = SyncPairError.JOIN_FAILED) }
            completed = true
        } finally {
            if (!completed) _uiState.update { it.copy(isBusy = false) }
        }
    }

    private fun verifyScannedVault(payload: SyncPairingPayload, host: String, username: String, password: String) {
        var started = false
        _uiState.update {
            if (it.isBusy) {
                it
            } else {
                started = true
                it.copy(
                    isBusy = true,
                    scannedHost = host,
                    scannedUsername = username,
                    scannedVaultIdPrefix = payload.vaultId.take(8),
                    error = null
                )
            }
        }
        if (!started) return

        viewModelScope.launch {
            var completed = false
            try {
                SyncWebDavCredentials.fromStrings(payload.baseUrl, username, password).use { creds ->
                    clearActiveOAuthCredentials()
                    verifyScannedVaultWithCredentials(payload, host, creds)
                    completed = true
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                _uiState.update { it.copy(isBusy = false, error = SyncPairError.JOIN_FAILED) }
                completed = true
            } finally {
                if (!completed) _uiState.update { it.copy(isBusy = false) }
            }
        }
    }

    private suspend fun verifyScannedVaultWithCredentials(
        payload: SyncPairingPayload,
        host: String,
        creds: SyncWebDavCredentials
    ): Boolean {
        val keyCopy = payload.vaultKeyCopy()
        return try {
            val storage = storageFactory(creds)
            when (val probe = storage.probe()) {
                is SyncProbeResult.Failure -> {
                    val err = if (probe.reason == fyi.morsel.data.sync.SyncProbeFailureReason.AUTH_FAILED) {
                        SyncPairError.AUTH_FAILED
                    } else {
                        SyncPairError.JOIN_FAILED
                    }
                    _uiState.update { it.copy(isBusy = false, error = err) }
                    return false
                }

                is SyncProbeResult.Success -> Unit
            }

            val pointerBytes = try {
                storage.get(SyncStoragePaths.VAULT_POINTER_PATH)
            } catch (_: IOException) {
                _uiState.update { it.copy(isBusy = false, error = SyncPairError.JOIN_FAILED) }
                return false
            }
            if (pointerBytes == null) {
                _uiState.update { it.copy(isBusy = false, error = SyncPairError.VAULT_NOT_FOUND) }
                return false
            }
            val pointer = try {
                SyncVaultPointer.fromCanonicalBytes(pointerBytes)
            } catch (_: IllegalArgumentException) {
                _uiState.update { it.copy(isBusy = false, error = SyncPairError.WRONG_KEY) }
                return false
            }
            if (pointer.vaultId != payload.vaultId ||
                !SyncKeyHierarchy.verifyVaultPointerMac(pointer.vaultId, keyCopy, pointer.mac)
            ) {
                _uiState.update { it.copy(isBusy = false, error = SyncPairError.WRONG_KEY) }
                return false
            }

            val hasData = hasExistingUserData()
            _uiState.update {
                it.copy(
                    isBusy = false,
                    step = SyncPairStep.CONFIRM_JOIN,
                    scannedHost = host,
                    scannedVaultIdPrefix = pointer.vaultId.take(8),
                    hasExistingLocalData = hasData,
                    selectedJoinMode = SyncJoinMode.MERGE,
                    error = null
                )
            }
            true
        } finally {
            keyCopy.fill(0)
        }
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

    private fun clearPendingPayload() {
        pendingPayload?.close()
        pendingPayload = null
    }

    public override fun onCleared() {
        qrJob?.cancel()
        qrJob = null
        countdownJob?.cancel()
        countdownJob = null
        clearPendingPayload()
        clearPendingOAuthState()
        _uiState.value = SyncPairUiState()
    }

    companion object {
        const val AUTO_HIDE_SECONDS: Int = 120

        fun factory(
            initialMode: SyncPairMode,
            keyManager: SyncKeyManager?,
            storageFactory: (SyncWebDavCredentials) -> SyncStorage,
            syncEngine: SyncEngine?,
            syncScheduler: SyncScheduler?,
            hasExistingUserData: suspend () -> Boolean,
            oauthClient: WebDavOAuthClient? = null,
            oauthSessionBus: WebDavOAuthSessionBus? = null,
            oauthRedirectUri: String = SyncSetupViewModel.DEFAULT_OAUTH_REDIRECT_URI,
            deviceDisplayName: String = "Android"
        ): ViewModelProvider.Factory = viewModelFactory {
            initializer {
                SyncPairDeviceViewModel(
                    initialMode = initialMode,
                    keyManager = keyManager,
                    storageFactory = storageFactory,
                    syncEngine = syncEngine,
                    syncScheduler = syncScheduler,
                    hasExistingUserData = hasExistingUserData,
                    oauthClient = oauthClient,
                    oauthSessionBus = oauthSessionBus,
                    oauthRedirectUri = oauthRedirectUri,
                    deviceDisplayName = deviceDisplayName
                )
            }
        }
    }
}
