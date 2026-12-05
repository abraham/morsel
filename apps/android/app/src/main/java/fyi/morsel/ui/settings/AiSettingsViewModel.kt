package fyi.morsel.ui.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import fyi.morsel.data.ai.AiModelCatalog
import fyi.morsel.data.ai.AiPreferences
import fyi.morsel.data.ai.AiPreferencesStore
import fyi.morsel.data.ai.GemmaModelArtifact
import fyi.morsel.data.ai.GemmaModelDownloader
import fyi.morsel.data.ai.ModelDownloadError
import fyi.morsel.data.ai.ModelDownloadState
import fyi.morsel.data.ai.NpuCapability
import fyi.morsel.data.ai.NpuCapabilityDetector
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class AiSettingsUiState(
    val isLoading: Boolean = true,
    val loadError: Boolean = false,
    val isDeleting: Boolean = false,
    val actionError: Boolean = false,
    val capability: NpuCapability? = null,
    val artifact: GemmaModelArtifact? = null,
    val preferences: AiPreferences = AiPreferences(),
    val downloadState: ModelDownloadState = ModelDownloadState.Idle,
    val hasInsufficientStorage: Boolean = false,
    val showMeteredConfirmDialog: Boolean = false,
    val showDeleteConfirmDialog: Boolean = false
)

private data class AiSettingsLocalState(
    val isLoading: Boolean = true,
    val loadError: Boolean = false,
    val isDeleting: Boolean = false,
    val actionError: Boolean = false,
    val capability: NpuCapability? = null,
    val artifact: GemmaModelArtifact? = null,
    val hasInsufficientStorage: Boolean = false,
    val showMeteredConfirmDialog: Boolean = false,
    val showDeleteConfirmDialog: Boolean = false
)

class AiSettingsViewModel(
    private val npuCapabilityDetector: NpuCapabilityDetector,
    private val preferencesStore: AiPreferencesStore,
    private val downloader: GemmaModelDownloader?,
    private val downloadScope: CoroutineScope? = null,
    private val onBeforeDeleteModel: suspend () -> Unit = {},
    private val artifactResolver: (NpuCapability.Supported) -> GemmaModelArtifact? = AiModelCatalog::findForCapability,
    private val computationDispatcher: CoroutineDispatcher = Dispatchers.Default
) : ViewModel() {
    private val localState = MutableStateFlow(AiSettingsLocalState())
    private val fallbackDownloadState = MutableStateFlow<ModelDownloadState>(ModelDownloadState.Idle)
    private var activeDownloadJob: Job? = null

    val uiState: StateFlow<AiSettingsUiState> = combine(
        localState,
        preferencesStore.preferences,
        downloader?.state ?: fallbackDownloadState
    ) { local, prefs, download ->
        AiSettingsUiState(
            isLoading = local.isLoading,
            loadError = local.loadError,
            isDeleting = local.isDeleting,
            actionError = local.actionError,
            capability = local.capability,
            artifact = local.artifact,
            preferences = prefs,
            downloadState = download,
            hasInsufficientStorage = local.hasInsufficientStorage && download !is ModelDownloadState.Ready,
            showMeteredConfirmDialog = local.showMeteredConfirmDialog,
            showDeleteConfirmDialog = local.showDeleteConfirmDialog
        )
    }
        .catch { e ->
            if (e is CancellationException) throw e
            emit(AiSettingsUiState(isLoading = false, loadError = true))
        }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
            initialValue = AiSettingsUiState()
        )

    init {
        loadInitialState()
    }

    fun onRetryLoad() {
        localState.update { it.copy(isLoading = true, loadError = false) }
        loadInitialState()
    }

    fun onDismissActionError() {
        localState.update { it.copy(actionError = false) }
    }

    private fun loadInitialState() {
        viewModelScope.launch {
            try {
                preferencesStore.getPreferences()
                val capability = withContext(computationDispatcher) { npuCapabilityDetector.detect() }
                val artifact = (capability as? NpuCapability.Supported)?.let(artifactResolver)
                var insufficientStorage = false
                if (artifact != null && downloader != null) {
                    val currentState = downloader.state.value
                    val refreshed = if (currentState !is ModelDownloadState.Downloading &&
                        currentState !is ModelDownloadState.Verifying
                    ) {
                        downloader.refreshInstalledState(artifact)
                    } else {
                        currentState
                    }
                    if (refreshed !is ModelDownloadState.Ready) {
                        insufficientStorage = !downloader.hasSufficientFreeSpace(artifact)
                    }
                    // Re-attach polling if DownloadManager is still running a download from a prior session.
                    if (refreshed is ModelDownloadState.Downloading && activeDownloadJob?.isActive != true) {
                        val scope = downloadScope ?: viewModelScope
                        activeDownloadJob = scope.launch {
                            try {
                                downloader.download(artifact, allowMetered = true)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (_: Exception) {
                                localState.update { it.copy(actionError = true) }
                            }
                        }
                    }
                }
                localState.update {
                    it.copy(
                        isLoading = false,
                        loadError = false,
                        capability = capability,
                        artifact = artifact,
                        hasInsufficientStorage = insufficientStorage
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                localState.update { it.copy(isLoading = false, loadError = true) }
            }
        }
    }

    fun onRefreshStorageAvailability() {
        val artifact = localState.value.artifact ?: return
        val activeDownloader = downloader ?: return
        if (activeDownloader.state.value is ModelDownloadState.Ready) return
        viewModelScope.launch {
            try {
                val insufficient = !activeDownloader.hasSufficientFreeSpace(artifact)
                localState.update { it.copy(hasInsufficientStorage = insufficient) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Best-effort storage check; keep prior availability state.
            }
        }
    }

    fun onDownloadClick(allowMetered: Boolean = false) {
        val artifact = localState.value.artifact ?: return
        val activeDownloader = downloader ?: return
        if (localState.value.isDeleting || activeDownloadJob?.isActive == true) return
        val currentState = activeDownloader.state.value
        if (currentState is ModelDownloadState.Downloading || currentState is ModelDownloadState.Verifying) return

        localState.update { it.copy(showMeteredConfirmDialog = false, actionError = false) }
        val scope = downloadScope ?: viewModelScope
        activeDownloadJob = scope.launch {
            try {
                val result = activeDownloader.download(artifact, allowMetered = allowMetered)
                if (result is ModelDownloadState.Failed && result.error == ModelDownloadError.METERED_NETWORK_BLOCKED) {
                    localState.update { it.copy(showMeteredConfirmDialog = true) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                localState.update { it.copy(actionError = true) }
            }
        }
    }

    fun onConfirmMeteredDownload() {
        onDownloadClick(allowMetered = true)
    }

    fun onDismissMeteredDialog() {
        localState.update { it.copy(showMeteredConfirmDialog = false) }
    }

    fun onCancelDownload() {
        activeDownloadJob?.cancel()
        activeDownloadJob = null
        val artifact = localState.value.artifact ?: return
        val activeDownloader = downloader ?: return
        val scope = downloadScope ?: viewModelScope
        scope.launch {
            try {
                activeDownloader.cancelDownload(artifact)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                localState.update { it.copy(actionError = true) }
            }
        }
    }

    fun onWifiOnlyChange(enabled: Boolean) {
        viewModelScope.launch {
            try {
                preferencesStore.setWifiOnlyDownload(enabled)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                localState.update { it.copy(actionError = true) }
            }
        }
    }

    fun onAutoDescribeChange(enabled: Boolean) {
        viewModelScope.launch {
            try {
                preferencesStore.setAutoDescribePhotos(enabled)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                localState.update { it.copy(actionError = true) }
            }
        }
    }

    fun onRequestDeleteModel() {
        if (!localState.value.isDeleting) {
            localState.update { it.copy(showDeleteConfirmDialog = true) }
        }
    }

    fun onDismissDeleteDialog() {
        localState.update { it.copy(showDeleteConfirmDialog = false) }
    }

    fun onConfirmDeleteModel() {
        val activeDownloader = downloader ?: return
        var targetArtifact: GemmaModelArtifact? = null
        localState.update { state ->
            val artifact = state.artifact
            if (state.isDeleting || artifact == null) {
                state
            } else {
                targetArtifact = artifact
                state.copy(showDeleteConfirmDialog = false, isDeleting = true, actionError = false)
            }
        }
        val artifact = targetArtifact ?: return

        activeDownloadJob?.cancel()
        activeDownloadJob = null
        val scope = downloadScope ?: viewModelScope
        scope.launch {
            try {
                onBeforeDeleteModel()
                activeDownloader.deleteModel(artifact)
                val insufficient = !activeDownloader.hasSufficientFreeSpace(artifact)
                localState.update { it.copy(hasInsufficientStorage = insufficient) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                localState.update { it.copy(actionError = true) }
            } finally {
                localState.update { it.copy(isDeleting = false) }
            }
        }
    }

    companion object {
        private const val STOP_TIMEOUT_MILLIS = 5_000L

        fun factory(
            npuCapabilityDetector: NpuCapabilityDetector,
            preferencesStore: AiPreferencesStore,
            downloader: GemmaModelDownloader?,
            downloadScope: CoroutineScope? = null,
            onBeforeDeleteModel: suspend () -> Unit = {}
        ): ViewModelProvider.Factory = viewModelFactory {
            initializer {
                AiSettingsViewModel(
                    npuCapabilityDetector = npuCapabilityDetector,
                    preferencesStore = preferencesStore,
                    downloader = downloader,
                    downloadScope = downloadScope,
                    onBeforeDeleteModel = onBeforeDeleteModel
                )
            }
        }
    }
}
