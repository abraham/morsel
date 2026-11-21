package fyi.morsel.ui.capture

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import coil3.ImageLoader
import coil3.compose.AsyncImage
import fyi.morsel.R
import fyi.morsel.data.photo.EncryptedPhotoRequest

@Composable
fun CaptureScreen(
    uiState: CaptureUiState,
    imageLoader: ImageLoader?,
    returnToEditor: Boolean,
    onCapturedJpeg: (ByteArray, Int) -> Unit,
    onImportUris: (List<Uri>) -> Unit,
    onRemovePhoto: (String) -> Unit,
    onSkip: () -> Unit,
    onNext: (List<String>) -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    var hasCameraPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED
        )
    }
    var cameraUnavailable by remember { mutableStateOf(false) }

    // Contracts are remembered because rememberLauncherForActivityResult re-registers the launcher
    // whenever the contract instance changes, which would otherwise happen on every recomposition.
    val permissionLauncher = rememberLauncherForActivityResult(
        contract = remember { ActivityResultContracts.RequestPermission() }
    ) { granted ->
        hasCameraPermission = granted
    }

    LaunchedEffect(Unit) {
        if (!hasCameraPermission) {
            permissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    val singlePhotoPicker = rememberLauncherForActivityResult(
        contract = remember { ActivityResultContracts.PickVisualMedia() }
    ) { uri ->
        if (uri != null) onImportUris(listOf(uri))
    }

    val multiMax = uiState.remainingSlots.coerceAtLeast(2)
    val multiPhotoPicker = rememberLauncherForActivityResult(
        contract = remember(multiMax) { ActivityResultContracts.PickMultipleVisualMedia(maxItems = multiMax) }
    ) { uris ->
        if (uris.isNotEmpty()) onImportUris(uris)
    }

    val openGallery = {
        val request = PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
        if (uiState.remainingSlots <= 1) {
            singlePhotoPicker.launch(request)
        } else {
            multiPhotoPicker.launch(request)
        }
    }

    val imageCapture = remember {
        ImageCapture.Builder()
            .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
            .build()
    }

    BackHandler(onBack = onCancel)

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Color.Black)
    ) {
        if (hasCameraPermission && !cameraUnavailable) {
            CameraPreviewView(
                imageCapture = imageCapture,
                onCameraUnavailable = { cameraUnavailable = true },
                modifier = Modifier.fillMaxSize()
            )
        } else {
            CameraPermissionFallback(
                permissionDenied = !hasCameraPermission,
                onRequestPermission = { permissionLauncher.launch(Manifest.permission.CAMERA) },
                onOpenGallery = openGallery,
                canOpenGallery = uiState.canAddMore,
                modifier = Modifier.fillMaxSize()
            )
        }

        // Top overlay: Close, photo counter, Skip / Next
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(horizontal = 12.dp, vertical = 8.dp)
                .align(Alignment.TopCenter),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(
                onClick = onCancel,
                colors = IconButtonDefaults.iconButtonColors(
                    containerColor = Color.Black.copy(alpha = 0.45f),
                    contentColor = Color.White
                )
            ) {
                Icon(
                    imageVector = Icons.Filled.Close,
                    contentDescription = stringResource(R.string.capture_close_cd)
                )
            }

            val counterCd = pluralStringResource(
                R.plurals.capture_counter_cd,
                uiState.maxPhotos,
                uiState.photoFileNames.size,
                uiState.maxPhotos
            )
            Surface(
                shape = RoundedCornerShape(999.dp),
                color = Color.Black.copy(alpha = 0.55f),
                modifier = Modifier.semantics {
                    contentDescription = counterCd
                    liveRegion = LiveRegionMode.Polite
                }
            ) {
                Text(
                    text = stringResource(
                        R.string.capture_counter,
                        uiState.photoFileNames.size,
                        uiState.maxPhotos
                    ),
                    style = MaterialTheme.typography.labelMedium,
                    color = Color.White,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                )
            }

            if (uiState.photoFileNames.isEmpty() && !returnToEditor) {
                TextButton(onClick = onSkip) {
                    Text(
                        text = stringResource(R.string.capture_skip_photo),
                        color = Color.White
                    )
                }
            } else {
                Button(
                    onClick = { onNext(uiState.photoFileNames) },
                    enabled = uiState.photoFileNames.isNotEmpty() && !uiState.isProcessing
                ) {
                    Text(
                        text = stringResource(
                            if (returnToEditor) R.string.capture_done else R.string.action_next
                        )
                    )
                }
            }
        }

        // Bottom overlay: error message, thumbnail tray, gallery & shutter controls
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.BottomCenter)
                .background(Color.Black.copy(alpha = 0.55f))
                .navigationBarsPadding()
                .padding(top = 12.dp, bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (uiState.hasError) {
                Text(
                    text = stringResource(R.string.photo_import_error),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.errorContainer,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .semantics { liveRegion = LiveRegionMode.Polite }
                        .padding(horizontal = 16.dp)
                )
            }

            if (uiState.photoFileNames.isNotEmpty()) {
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    items(uiState.photoFileNames, key = { it }) { fileName ->
                        CaptureThumbnailItem(
                            fileName = fileName,
                            imageLoader = imageLoader,
                            onRemove = { onRemovePhoto(fileName) }
                        )
                    }
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 24.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(
                    onClick = openGallery,
                    enabled = uiState.canAddMore,
                    colors = IconButtonDefaults.iconButtonColors(
                        containerColor = Color.White.copy(alpha = 0.16f),
                        contentColor = Color.White
                    ),
                    modifier = Modifier.size(48.dp)
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_photo_library),
                        contentDescription = stringResource(R.string.capture_gallery)
                    )
                }

                // Shutter button captures directly to memory via OnImageCapturedCallback.
                Surface(
                    onClick = {
                        if (hasCameraPermission && !cameraUnavailable && uiState.canAddMore) {
                            captureToMemory(
                                imageCapture = imageCapture,
                                executor = ContextCompat.getMainExecutor(context),
                                onSuccess = onCapturedJpeg,
                                onError = {}
                            )
                        }
                    },
                    enabled = hasCameraPermission && !cameraUnavailable && uiState.canAddMore,
                    shape = CircleShape,
                    color = if (uiState.canAddMore) Color.White else Color.White.copy(alpha = 0.35f),
                    border = BorderStroke(4.dp, Color.White.copy(alpha = 0.5f)),
                    modifier = Modifier.size(72.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        if (uiState.isProcessing) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(28.dp),
                                strokeWidth = 3.dp,
                                color = MaterialTheme.colorScheme.primary
                            )
                        } else {
                            Icon(
                                painter = painterResource(R.drawable.ic_camera),
                                contentDescription = stringResource(R.string.capture_shutter_cd),
                                tint = Color.Black,
                                modifier = Modifier.size(28.dp)
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.size(48.dp))
            }
        }
    }
}

@Composable
private fun CameraPreviewView(
    imageCapture: ImageCapture,
    onCameraUnavailable: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val previewView = remember {
        PreviewView(context).apply {
            scaleType = PreviewView.ScaleType.FILL_CENTER
        }
    }

    DisposableEffect(lifecycleOwner, previewView, imageCapture) {
        val cameraProviderFuture = ProcessCameraProvider.getInstance(context)
        var provider: ProcessCameraProvider? = null
        val executor = ContextCompat.getMainExecutor(context)

        cameraProviderFuture.addListener(
            {
                try {
                    val cameraProvider = cameraProviderFuture.get()
                    provider = cameraProvider
                    val preview = Preview.Builder().build().also {
                        it.surfaceProvider = previewView.surfaceProvider
                    }
                    cameraProvider.unbindAll()
                    cameraProvider.bindToLifecycle(
                        lifecycleOwner,
                        CameraSelector.DEFAULT_BACK_CAMERA,
                        preview,
                        imageCapture
                    )
                } catch (_: Throwable) {
                    onCameraUnavailable()
                }
            },
            executor
        )

        onDispose {
            provider?.unbindAll()
        }
    }

    AndroidView(
        factory = { previewView },
        modifier = modifier
    )
}

@Composable
private fun CameraPermissionFallback(
    permissionDenied: Boolean,
    onRequestPermission: () -> Unit,
    onOpenGallery: () -> Unit,
    canOpenGallery: Boolean,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier.padding(horizontal = 32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Icon(
            painter = painterResource(R.drawable.ic_camera),
            contentDescription = null,
            tint = Color.White.copy(alpha = 0.8f),
            modifier = Modifier.size(56.dp)
        )
        Spacer(modifier = Modifier.height(16.dp))
        Text(
            text = stringResource(R.string.capture_permission_title),
            style = MaterialTheme.typography.titleMedium,
            color = Color.White,
            textAlign = TextAlign.Center
        )
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = stringResource(R.string.capture_permission_body),
            style = MaterialTheme.typography.bodyLarge,
            color = Color.White.copy(alpha = 0.78f),
            textAlign = TextAlign.Center
        )
        Spacer(modifier = Modifier.height(20.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            if (permissionDenied) {
                Button(onClick = onRequestPermission) {
                    Text(text = stringResource(R.string.capture_grant_permission))
                }
            }
            OutlinedButton(
                onClick = onOpenGallery,
                enabled = canOpenGallery
            ) {
                Text(
                    text = stringResource(R.string.capture_gallery),
                    color = Color.White
                )
            }
        }
    }
}

@Composable
private fun CaptureThumbnailItem(fileName: String, imageLoader: ImageLoader?, onRemove: () -> Unit) {
    Box(modifier = Modifier.size(64.dp)) {
        if (imageLoader != null) {
            AsyncImage(
                model = EncryptedPhotoRequest(fileName = fileName, thumbnail = true),
                imageLoader = imageLoader,
                contentDescription = stringResource(R.string.meal_photo_cd),
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .fillMaxSize()
                    .clip(RoundedCornerShape(10.dp))
                    .background(Color.DarkGray)
            )
        } else {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .clip(RoundedCornerShape(10.dp))
                    .background(Color.DarkGray)
            )
        }

        // Full 48dp accessible hit area wrapping a compact 24dp visual badge.
        Box(
            contentAlignment = Alignment.TopEnd,
            modifier = Modifier
                .size(48.dp)
                .align(Alignment.TopEnd)
                .clickable(
                    role = Role.Button,
                    onClickLabel = stringResource(R.string.capture_remove_photo_cd),
                    onClick = onRemove
                )
                .padding(2.dp)
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(22.dp)
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.75f))
            ) {
                Icon(
                    imageVector = Icons.Filled.Close,
                    contentDescription = stringResource(R.string.capture_remove_photo_cd),
                    tint = Color.White,
                    modifier = Modifier.size(14.dp)
                )
            }
        }
    }
}

private fun captureToMemory(
    imageCapture: ImageCapture,
    executor: java.util.concurrent.Executor,
    onSuccess: (ByteArray, Int) -> Unit,
    onError: (ImageCaptureException) -> Unit
) {
    imageCapture.takePicture(
        executor,
        object : ImageCapture.OnImageCapturedCallback() {
            override fun onCaptureSuccess(image: ImageProxy) {
                try {
                    val buffer = image.planes[0].buffer
                    buffer.rewind()
                    val bytes = ByteArray(buffer.remaining())
                    buffer.get(bytes)
                    onSuccess(bytes, image.imageInfo.rotationDegrees)
                } finally {
                    image.close()
                }
            }

            override fun onError(exception: ImageCaptureException) {
                onError(exception)
            }
        }
    )
}
