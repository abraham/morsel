package fyi.morsel.ui.capture

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.util.Log
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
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
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.carousel.HorizontalUncontainedCarousel
import androidx.compose.material3.carousel.rememberCarouselState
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import coil3.ImageLoader
import coil3.compose.AsyncImage
import fyi.morsel.R
import fyi.morsel.data.ItemType
import fyi.morsel.data.photo.EncryptedPhotoRequest
import fyi.morsel.ui.common.DarkSystemBarsEffect
import fyi.morsel.ui.common.labelRes
import fyi.morsel.ui.common.openAppSettings
import fyi.morsel.ui.editor.PlannedEntryBannerUiState
import java.util.concurrent.Executor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor

@Composable
fun CaptureScreen(
    uiState: CaptureUiState,
    imageLoader: ImageLoader?,
    returnToEditor: Boolean,
    onCaptureStarted: () -> Boolean,
    onCapturedJpeg: (ByteArray, Int) -> Unit,
    onCaptureFailed: () -> Unit,
    onImportUris: (List<Uri>) -> Unit,
    onRemovePhoto: (String) -> Unit,
    onSkip: () -> Unit,
    onNext: (List<String>) -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
    itemType: ItemType = ItemType.FOOD,
    plannedBanner: PlannedEntryBannerUiState? = uiState.plannedBanner,
    onLogPlannedNow: () -> Unit = {}
) {
    val context = LocalContext.current
    val activity = LocalActivity.current
    val hasCameraHardware = remember(context) {
        context.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY)
    }
    var hasCameraPermission by remember { mutableStateOf(context.hasCameraPermission()) }
    var permissionPermanentlyDenied by remember { mutableStateOf(false) }
    var cameraUnavailable by remember { mutableStateOf(!hasCameraHardware) }

    // Contracts are remembered because rememberLauncherForActivityResult re-registers the launcher
    // whenever the contract instance changes, which would otherwise happen on every recomposition.
    val permissionLauncher = rememberLauncherForActivityResult(
        contract = remember { ActivityResultContracts.RequestPermission() }
    ) { granted ->
        hasCameraPermission = granted
        // A denial without a rationale means Android won't show the dialog again, so only Settings can grant it.
        permissionPermanentlyDenied = !granted && activity != null &&
            !ActivityCompat.shouldShowRequestPermissionRationale(activity, Manifest.permission.CAMERA)
    }

    LaunchedEffect(hasCameraHardware) {
        if (hasCameraHardware && !hasCameraPermission) {
            permissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    // The permission may have been granted or revoked in system Settings while the app was paused.
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        hasCameraPermission = context.hasCameraPermission()
        if (hasCameraPermission) permissionPermanentlyDenied = false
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
    DarkSystemBarsEffect()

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
                itemType = itemType,
                permissionDenied = hasCameraHardware && !hasCameraPermission,
                permissionPermanentlyDenied = permissionPermanentlyDenied,
                onRequestPermission = {
                    if (permissionPermanentlyDenied) {
                        context.openAppSettings()
                    } else {
                        permissionLauncher.launch(Manifest.permission.CAMERA)
                    }
                },
                onOpenGallery = openGallery,
                canOpenGallery = uiState.canAddMore,
                modifier = Modifier.fillMaxSize()
            )
        }

        // Top overlay: Close, photo counter, Skip / Next, plus optional planned-meal banner.
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .displayCutoutPadding()
                .align(Alignment.TopCenter),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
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

            if (plannedBanner != null && !returnToEditor) {
                val slotLabel = stringResource(plannedBanner.slot.labelRes())
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = Color.Black.copy(alpha = 0.72f),
                    border = BorderStroke(1.dp, Color.White.copy(alpha = 0.24f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 12.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            Text(
                                text = stringResource(R.string.planned_banner_title, slotLabel),
                                style = MaterialTheme.typography.labelLarge,
                                color = Color.White,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = plannedBanner.itemSummaries.joinToString(separator = " · "),
                                style = MaterialTheme.typography.bodySmall,
                                color = Color.White.copy(alpha = 0.85f),
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        TextButton(
                            onClick = onLogPlannedNow,
                            enabled = !uiState.isProcessing && !uiState.isLoggingPlannedNow,
                            modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        ) {
                            Text(
                                text = stringResource(R.string.planned_banner_log_now),
                                color = Color.White
                            )
                        }
                    }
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
                .displayCutoutPadding()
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
                CapturePhotoCarousel(
                    photoFileNames = uiState.photoFileNames,
                    imageLoader = imageLoader,
                    onRemovePhoto = onRemovePhoto
                )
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
                val shutterLabel = stringResource(R.string.capture_shutter_cd)
                val canCapture = hasCameraPermission && !cameraUnavailable && uiState.canAddMore
                Surface(
                    onClick = {
                        if (hasCameraPermission && !cameraUnavailable && onCaptureStarted()) {
                            captureToMemory(
                                imageCapture = imageCapture,
                                mainExecutor = ContextCompat.getMainExecutor(context),
                                onSuccess = onCapturedJpeg,
                                onError = { error ->
                                    Log.e(TAG, "Photo capture failed", error)
                                    onCaptureFailed()
                                }
                            )
                        }
                    },
                    enabled = canCapture,
                    shape = CircleShape,
                    color = if (uiState.canAddMore) Color.White else Color.White.copy(alpha = 0.35f),
                    border = BorderStroke(4.dp, Color.White.copy(alpha = 0.5f)),
                    // Labelled on the button itself so it stays announced while the spinner replaces the icon.
                    modifier = Modifier
                        .size(72.dp)
                        .semantics { contentDescription = shutterLabel }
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
                                contentDescription = null,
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
        // Both the listener and onDispose run on the main thread, so a plain flag is enough.
        var disposed = false

        cameraProviderFuture.addListener(
            {
                // The provider can arrive after the screen is gone; binding then would leak the camera.
                if (disposed) return@addListener
                try {
                    val cameraProvider = cameraProviderFuture.get()
                    val cameraSelector = when {
                        cameraProvider.hasCamera(
                            CameraSelector.DEFAULT_BACK_CAMERA
                        ) -> CameraSelector.DEFAULT_BACK_CAMERA

                        cameraProvider.hasCamera(
                            CameraSelector.DEFAULT_FRONT_CAMERA
                        ) -> CameraSelector.DEFAULT_FRONT_CAMERA

                        else -> {
                            onCameraUnavailable()
                            return@addListener
                        }
                    }
                    val preview = Preview.Builder().build().also {
                        it.surfaceProvider = previewView.surfaceProvider
                    }
                    provider = cameraProvider
                    cameraProvider.unbindAll()
                    cameraProvider.bindToLifecycle(lifecycleOwner, cameraSelector, preview, imageCapture)
                } catch (e: Exception) {
                    Log.w(TAG, "Camera unavailable", e)
                    onCameraUnavailable()
                }
            },
            ContextCompat.getMainExecutor(context)
        )

        onDispose {
            disposed = true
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
    itemType: ItemType,
    permissionDenied: Boolean,
    permissionPermanentlyDenied: Boolean,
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
            text = stringResource(
                when (itemType) {
                    ItemType.FOOD -> R.string.capture_permission_body
                    ItemType.DRINK -> R.string.capture_permission_body_drink
                }
            ),
            style = MaterialTheme.typography.bodyLarge,
            color = Color.White.copy(alpha = 0.78f),
            textAlign = TextAlign.Center
        )
        Spacer(modifier = Modifier.height(20.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            if (permissionDenied) {
                Button(onClick = onRequestPermission) {
                    Text(
                        text = stringResource(
                            if (permissionPermanentlyDenied) {
                                R.string.capture_open_settings
                            } else {
                                R.string.capture_grant_permission
                            }
                        )
                    )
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CapturePhotoCarousel(
    photoFileNames: List<String>,
    imageLoader: ImageLoader?,
    onRemovePhoto: (String) -> Unit
) {
    val carouselState = rememberCarouselState { photoFileNames.size }
    val itemShape = MaterialTheme.shapes.small

    LaunchedEffect(photoFileNames.size) {
        if (photoFileNames.isNotEmpty()) {
            carouselState.animateScrollToItem(photoFileNames.lastIndex)
        }
    }

    HorizontalUncontainedCarousel(
        state = carouselState,
        itemWidth = 76.dp,
        itemSpacing = 8.dp,
        userScrollEnabled = photoFileNames.size > 1,
        contentPadding = PaddingValues(horizontal = 16.dp),
        modifier = Modifier
            .fillMaxWidth()
            .wrapContentHeight()
    ) { index ->
        val fileName = photoFileNames.getOrNull(index) ?: return@HorizontalUncontainedCarousel
        CaptureThumbnailItem(
            fileName = fileName,
            imageLoader = imageLoader,
            onRemove = { onRemovePhoto(fileName) },
            modifier = Modifier
                .fillMaxWidth()
                .height(76.dp)
                .maskClip(itemShape)
        )
    }
}

@Composable
private fun CaptureThumbnailItem(
    fileName: String,
    imageLoader: ImageLoader?,
    onRemove: () -> Unit,
    modifier: Modifier = Modifier
) {
    Box(modifier = modifier.background(Color.DarkGray)) {
        if (imageLoader != null) {
            AsyncImage(
                model = EncryptedPhotoRequest(fileName = fileName, thumbnail = true),
                imageLoader = imageLoader,
                contentDescription = stringResource(R.string.meal_photo_cd),
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        }

        // Full 48dp accessible hit area wrapping a compact 22dp visual badge.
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
                .padding(4.dp)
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

private const val TAG = "CaptureScreen"

private fun Context.hasCameraPermission(): Boolean =
    ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

/**
 * Captures a JPEG into memory. The multi-megabyte buffer copy runs on a background thread, and
 * results are delivered back on [mainExecutor].
 */
private fun captureToMemory(
    imageCapture: ImageCapture,
    mainExecutor: Executor,
    onSuccess: (ByteArray, Int) -> Unit,
    onError: (Exception) -> Unit
) {
    imageCapture.takePicture(
        Dispatchers.Default.asExecutor(),
        object : ImageCapture.OnImageCapturedCallback() {
            override fun onCaptureSuccess(image: ImageProxy) {
                val (bytes, rotationDegrees) = try {
                    val buffer = image.planes[0].buffer
                    buffer.rewind()
                    ByteArray(buffer.remaining()).also(buffer::get) to image.imageInfo.rotationDegrees
                } catch (e: Exception) {
                    mainExecutor.execute { onError(e) }
                    return
                } finally {
                    image.close()
                }
                mainExecutor.execute { onSuccess(bytes, rotationDegrees) }
            }

            override fun onError(exception: ImageCaptureException) {
                mainExecutor.execute { onError(exception) }
            }
        }
    )
}
