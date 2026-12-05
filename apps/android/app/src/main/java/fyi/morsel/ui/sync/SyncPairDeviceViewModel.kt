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
import fyi.morsel.navigation.SyncPairMode
import java.io.IOException
import java.net.URI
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
    val scannedHost: String? = null,
    val scannedUsername: String? = null,
    val scannedVaultIdPrefix: String? = null,
    val passwordInput: String = "",
    val passwordVisible: Boolean = false,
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
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) : ViewModel() {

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
        pendingPayload = decoded
        val host = runCatching { URI(decoded.baseUrl).host }.getOrNull().orEmpty()

        if (!decoded.hasPasswordOrToken) {
            _uiState.update {
                it.copy(
                    step = SyncPairStep.ENTER_PASSWORD,
                    scannedHost = host,
                    scannedUsername = decoded.username,
                    scannedVaultIdPrefix = decoded.vaultId.take(8),
                    passwordInput = "",
                    passwordVisible = false,
                    error = null
                )
            }
        } else {
            val pwdChars = decoded.passwordOrTokenCopy()
            val pwd = try {
                pwdChars?.let(::String).orEmpty()
            } finally {
                pwdChars?.fill('\u0000')
            }
            verifyScannedVault(decoded, host, pwd)
        }
    }

    fun onPasswordInputChanged(value: String) {
        _uiState.update { it.copy(passwordInput = value, error = null) }
    }

    fun onTogglePasswordVisibility() {
        _uiState.update { it.copy(passwordVisible = !it.passwordVisible) }
    }

    fun onSubmitPassword() {
        val payload = pendingPayload ?: return
        val snapshot = _uiState.value
        if (snapshot.isBusy) return
        val host = snapshot.scannedHost.orEmpty()
        verifyScannedVault(payload, host, snapshot.passwordInput)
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
                SyncWebDavCredentials.fromStrings(payload.baseUrl, payload.username, password).use { creds ->
                    when (val result = engine.joinVault(creds, keyCopy, joinMode)) {
                        is JoinVaultResult.Joined -> {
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
        _uiState.update {
            it.copy(
                step = SyncPairStep.SCAN_QR,
                passwordInput = "",
                passwordVisible = false,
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
            val matrix = withContext(ioDispatcher) {
                try {
                    keyManager?.withBundle { bundle ->
                        SyncPairingPayload.fromSecretBundle(bundle, includePassword = includePassword).use { payload ->
                            SyncQrCodec.encodeMatrix(payload.encodeUri())
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                }
            }

            if (matrix == null) {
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

            _uiState.update {
                it.copy(
                    step = SyncPairStep.SHOW_QR,
                    qrMatrix = matrix,
                    remainingSeconds = AUTO_HIDE_SECONDS,
                    includePasswordInQr = includePassword,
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

    private fun verifyScannedVault(payload: SyncPairingPayload, host: String, password: String) {
        var started = false
        _uiState.update {
            if (it.isBusy) {
                it
            } else {
                started = true
                it.copy(
                    isBusy = true,
                    scannedHost = host,
                    scannedUsername = payload.username,
                    scannedVaultIdPrefix = payload.vaultId.take(8),
                    error = null
                )
            }
        }
        if (!started) return

        viewModelScope.launch {
            var completed = false
            val keyCopy = payload.vaultKeyCopy()
            try {
                SyncWebDavCredentials.fromStrings(payload.baseUrl, payload.username, password).use { creds ->
                    val storage = storageFactory(creds)
                    when (val probe = storage.probe()) {
                        is SyncProbeResult.Failure -> {
                            val err = if (probe.reason == fyi.morsel.data.sync.SyncProbeFailureReason.AUTH_FAILED) {
                                SyncPairError.AUTH_FAILED
                            } else {
                                SyncPairError.JOIN_FAILED
                            }
                            _uiState.update { it.copy(isBusy = false, error = err) }
                            completed = true
                            return@launch
                        }

                        is SyncProbeResult.Success -> Unit
                    }

                    val pointerBytes = try {
                        storage.get(SyncStoragePaths.VAULT_POINTER_PATH)
                    } catch (_: IOException) {
                        _uiState.update { it.copy(isBusy = false, error = SyncPairError.JOIN_FAILED) }
                        completed = true
                        return@launch
                    }
                    if (pointerBytes == null) {
                        _uiState.update { it.copy(isBusy = false, error = SyncPairError.VAULT_NOT_FOUND) }
                        completed = true
                        return@launch
                    }
                    val pointer = try {
                        SyncVaultPointer.fromCanonicalBytes(pointerBytes)
                    } catch (_: IllegalArgumentException) {
                        _uiState.update { it.copy(isBusy = false, error = SyncPairError.WRONG_KEY) }
                        completed = true
                        return@launch
                    }
                    if (pointer.vaultId != payload.vaultId ||
                        !SyncKeyHierarchy.verifyVaultPointerMac(pointer.vaultId, keyCopy, pointer.mac)
                    ) {
                        _uiState.update { it.copy(isBusy = false, error = SyncPairError.WRONG_KEY) }
                        completed = true
                        return@launch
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
            hasExistingUserData: suspend () -> Boolean
        ): ViewModelProvider.Factory = viewModelFactory {
            initializer {
                SyncPairDeviceViewModel(
                    initialMode = initialMode,
                    keyManager = keyManager,
                    storageFactory = storageFactory,
                    syncEngine = syncEngine,
                    syncScheduler = syncScheduler,
                    hasExistingUserData = hasExistingUserData
                )
            }
        }
    }
}
