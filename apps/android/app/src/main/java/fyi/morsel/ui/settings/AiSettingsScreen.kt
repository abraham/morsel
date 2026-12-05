package fyi.morsel.ui.settings

import android.text.format.Formatter
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import fyi.morsel.R
import fyi.morsel.data.ai.AiModelCatalog
import fyi.morsel.data.ai.AiPreferences
import fyi.morsel.data.ai.GemmaModelArtifact
import fyi.morsel.data.ai.GemmaModelDownloader
import fyi.morsel.data.ai.ModelDownloadError
import fyi.morsel.data.ai.ModelDownloadState
import fyi.morsel.data.ai.NpuCapability
import fyi.morsel.data.ai.NpuVendor
import fyi.morsel.data.ai.UnsupportedReason
import fyi.morsel.ui.common.MaxContentWidth
import fyi.morsel.ui.common.MorselDelayedLoadingIndicator
import fyi.morsel.ui.common.MorselErrorBanner
import fyi.morsel.ui.common.MorselLoadErrorState
import fyi.morsel.ui.common.morselScaffoldWindowInsets
import fyi.morsel.ui.theme.MorselPreviewLightDark
import java.io.File

@Composable
fun AiSettingsScreen(
    uiState: AiSettingsUiState,
    onDownloadClick: () -> Unit,
    onConfirmMeteredDownload: () -> Unit,
    onDismissMeteredDialog: () -> Unit,
    onCancelDownload: () -> Unit,
    onWifiOnlyChange: (Boolean) -> Unit,
    onAutoDescribeChange: (Boolean) -> Unit,
    onRequestDeleteModel: () -> Unit,
    onConfirmDeleteModel: () -> Unit,
    onDismissDeleteDialog: () -> Unit,
    onNavigateBack: () -> Unit,
    modifier: Modifier = Modifier,
    onRefreshStorage: () -> Unit = {},
    onRetryLoad: () -> Unit = {},
    onDismissActionError: () -> Unit = {}
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                onRefreshStorage()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        contentWindowInsets = morselScaffoldWindowInsets(),
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = stringResource(R.string.ai_settings_title),
                        style = MaterialTheme.typography.titleLarge
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.action_navigate_back)
                        )
                    }
                }
            )
        }
    ) { innerPadding ->
        if (uiState.isLoading) {
            MorselDelayedLoadingIndicator(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            )
            return@Scaffold
        }
        if (uiState.loadError) {
            MorselLoadErrorState(
                onRetry = onRetryLoad,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            )
            return@Scaffold
        }
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            horizontalAlignment = Alignment.CenterHorizontally,
            contentPadding = PaddingValues(vertical = 8.dp)
        ) {
            if (uiState.actionError) {
                item(key = "action_error") {
                    MorselErrorBanner(
                        message = stringResource(R.string.action_error_generic),
                        actionLabel = stringResource(R.string.action_confirm),
                        onAction = onDismissActionError,
                        modifier = Modifier
                            .fillMaxWidth()
                            .widthIn(max = MaxContentWidth)
                            .padding(horizontal = 16.dp, vertical = 8.dp)
                    )
                }
            }

            when (val capability = uiState.capability) {
                is NpuCapability.Supported -> {
                    val artifact = uiState.artifact
                    if (artifact == null) {
                        item(key = "unsupported_missing_artifact") {
                            UnsupportedNpuCard(
                                capability = NpuCapability.Unsupported(
                                    socModel = capability.socModel,
                                    reason = UnsupportedReason.UNSUPPORTED_SOC
                                ),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .widthIn(max = MaxContentWidth)
                                    .padding(16.dp)
                            )
                        }
                    } else {
                        item(key = "model_header") {
                            AiSectionHeading(
                                text = stringResource(R.string.ai_settings_section_model),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .widthIn(max = MaxContentWidth)
                            )
                        }

                        item(key = "model_section") {
                            SupportedModelSection(
                                capability = capability,
                                artifact = artifact,
                                preferences = uiState.preferences,
                                downloadState = uiState.downloadState,
                                hasInsufficientStorage = uiState.hasInsufficientStorage,
                                onDownloadClick = onDownloadClick,
                                onCancelDownload = onCancelDownload,
                                onWifiOnlyChange = onWifiOnlyChange,
                                onRequestDeleteModel = onRequestDeleteModel,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .widthIn(max = MaxContentWidth)
                                    .padding(horizontal = 16.dp, vertical = 8.dp)
                            )
                        }

                        if (uiState.downloadState is ModelDownloadState.Ready) {
                            item(key = "features_divider") {
                                HorizontalDivider(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .widthIn(max = MaxContentWidth)
                                        .padding(horizontal = 16.dp, vertical = 8.dp),
                                    color = MaterialTheme.colorScheme.outlineVariant
                                )
                                AiSectionHeading(
                                    text = stringResource(R.string.ai_settings_section_features),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .widthIn(max = MaxContentWidth)
                                )
                            }

                            item(key = "auto_describe_row") {
                                AutoDescribeRow(
                                    enabled = uiState.preferences.autoDescribePhotos,
                                    onToggle = onAutoDescribeChange,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .widthIn(max = MaxContentWidth)
                                        .padding(horizontal = 16.dp, vertical = 4.dp)
                                )
                            }
                        }

                        item(key = "privacy_section") {
                            HorizontalDivider(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .widthIn(max = MaxContentWidth)
                                    .padding(horizontal = 16.dp, vertical = 8.dp),
                                color = MaterialTheme.colorScheme.outlineVariant
                            )
                            AiSectionHeading(
                                text = stringResource(R.string.ai_settings_section_privacy),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .widthIn(max = MaxContentWidth)
                            )
                            Text(
                                text = stringResource(R.string.ai_settings_privacy_body),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .widthIn(max = MaxContentWidth)
                                    .padding(horizontal = 16.dp, vertical = 4.dp)
                            )
                        }
                    }
                }

                is NpuCapability.Unsupported -> {
                    item(key = "unsupported_card") {
                        UnsupportedNpuCard(
                            capability = capability,
                            modifier = Modifier
                                .fillMaxWidth()
                                .widthIn(max = MaxContentWidth)
                                .padding(16.dp)
                        )
                    }
                }

                null -> Unit
            }
        }
    }

    val artifact = uiState.artifact
    if (uiState.showMeteredConfirmDialog && artifact != null) {
        val formattedSize = Formatter.formatShortFileSize(context, artifact.expectedSizeBytes)
        AlertDialog(
            onDismissRequest = onDismissMeteredDialog,
            title = { Text(text = stringResource(R.string.ai_settings_metered_dialog_title)) },
            text = { Text(text = stringResource(R.string.ai_settings_metered_dialog_body, formattedSize)) },
            confirmButton = {
                TextButton(onClick = onConfirmMeteredDownload) {
                    Text(text = stringResource(R.string.ai_settings_metered_confirm))
                }
            },
            dismissButton = {
                TextButton(onClick = onDismissMeteredDialog) {
                    Text(text = stringResource(R.string.ai_settings_metered_wait))
                }
            }
        )
    }

    if (uiState.showDeleteConfirmDialog && artifact != null) {
        val formattedSize = Formatter.formatShortFileSize(context, artifact.expectedSizeBytes)
        AlertDialog(
            onDismissRequest = onDismissDeleteDialog,
            title = { Text(text = stringResource(R.string.ai_settings_delete_dialog_title)) },
            text = { Text(text = stringResource(R.string.ai_settings_delete_dialog_body, formattedSize)) },
            confirmButton = {
                TextButton(onClick = onConfirmDeleteModel) {
                    Text(text = stringResource(R.string.ai_settings_delete_confirm))
                }
            },
            dismissButton = {
                TextButton(onClick = onDismissDeleteDialog) {
                    Text(text = stringResource(R.string.action_cancel))
                }
            }
        )
    }
}

@Composable
private fun AiSectionHeading(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.primary,
        modifier = modifier
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .semantics { heading() }
    )
}

@Composable
private fun UnsupportedNpuCard(capability: NpuCapability.Unsupported, modifier: Modifier = Modifier) {
    val reasonRes = when (capability.reason) {
        UnsupportedReason.UNSUPPORTED_SOC -> R.string.ai_settings_unavailable_soc
        UnsupportedReason.INSUFFICIENT_RAM -> R.string.ai_settings_unavailable_ram
        UnsupportedReason.EMULATOR_OR_ABI_UNSUPPORTED -> R.string.ai_settings_unavailable_abi
        UnsupportedReason.MISSING_NPU_RUNTIME -> R.string.ai_settings_unavailable_runtime
    }
    val hardwareLabel = capability.socModel ?: stringResource(R.string.ai_settings_detected_hardware_unknown)

    Card(
        modifier = modifier,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = stringResource(R.string.ai_settings_unavailable_title),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = stringResource(reasonRes),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = stringResource(R.string.ai_settings_detected_hardware, hardwareLabel),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun SupportedModelSection(
    capability: NpuCapability.Supported,
    artifact: GemmaModelArtifact,
    preferences: AiPreferences,
    downloadState: ModelDownloadState,
    hasInsufficientStorage: Boolean,
    onDownloadClick: () -> Unit,
    onCancelDownload: () -> Unit,
    onWifiOnlyChange: (Boolean) -> Unit,
    onRequestDeleteModel: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val formattedTotalSize = Formatter.formatShortFileSize(context, artifact.expectedSizeBytes)
    val isReady = downloadState is ModelDownloadState.Ready

    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = artifact.displayName,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f)
            )
            if (isReady) {
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = MaterialTheme.colorScheme.primaryContainer
                ) {
                    Text(
                        text = stringResource(R.string.ai_settings_model_ready_badge),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }
            }
        }

        if (!isReady) {
            Text(
                text = stringResource(R.string.ai_settings_model_description),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        Text(
            text = stringResource(
                if (isReady) R.string.ai_settings_model_ready_meta else R.string.ai_settings_model_meta,
                formattedTotalSize,
                capability.displayName
            ),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        when (downloadState) {
            ModelDownloadState.Idle,
            is ModelDownloadState.Failed -> {
                val showStorageWarning = hasInsufficientStorage ||
                    (
                        downloadState is ModelDownloadState.Failed &&
                            downloadState.error == ModelDownloadError.INSUFFICIENT_STORAGE
                        )
                if (showStorageWarning) {
                    val required = Formatter.formatShortFileSize(
                        context,
                        artifact.expectedSizeBytes + GemmaModelDownloader.FREE_SPACE_HEADROOM_BYTES
                    )
                    Text(
                        text = stringResource(R.string.ai_settings_error_storage, required),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error
                    )
                } else if (downloadState is ModelDownloadState.Failed &&
                    downloadState.error != ModelDownloadError.METERED_NETWORK_BLOCKED
                ) {
                    val errorText = when (downloadState.error) {
                        ModelDownloadError.NETWORK_ERROR -> stringResource(R.string.ai_settings_error_network)

                        ModelDownloadError.VERIFICATION_FAILED ->
                            stringResource(R.string.ai_settings_error_verification)

                        ModelDownloadError.IO_ERROR -> stringResource(R.string.ai_settings_error_io)

                        ModelDownloadError.INSUFFICIENT_STORAGE,
                        ModelDownloadError.METERED_NETWORK_BLOCKED -> ""
                    }
                    Text(
                        text = errorText,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error
                    )
                }

                WifiOnlyRow(
                    enabled = preferences.wifiOnlyDownload,
                    onToggle = onWifiOnlyChange
                )

                Button(
                    onClick = onDownloadClick,
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 48.dp)
                ) {
                    Text(text = stringResource(R.string.ai_settings_download_button, formattedTotalSize))
                }
            }

            is ModelDownloadState.Downloading -> {
                val downloadedText = Formatter.formatShortFileSize(context, downloadState.downloadedBytes)
                val percent = (downloadState.progress * 100f).toInt()
                LinearProgressIndicator(
                    progress = { downloadState.progress },
                    modifier = Modifier.fillMaxWidth()
                )
                Text(
                    text = if (downloadState.waitingForWifi) {
                        stringResource(R.string.ai_settings_waiting_for_wifi)
                    } else {
                        stringResource(
                            R.string.ai_settings_downloading_progress,
                            downloadedText,
                            formattedTotalSize,
                            percent
                        )
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                OutlinedButton(
                    onClick = onCancelDownload,
                    modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                ) {
                    Text(text = stringResource(R.string.action_cancel))
                }
            }

            is ModelDownloadState.Verifying -> {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                Text(
                    text = stringResource(R.string.ai_settings_verifying),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            is ModelDownloadState.Ready -> {
                Spacer(modifier = Modifier.height(4.dp))
                OutlinedButton(
                    onClick = onRequestDeleteModel,
                    modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                ) {
                    Text(text = stringResource(R.string.ai_settings_delete_button))
                }
            }
        }
    }
}

@Composable
private fun WifiOnlyRow(enabled: Boolean, onToggle: (Boolean) -> Unit, modifier: Modifier = Modifier) {
    val switchCd = stringResource(R.string.ai_settings_wifi_only_cd)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 56.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(
            text = stringResource(R.string.ai_settings_wifi_only_title),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f)
        )
        Switch(
            checked = enabled,
            onCheckedChange = onToggle,
            modifier = Modifier
                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                .semantics { contentDescription = switchCd }
        )
    }
}

@Composable
private fun AutoDescribeRow(enabled: Boolean, onToggle: (Boolean) -> Unit, modifier: Modifier = Modifier) {
    val switchCd = stringResource(R.string.ai_settings_auto_describe_cd)
    Row(
        modifier = modifier.defaultMinSize(minHeight = 64.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Text(
                text = stringResource(R.string.ai_settings_auto_describe_title),
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = stringResource(R.string.ai_settings_auto_describe_body),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Switch(
            checked = enabled,
            onCheckedChange = onToggle,
            modifier = Modifier
                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                .semantics { contentDescription = switchCd }
        )
    }
}

@MorselPreviewLightDark
@Composable
private fun AiSettingsSupportedPreview() {
    val capability = NpuCapability.Supported(
        vendor = NpuVendor.GOOGLE_TENSOR,
        socModel = "Tensor G5",
        displayName = "Google Tensor G5 NPU",
        artifactId = "gemma-4-e2b-it-google-tensor-g5"
    )
    AiSettingsScreen(
        uiState = AiSettingsUiState(
            isLoading = false,
            capability = capability,
            artifact = AiModelCatalog.findForCapability(capability),
            downloadState = ModelDownloadState.Idle
        ),
        onDownloadClick = {},
        onConfirmMeteredDownload = {},
        onDismissMeteredDialog = {},
        onCancelDownload = {},
        onWifiOnlyChange = {},
        onAutoDescribeChange = {},
        onRequestDeleteModel = {},
        onConfirmDeleteModel = {},
        onDismissDeleteDialog = {},
        onNavigateBack = {}
    )
}

@MorselPreviewLightDark
@Composable
private fun AiSettingsReadyPreview() {
    val capability = NpuCapability.Supported(
        vendor = NpuVendor.GOOGLE_TENSOR,
        socModel = "Tensor G5",
        displayName = "Google Tensor G5 NPU",
        artifactId = "gemma-4-e2b-it-google-tensor-g5"
    )
    val artifact = AiModelCatalog.findForCapability(capability)!!
    AiSettingsScreen(
        uiState = AiSettingsUiState(
            isLoading = false,
            capability = capability,
            artifact = artifact,
            downloadState = ModelDownloadState.Ready(artifact.id, File("/tmp/${artifact.fileName}"))
        ),
        onDownloadClick = {},
        onConfirmMeteredDownload = {},
        onDismissMeteredDialog = {},
        onCancelDownload = {},
        onWifiOnlyChange = {},
        onAutoDescribeChange = {},
        onRequestDeleteModel = {},
        onConfirmDeleteModel = {},
        onDismissDeleteDialog = {},
        onNavigateBack = {}
    )
}

@MorselPreviewLightDark
@Composable
private fun AiSettingsUnsupportedPreview() {
    AiSettingsScreen(
        uiState = AiSettingsUiState(
            isLoading = false,
            capability = NpuCapability.Unsupported(
                socModel = "Tensor G4",
                reason = UnsupportedReason.UNSUPPORTED_SOC
            )
        ),
        onDownloadClick = {},
        onConfirmMeteredDownload = {},
        onDismissMeteredDialog = {},
        onCancelDownload = {},
        onWifiOnlyChange = {},
        onAutoDescribeChange = {},
        onRequestDeleteModel = {},
        onConfirmDeleteModel = {},
        onDismissDeleteDialog = {},
        onNavigateBack = {}
    )
}
