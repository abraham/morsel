package fyi.morsel.ui.editor

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlexBox
import androidx.compose.foundation.layout.FlexWrap
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.carousel.HorizontalMultiBrowseCarousel
import androidx.compose.material3.carousel.rememberCarouselState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.isCrossWindowBlurEnabled
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil3.ImageLoader
import coil3.compose.AsyncImage
import fyi.morsel.R
import fyi.morsel.data.EntryRepository
import fyi.morsel.data.ItemType
import fyi.morsel.data.Preparation
import fyi.morsel.data.photo.EncryptedPhotoRequest
import fyi.morsel.ui.common.DarkSystemBarsEffect
import fyi.morsel.ui.common.EditorPendingPhoto
import fyi.morsel.ui.common.PendingPhotoUiStatus
import fyi.morsel.ui.common.labelRes
import fyi.morsel.ui.theme.tabularNumbers

private sealed interface EditorCarouselItem {
    data class Local(val fileName: String) : EditorCarouselItem
    data class Pending(val pending: EditorPendingPhoto) : EditorCarouselItem
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun EditorPhotoCarousel(
    itemType: ItemType,
    photoFileNames: List<String>,
    imageLoader: ImageLoader?,
    onViewPhoto: (String) -> Unit,
    onRemovePhoto: (String) -> Unit,
    modifier: Modifier = Modifier,
    pendingPhotos: List<EditorPendingPhoto> = emptyList(),
    onDownloadPendingPhoto: (String) -> Unit = {},
    onRemovePendingPhoto: (String) -> Unit = {}
) {
    val carouselItems = buildList {
        photoFileNames.forEach { add(EditorCarouselItem.Local(it)) }
        pendingPhotos.forEach { add(EditorCarouselItem.Pending(it)) }
    }
    val totalCount = carouselItems.size
    if (totalCount == 0) return

    val carouselState = rememberCarouselState { totalCount }
    val itemShape = MaterialTheme.shapes.large
    val viewPhotoLabel = stringResource(
        when (itemType) {
            ItemType.FOOD -> R.string.editor_view_photo_cd
            ItemType.DRINK -> R.string.editor_view_drink_photo_cd
        }
    )

    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(
            text = if (totalCount > EntryRepository.MAX_PHOTOS_PER_ITEM) {
                pluralStringResource(R.plurals.editor_photos_synced_limit_notice, totalCount, totalCount)
            } else {
                stringResource(
                    R.string.editor_photos_label,
                    totalCount,
                    EntryRepository.MAX_PHOTOS_PER_ITEM
                )
            },
            style = MaterialTheme.typography.labelSmall.tabularNumbers(),
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        HorizontalMultiBrowseCarousel(
            state = carouselState,
            preferredItemWidth = 200.dp,
            itemSpacing = 8.dp,
            minSmallItemWidth = 56.dp,
            maxSmallItemWidth = 72.dp,
            userScrollEnabled = totalCount > 1,
            modifier = Modifier
                .fillMaxWidth()
                .wrapContentHeight()
        ) { index ->
            when (val item = carouselItems.getOrNull(index) ?: return@HorizontalMultiBrowseCarousel) {
                is EditorCarouselItem.Local -> {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(156.dp)
                            .maskClip(itemShape)
                            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                    ) {
                        if (imageLoader != null) {
                            AsyncImage(
                                model = EncryptedPhotoRequest(fileName = item.fileName, thumbnail = false),
                                imageLoader = imageLoader,
                                contentDescription = viewPhotoLabel,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier
                                    .fillMaxSize()
                                    .clickable(onClick = { onViewPhoto(item.fileName) })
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
                                    onClick = { onRemovePhoto(item.fileName) }
                                )
                                .padding(6.dp)
                        ) {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .size(24.dp)
                                    .clip(CircleShape)
                                    .background(Color.Black.copy(alpha = 0.72f))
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

                is EditorCarouselItem.Pending -> {
                    EditorPendingPhotoTile(
                        pending = item.pending,
                        onDownload = { onDownloadPendingPhoto(item.pending.uuid) },
                        onRemove = { onRemovePendingPhoto(item.pending.uuid) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(156.dp)
                            .maskClip(itemShape)
                    )
                }
            }
        }
    }
}

@Composable
private fun EditorPendingPhotoTile(
    pending: EditorPendingPhoto,
    onDownload: () -> Unit,
    onRemove: () -> Unit,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier.background(MaterialTheme.colorScheme.surfaceContainerHigh)
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 12.dp, vertical = 14.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically)
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_cloud_download),
                contentDescription = stringResource(
                    if (pending.status == PendingPhotoUiStatus.UNAVAILABLE) {
                        R.string.sync_photo_unavailable_cd
                    } else {
                        R.string.sync_photo_pending_cd
                    }
                ),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(28.dp)
            )

            if (pending.status == PendingPhotoUiStatus.UNAVAILABLE) {
                Text(
                    text = stringResource(R.string.sync_photo_unavailable),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                FilledTonalButton(
                    onClick = onDownload,
                    enabled = pending.status == PendingPhotoUiStatus.PENDING && pending.blobId != null,
                    modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                ) {
                    Text(
                        text = stringResource(
                            if (pending.status == PendingPhotoUiStatus.DOWNLOADING) {
                                R.string.sync_photo_downloading
                            } else {
                                R.string.sync_photo_download_action
                            }
                        ),
                        style = MaterialTheme.typography.labelLarge
                    )
                }
            }
        }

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
                .padding(6.dp)
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(24.dp)
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.72f))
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

@Composable
internal fun PhotoAnalysisBar(
    isAnalyzing: Boolean,
    canAnalyze: Boolean,
    error: PhotoAnalysisError?,
    onDescribePhotos: () -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        if (isAnalyzing) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 48.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                CircularProgressIndicator(
                    modifier = Modifier.size(18.dp),
                    strokeWidth = 2.dp
                )
                Text(
                    text = stringResource(R.string.editor_ai_analyzing),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .weight(1f)
                        .semantics { liveRegion = LiveRegionMode.Polite }
                )
                TextButton(
                    onClick = onCancel,
                    modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                ) {
                    Text(text = stringResource(R.string.action_cancel))
                }
            }
        } else if (canAnalyze) {
            AssistChip(
                onClick = onDescribePhotos,
                label = { Text(text = stringResource(R.string.editor_ai_describe_photo)) },
                leadingIcon = {
                    Icon(
                        painter = painterResource(R.drawable.ic_sparkle),
                        contentDescription = null,
                        modifier = Modifier.size(AssistChipDefaults.IconSize)
                    )
                },
                modifier = Modifier.defaultMinSize(minHeight = 48.dp)
            )
        }

        if (error != null) {
            Text(
                text = stringResource(
                    when (error) {
                        PhotoAnalysisError.NoFoodDetected -> R.string.editor_ai_no_food
                        PhotoAnalysisError.Failed -> R.string.editor_ai_failed
                    }
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
            )
        }
    }
}

@Composable
internal fun EditorPhotoActions(
    canAddPhoto: Boolean,
    canAddFromCamera: Boolean,
    hasImportError: Boolean,
    selectedPreparation: Preparation?,
    preparationEnabled: Boolean,
    onAddFromCamera: () -> Unit,
    onAddFromGallery: () -> Unit,
    onEditPreparation: () -> Unit,
    modifier: Modifier = Modifier
) {
    val preparationLabel = selectedPreparation?.let { stringResource(it.labelRes()) }
        ?: stringResource(R.string.editor_preparation_label)
    val preparationCd = stringResource(R.string.editor_preparation_picker_cd, preparationLabel)

    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        FlexBox(
            config = {
                wrap(FlexWrap.Wrap)
                rowGap(4.dp)
                columnGap(8.dp)
            }
        ) {
            if (canAddPhoto && canAddFromCamera) {
                AssistChip(
                    onClick = onAddFromCamera,
                    label = { Text(text = stringResource(R.string.editor_add_camera)) },
                    leadingIcon = {
                        Icon(
                            painter = painterResource(R.drawable.ic_camera),
                            contentDescription = null,
                            modifier = Modifier.size(AssistChipDefaults.IconSize)
                        )
                    },
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                )
            }
            if (canAddPhoto) {
                AssistChip(
                    onClick = onAddFromGallery,
                    label = { Text(text = stringResource(R.string.editor_add_gallery)) },
                    leadingIcon = {
                        Icon(
                            painter = painterResource(R.drawable.ic_photo_library),
                            contentDescription = null,
                            modifier = Modifier.size(AssistChipDefaults.IconSize)
                        )
                    },
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                )
            }
            FilterChip(
                selected = selectedPreparation != null,
                onClick = onEditPreparation,
                enabled = preparationEnabled,
                label = {
                    Text(
                        text = preparationLabel,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                },
                leadingIcon = {
                    Icon(
                        painter = painterResource(R.drawable.ic_tune),
                        contentDescription = null,
                        modifier = Modifier.size(FilterChipDefaults.IconSize)
                    )
                },
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .semantics { contentDescription = preparationCd }
            )
        }

        if (hasImportError) {
            Text(
                text = stringResource(R.string.photo_import_error),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
            )
        }
    }
}

private val LIGHTBOX_BLUR_BEHIND_RADIUS = 24.dp
private const val LIGHTBOX_BLUR_SCRIM_ALPHA = 0.55f
private const val LIGHTBOX_BLUR_BACKDROP_ALPHA = 0.60f

@Composable
internal fun FullScreenPhotoDialog(
    fileName: String,
    isDrink: Boolean,
    imageLoader: ImageLoader,
    onDismiss: () -> Unit
) {
    val isCrossWindowBlurEnabled = LocalWindowInfo.current.isCrossWindowBlurEnabled
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
            blurBehindRadius = if (isCrossWindowBlurEnabled) LIGHTBOX_BLUR_BEHIND_RADIUS else 0.dp,
            scrimAlpha = if (isCrossWindowBlurEnabled) LIGHTBOX_BLUR_SCRIM_ALPHA else 1f
        )
    ) {
        DarkSystemBarsEffect()
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    if (isCrossWindowBlurEnabled) {
                        Color.Black.copy(alpha = LIGHTBOX_BLUR_BACKDROP_ALPHA)
                    } else {
                        Color.Black
                    }
                )
        ) {
            AsyncImage(
                model = EncryptedPhotoRequest(fileName = fileName, thumbnail = false),
                imageLoader = imageLoader,
                contentDescription = stringResource(
                    if (isDrink) R.string.drink_photo_cd else R.string.meal_photo_cd
                ),
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize()
            )
            IconButton(
                onClick = onDismiss,
                colors = IconButtonDefaults.iconButtonColors(
                    containerColor = Color.Black.copy(alpha = 0.55f),
                    contentColor = Color.White
                ),
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .statusBarsPadding()
                    .displayCutoutPadding()
                    .padding(12.dp)
            ) {
                Icon(
                    imageVector = Icons.Filled.Close,
                    contentDescription = stringResource(R.string.editor_close_photo_cd)
                )
            }
        }
    }
}
