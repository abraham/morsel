package fyi.morsel.ui.sync

import android.Manifest
import android.content.pm.PackageManager
import android.util.Log
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import fyi.morsel.R
import fyi.morsel.data.sync.SyncJoinMode
import fyi.morsel.data.sync.SyncQrCodec
import fyi.morsel.navigation.SyncPairMode
import fyi.morsel.ui.common.IncognitoTextInput
import fyi.morsel.ui.common.MaxContentWidth
import fyi.morsel.ui.common.SecureScreenEffect
import fyi.morsel.ui.common.morselScaffoldWindowInsets
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

private const val TAG = "SyncPairDeviceScreen"

@Composable
fun SyncPairDeviceScreen(
    uiState: SyncPairUiState,
    hasCamera: Boolean,
    onToggleIncludePassword: (Boolean) -> Unit,
    onShowNewQrCode: () -> Unit,
    onQrCodeScanned: (String) -> Unit,
    onPasswordInputChanged: (String) -> Unit,
    onTogglePasswordVisibility: () -> Unit,
    onSubmitPassword: () -> Unit,
    onSelectJoinMode: (SyncJoinMode) -> Unit,
    onConfirmJoin: () -> Unit,
    onCancelJoin: () -> Unit,
    onUseRecoveryPhraseInstead: () -> Unit,
    onNavigateBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    // Section 8.2: MUST enable FLAG_SECURE while mounted and restore prior window flags on disposal.
    SecureScreenEffect()

    Scaffold(
        modifier = modifier.fillMaxSize(),
        contentWindowInsets = morselScaffoldWindowInsets(),
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = stringResource(
                            if (uiState.mode == SyncPairMode.SHOW_QR) {
                                R.string.sync_pair_show_title
                            } else {
                                R.string.sync_pair_scan_title
                            }
                        ),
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
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = MaxContentWidth),
                verticalArrangement = Arrangement.spacedBy(16.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                when (uiState.step) {
                    SyncPairStep.SHOW_QR -> ShowQrContent(
                        uiState = uiState,
                        onToggleIncludePassword = onToggleIncludePassword,
                        onUseRecoveryPhraseInstead = onUseRecoveryPhraseInstead
                    )

                    SyncPairStep.QR_HIDDEN -> QrHiddenContent(
                        onShowNewQrCode = onShowNewQrCode,
                        onUseRecoveryPhraseInstead = onUseRecoveryPhraseInstead
                    )

                    SyncPairStep.SCAN_QR -> ScanQrContent(
                        hasCamera = hasCamera,
                        uiState = uiState,
                        onQrCodeScanned = onQrCodeScanned,
                        onUseRecoveryPhraseInstead = onUseRecoveryPhraseInstead
                    )

                    SyncPairStep.ENTER_PASSWORD -> EnterPasswordContent(
                        uiState = uiState,
                        onPasswordInputChanged = onPasswordInputChanged,
                        onTogglePasswordVisibility = onTogglePasswordVisibility,
                        onSubmitPassword = onSubmitPassword,
                        onCancel = onCancelJoin
                    )

                    SyncPairStep.CONFIRM_JOIN -> ConfirmJoinContent(
                        uiState = uiState,
                        onSelectJoinMode = onSelectJoinMode,
                        onConfirmJoin = onConfirmJoin,
                        onCancelJoin = onCancelJoin
                    )

                    SyncPairStep.JOINED -> Unit
                }
            }
        }
    }
}

@Composable
private fun ShowQrContent(
    uiState: SyncPairUiState,
    onToggleIncludePassword: (Boolean) -> Unit,
    onUseRecoveryPhraseInstead: () -> Unit
) {
    Text(
        text = stringResource(R.string.sync_pair_show_instructions),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.fillMaxWidth()
    )

    val bitmap = remember(uiState.qrMatrix) {
        uiState.qrMatrix?.let(SyncQrCodec::renderBitmap)
    }

    // Black-on-white QR inside an explicit white quiet-zone container (even in dark theme).
    Surface(
        color = Color.White,
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier.sizeIn(maxWidth = 280.dp, maxHeight = 280.dp)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(1f)
                .padding(16.dp),
            contentAlignment = Alignment.Center
        ) {
            if (bitmap != null) {
                Image(
                    bitmap = bitmap.asImageBitmap(),
                    contentDescription = stringResource(R.string.sync_pair_qr_cd),
                    modifier = Modifier.fillMaxSize()
                )
            }
        }
    }

    Text(
        text = stringResource(R.string.sync_pair_countdown, uiState.remainingSeconds),
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = 56.dp)
                .clickable(
                    role = Role.Switch,
                    onClick = { onToggleIncludePassword(!uiState.includePasswordInQr) }
                )
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.sync_pair_include_password_title),
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = stringResource(R.string.sync_pair_include_password_summary),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Switch(checked = uiState.includePasswordInQr, onCheckedChange = null)
        }
    }

    TextButton(
        onClick = onUseRecoveryPhraseInstead,
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 48.dp)
    ) {
        Text(text = stringResource(R.string.sync_pair_use_phrase_instead))
    }
}

@Composable
private fun QrHiddenContent(onShowNewQrCode: () -> Unit, onUseRecoveryPhraseInstead: () -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = stringResource(R.string.sync_pair_hidden_title),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = stringResource(R.string.sync_pair_hidden_body),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }

    Button(
        onClick = onShowNewQrCode,
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 48.dp)
    ) {
        Text(text = stringResource(R.string.sync_pair_show_new_qr))
    }

    TextButton(
        onClick = onUseRecoveryPhraseInstead,
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 48.dp)
    ) {
        Text(text = stringResource(R.string.sync_pair_use_phrase_instead))
    }
}

@Composable
private fun ScanQrContent(
    hasCamera: Boolean,
    uiState: SyncPairUiState,
    onQrCodeScanned: (String) -> Unit,
    onUseRecoveryPhraseInstead: () -> Unit
) {
    if (!hasCamera) {
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
        ) {
            Text(
                text = stringResource(R.string.sync_pair_no_camera_body),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(16.dp)
            )
        }
    } else {
        val context = LocalContext.current
        var cameraGranted by remember {
            mutableStateOf(
                ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                    PackageManager.PERMISSION_GRANTED
            )
        }
        var cameraUnavailable by remember { mutableStateOf(false) }
        val permissionLauncher = rememberLauncherForActivityResult(
            contract = remember { ActivityResultContracts.RequestPermission() }
        ) { granted ->
            cameraGranted = granted
            if (granted) cameraUnavailable = false
        }

        LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
            val grantedNow = ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED
            cameraGranted = grantedNow
            if (grantedNow) cameraUnavailable = false
        }

        if (!cameraGranted) {
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text(
                        text = stringResource(R.string.sync_pair_camera_permission_body),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Button(
                        onClick = { permissionLauncher.launch(Manifest.permission.CAMERA) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 48.dp)
                    ) {
                        Text(text = stringResource(R.string.sync_pair_camera_permission_action))
                    }
                }
            }
        } else if (cameraUnavailable) {
            QrCameraUnavailableCard(onRetry = { cameraUnavailable = false })
        } else {
            Text(
                text = stringResource(R.string.sync_pair_scan_instructions),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.fillMaxWidth()
            )
            QrCameraScannerBox(
                onQrDetected = onQrCodeScanned,
                onCameraUnavailable = { cameraUnavailable = true },
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(1f)
                    .clip(RoundedCornerShape(16.dp))
            )
        }
    }

    if (uiState.isBusy) {
        Text(
            text = stringResource(R.string.sync_pair_verifying),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }

    uiState.error?.let { error ->
        SyncPairErrorText(error = error)
    }

    TextButton(
        onClick = onUseRecoveryPhraseInstead,
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 48.dp)
    ) {
        Text(text = stringResource(R.string.sync_pair_use_phrase_instead))
    }
}

@Composable
internal fun QrCameraUnavailableCard(onRetry: () -> Unit, modifier: Modifier = Modifier) {
    Card(
        modifier = modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = stringResource(R.string.sync_pair_camera_unavailable_body),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
            )
            OutlinedButton(
                onClick = onRetry,
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 48.dp)
            ) {
                Text(text = stringResource(R.string.action_retry))
            }
        }
    }
}

@Composable
private fun QrCameraScannerBox(
    onQrDetected: (String) -> Unit,
    onCameraUnavailable: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val currentOnQrDetected by rememberUpdatedState(onQrDetected)
    val currentOnCameraUnavailable by rememberUpdatedState(onCameraUnavailable)
    val previewView = remember {
        PreviewView(context).apply {
            scaleType = PreviewView.ScaleType.FILL_CENTER
        }
    }

    DisposableEffect(lifecycleOwner, previewView) {
        val analysisExecutor = Executors.newSingleThreadExecutor()
        val cameraProviderFuture = ProcessCameraProvider.getInstance(context)
        val disposed = AtomicBoolean(false)
        var provider: ProcessCameraProvider? = null
        var imageAnalysis: ImageAnalysis? = null

        cameraProviderFuture.addListener(
            {
                if (disposed.get()) return@addListener
                try {
                    val cameraProvider = cameraProviderFuture.get()
                    val cameraSelector = selectScannerCamera(cameraProvider)
                    if (cameraSelector == null) {
                        currentOnCameraUnavailable()
                        return@addListener
                    }
                    val preview = Preview.Builder().build().also {
                        it.surfaceProvider = previewView.surfaceProvider
                    }
                    val analysis = ImageAnalysis.Builder()
                        .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                        .build()
                    analysis.setAnalyzer(analysisExecutor) { imageProxy ->
                        val decoded = if (disposed.get()) {
                            imageProxy.close()
                            null
                        } else {
                            decodeQrFromImageProxy(imageProxy)
                        }
                        if (decoded != null && !disposed.get()) {
                            previewView.post {
                                if (!disposed.get()) currentOnQrDetected(decoded)
                            }
                        }
                    }
                    provider = cameraProvider
                    imageAnalysis = analysis
                    cameraProvider.unbindAll()
                    cameraProvider.bindToLifecycle(lifecycleOwner, cameraSelector, preview, analysis)
                } catch (e: Exception) {
                    Log.w(TAG, "QR scanner camera unavailable", e)
                    currentOnCameraUnavailable()
                }
            },
            ContextCompat.getMainExecutor(context)
        )

        onDispose {
            disposed.set(true)
            imageAnalysis?.clearAnalyzer()
            provider?.unbindAll()
            analysisExecutor.shutdown()
        }
    }

    AndroidView(
        factory = { previewView },
        modifier = modifier
    )
}

private fun selectScannerCamera(cameraProvider: ProcessCameraProvider): CameraSelector? = when {
    cameraProvider.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA) -> CameraSelector.DEFAULT_BACK_CAMERA
    cameraProvider.hasCamera(CameraSelector.DEFAULT_FRONT_CAMERA) -> CameraSelector.DEFAULT_FRONT_CAMERA
    else -> null
}

private fun decodeQrFromImageProxy(imageProxy: ImageProxy): String? = try {
    val yPlane = imageProxy.planes[0]
    val width = imageProxy.width
    val height = imageProxy.height
    val rowStride = yPlane.rowStride
    val buffer = yPlane.buffer
    val luminance = ByteArray(width * height)
    if (rowStride == width) {
        buffer.get(luminance, 0, width * height)
    } else {
        for (row in 0 until height) {
            buffer.position(row * rowStride)
            buffer.get(luminance, row * width, width)
        }
    }
    SyncQrCodec.decodeFromYuvLuminance(luminance, width, height)
} catch (e: Exception) {
    Log.w(TAG, "QR frame analysis failed", e)
    null
} finally {
    imageProxy.close()
}

@Composable
private fun EnterPasswordContent(
    uiState: SyncPairUiState,
    onPasswordInputChanged: (String) -> Unit,
    onTogglePasswordVisibility: () -> Unit,
    onSubmitPassword: () -> Unit,
    onCancel: () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = stringResource(R.string.sync_pair_password_prompt_title),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = stringResource(
                    R.string.sync_pair_password_prompt_body,
                    uiState.scannedHost.orEmpty(),
                    uiState.scannedUsername.orEmpty()
                ),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }

    IncognitoTextInput {
        OutlinedTextField(
            value = uiState.passwordInput,
            onValueChange = onPasswordInputChanged,
            label = { Text(stringResource(R.string.sync_setup_password_label)) },
            singleLine = true,
            enabled = !uiState.isBusy,
            visualTransformation = if (uiState.passwordVisible) {
                VisualTransformation.None
            } else {
                PasswordVisualTransformation()
            },
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Password,
                imeAction = ImeAction.Done
            ),
            trailingIcon = {
                IconButton(onClick = onTogglePasswordVisibility) {
                    Icon(
                        painter = painterResource(
                            if (uiState.passwordVisible) R.drawable.ic_visibility_off else R.drawable.ic_visibility
                        ),
                        contentDescription = stringResource(
                            if (uiState.passwordVisible) {
                                R.string.sync_setup_hide_password_cd
                            } else {
                                R.string.sync_setup_show_password_cd
                            }
                        )
                    )
                }
            },
            modifier = Modifier.fillMaxWidth()
        )
    }

    uiState.error?.let { SyncPairErrorText(it) }

    Button(
        onClick = onSubmitPassword,
        enabled = !uiState.isBusy,
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 48.dp)
    ) {
        Text(
            text = stringResource(
                if (uiState.isBusy) R.string.sync_pair_verifying else R.string.sync_pair_continue_action
            )
        )
    }

    TextButton(
        onClick = onCancel,
        enabled = !uiState.isBusy,
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 48.dp)
    ) {
        Text(text = stringResource(R.string.action_cancel))
    }
}

@Composable
private fun ConfirmJoinContent(
    uiState: SyncPairUiState,
    onSelectJoinMode: (SyncJoinMode) -> Unit,
    onConfirmJoin: () -> Unit,
    onCancelJoin: () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(
                text = stringResource(R.string.sync_pair_confirm_title),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = stringResource(R.string.sync_pair_confirm_host, uiState.scannedHost.orEmpty()),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = stringResource(R.string.sync_pair_confirm_vault_prefix, uiState.scannedVaultIdPrefix.orEmpty()),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }

    if (uiState.hasExistingLocalData) {
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = stringResource(R.string.sync_pair_join_existing_data_heading),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface
                )
                JoinModeOptionRow(
                    title = stringResource(R.string.sync_pair_join_merge_title),
                    summary = stringResource(R.string.sync_pair_join_merge_summary),
                    selected = uiState.selectedJoinMode == SyncJoinMode.MERGE,
                    onClick = { onSelectJoinMode(SyncJoinMode.MERGE) }
                )
                JoinModeOptionRow(
                    title = stringResource(R.string.sync_pair_join_replace_title),
                    summary = stringResource(R.string.sync_pair_join_replace_summary),
                    selected = uiState.selectedJoinMode == SyncJoinMode.REPLACE,
                    onClick = { onSelectJoinMode(SyncJoinMode.REPLACE) }
                )
            }
        }
    }

    uiState.error?.let { SyncPairErrorText(it) }

    Button(
        onClick = onConfirmJoin,
        enabled = !uiState.isBusy,
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 48.dp)
    ) {
        Text(
            text = stringResource(
                if (uiState.isBusy) R.string.sync_pair_joining else R.string.sync_pair_join_action
            )
        )
    }

    OutlinedButton(
        onClick = onCancelJoin,
        enabled = !uiState.isBusy,
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 48.dp)
    ) {
        Text(text = stringResource(R.string.action_cancel))
    }
}

@Composable
private fun JoinModeOptionRow(title: String, summary: String, selected: Boolean, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 48.dp)
            .clickable(role = Role.RadioButton, onClick = onClick)
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        RadioButton(selected = selected, onClick = null)
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = summary,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun SyncPairErrorText(error: SyncPairError) {
    val message = stringResource(
        when (error) {
            SyncPairError.INVALID_QR -> R.string.sync_pair_error_invalid_qr
            SyncPairError.WRONG_KEY -> R.string.sync_pair_error_wrong_key
            SyncPairError.VAULT_NOT_FOUND -> R.string.sync_pair_error_vault_not_found
            SyncPairError.AUTH_FAILED -> R.string.sync_setup_error_auth
            SyncPairError.JOIN_FAILED -> R.string.sync_pair_error_join_failed
        }
    )
    Text(
        text = message,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.error,
        modifier = Modifier
            .fillMaxWidth()
            .semantics { liveRegion = LiveRegionMode.Polite }
    )
}
