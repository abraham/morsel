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
import java.io.IOException
import java.net.URI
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
    CREATE_FAILED
}

data class SyncSetupUiState(
    val step: SyncSetupStep = SyncSetupStep.CONNECT,
    val baseUrl: String = "",
    val username: String = "",
    val passwordOrToken: String = "",
    val passwordVisible: Boolean = false,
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
    private val syncScheduler: SyncScheduler?
) : ViewModel() {

    private val _uiState = MutableStateFlow(SyncSetupUiState())
    val uiState: StateFlow<SyncSetupUiState> = _uiState.asStateFlow()

    fun onBaseUrlChanged(value: String) {
        _uiState.update { it.copy(baseUrl = value, error = null) }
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

    fun onChangeServer() {
        _uiState.update {
            it.copy(
                step = SyncSetupStep.CONNECT,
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
                    val storage = storageFactory(creds)
                    when (val probe = storage.probe()) {
                        is SyncProbeResult.Failure -> {
                            _uiState.update {
                                it.copy(isBusy = false, error = probe.reason.toSetupError())
                            }
                            completed = true
                            return@launch
                        }

                        is SyncProbeResult.Success -> Unit
                    }

                    val pointerBytes = try {
                        storage.get(SyncStoragePaths.VAULT_POINTER_PATH)
                    } catch (_: IOException) {
                        _uiState.update { it.copy(isBusy = false, error = SyncSetupError.NETWORK_ERROR) }
                        completed = true
                        return@launch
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
                    when (val result = engine.createVault(creds)) {
                        is CreateVaultResult.Created -> {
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

    public override fun onCleared() {
        _uiState.value = SyncSetupUiState()
    }

    companion object {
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
            syncScheduler: SyncScheduler?
        ): ViewModelProvider.Factory = viewModelFactory {
            initializer {
                SyncSetupViewModel(
                    storageFactory = storageFactory,
                    syncEngine = syncEngine,
                    syncScheduler = syncScheduler
                )
            }
        }
    }
}
