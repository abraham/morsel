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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class AiSettingsUiState(
    val isLoading: Boolean = true,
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
    private val artifactResolver: (NpuCapability.Supported) -> GemmaModelArtifact? = AiModelCatalog::findForCapability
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
            capability = local.capability,
            artifact = local.artifact,
            preferences = prefs,
            downloadState = download,
            hasInsufficientStorage = local.hasInsufficientStorage && download !is ModelDownloadState.Ready,
            showMeteredConfirmDialog = local.showMeteredConfirmDialog,
            showDeleteConfirmDialog = local.showDeleteConfirmDialog
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
        initialValue = AiSettingsUiState()
    )

    init {
        viewModelScope.launch {
            preferencesStore.getPreferences()
            val capability = npuCapabilityDetector.detect()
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
                        downloader.download(artifact, allowMetered = true)
                    }
                }
            }
            localState.update {
                it.copy(
                    isLoading = false,
                    capability = capability,
                    artifact = artifact,
                    hasInsufficientStorage = insufficientStorage
                )
            }
        }
    }

    fun onRefreshStorageAvailability() {
        val artifact = localState.value.artifact ?: return
        val activeDownloader = downloader ?: return
        if (activeDownloader.state.value is ModelDownloadState.Ready) return
        viewModelScope.launch {
            val insufficient = !activeDownloader.hasSufficientFreeSpace(artifact)
            localState.update { it.copy(hasInsufficientStorage = insufficient) }
        }
    }

    fun onDownloadClick(allowMetered: Boolean = false) {
        val artifact = localState.value.artifact ?: return
        val activeDownloader = downloader ?: return
        if (activeDownloadJob?.isActive == true) return
        val currentState = activeDownloader.state.value
        if (currentState is ModelDownloadState.Downloading || currentState is ModelDownloadState.Verifying) return

        localState.update { it.copy(showMeteredConfirmDialog = false) }
        val scope = downloadScope ?: viewModelScope
        activeDownloadJob = scope.launch {
            val result = activeDownloader.download(artifact, allowMetered = allowMetered)
            if (result is ModelDownloadState.Failed && result.error == ModelDownloadError.METERED_NETWORK_BLOCKED) {
                localState.update { it.copy(showMeteredConfirmDialog = true) }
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
            activeDownloader.cancelDownload(artifact)
        }
    }

    fun onWifiOnlyChange(enabled: Boolean) {
        viewModelScope.launch {
            preferencesStore.setWifiOnlyDownload(enabled)
        }
    }

    fun onAutoDescribeChange(enabled: Boolean) {
        viewModelScope.launch {
            preferencesStore.setAutoDescribePhotos(enabled)
        }
    }

    fun onRequestDeleteModel() {
        localState.update { it.copy(showDeleteConfirmDialog = true) }
    }

    fun onDismissDeleteDialog() {
        localState.update { it.copy(showDeleteConfirmDialog = false) }
    }

    fun onConfirmDeleteModel() {
        val artifact = localState.value.artifact ?: return
        val activeDownloader = downloader ?: return
        localState.update { it.copy(showDeleteConfirmDialog = false) }
        activeDownloadJob?.cancel()
        activeDownloadJob = null
        val scope = downloadScope ?: viewModelScope
        scope.launch {
            onBeforeDeleteModel()
            activeDownloader.deleteModel(artifact)
            val insufficient = !activeDownloader.hasSufficientFreeSpace(artifact)
            localState.update { it.copy(hasInsufficientStorage = insufficient) }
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
