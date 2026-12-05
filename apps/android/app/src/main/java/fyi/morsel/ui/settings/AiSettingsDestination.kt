package fyi.morsel.ui.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import fyi.morsel.AppDependencies

@Composable
internal fun AiSettingsDestination(dependencies: AppDependencies, onNavigateBack: () -> Unit) {
    val viewModel: AiSettingsViewModel = viewModel(
        factory = AiSettingsViewModel.factory(
            npuCapabilityDetector = dependencies.npuCapabilityDetector,
            preferencesStore = dependencies.aiPreferencesStore,
            downloader = dependencies.gemmaModelDownloader,
            downloadScope = dependencies.aiDownloadScope,
            onBeforeDeleteModel = { dependencies.photoAnalyzer?.unloadAndAwait() }
        )
    )
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()

    AiSettingsScreen(
        uiState = uiState,
        onDownloadClick = { viewModel.onDownloadClick() },
        onConfirmMeteredDownload = viewModel::onConfirmMeteredDownload,
        onDismissMeteredDialog = viewModel::onDismissMeteredDialog,
        onCancelDownload = viewModel::onCancelDownload,
        onWifiOnlyChange = viewModel::onWifiOnlyChange,
        onAutoDescribeChange = viewModel::onAutoDescribeChange,
        onRequestDeleteModel = viewModel::onRequestDeleteModel,
        onConfirmDeleteModel = viewModel::onConfirmDeleteModel,
        onDismissDeleteDialog = viewModel::onDismissDeleteDialog,
        onRefreshStorage = viewModel::onRefreshStorageAvailability,
        onRetryLoad = viewModel::onRetryLoad,
        onDismissActionError = viewModel::onDismissActionError,
        onNavigateBack = onNavigateBack
    )
}
