package fyi.morsel.ui.log

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.carousel.HorizontalMultiBrowseCarousel
import androidx.compose.material3.carousel.rememberCarouselState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.ImageLoader
import coil3.compose.AsyncImage
import fyi.morsel.R
import fyi.morsel.data.ItemType
import fyi.morsel.data.PendingItemPhoto
import fyi.morsel.data.photo.EncryptedPhotoRequest
import fyi.morsel.ui.common.PendingPhotoUiStatus

internal sealed interface LogCarouselPhoto {
    data class Local(val itemType: ItemType, val fileName: String) : LogCarouselPhoto
    data class Pending(val status: PendingPhotoUiStatus) : LogCarouselPhoto
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun MealPhotoCarousel(
    photos: List<LogCarouselPhoto>,
    imageLoader: ImageLoader?,
    preferredItemWidth: Dp,
    itemHeight: Dp,
    itemShape: Shape,
    modifier: Modifier = Modifier
) {
    val totalPhotos = photos.size
    if (totalPhotos == 0) return

    val extraPhotoCount = (totalPhotos - 1).coerceAtLeast(0)
    val carouselState = rememberCarouselState { totalPhotos }

    HorizontalMultiBrowseCarousel(
        state = carouselState,
        preferredItemWidth = preferredItemWidth,
        itemSpacing = 8.dp,
        minSmallItemWidth = 52.dp,
        maxSmallItemWidth = 72.dp,
        userScrollEnabled = totalPhotos > 1,
        modifier = modifier
            .fillMaxWidth()
            .wrapContentHeight()
    ) { index ->
        when (val photo = photos.getOrNull(index) ?: return@HorizontalMultiBrowseCarousel) {
            is LogCarouselPhoto.Local -> {
                val photoDescription = if (index == 0 && extraPhotoCount > 0) {
                    val pluralRes = when (photo.itemType) {
                        ItemType.FOOD -> R.plurals.meal_photo_with_extra_cd
                        ItemType.DRINK -> R.plurals.drink_photo_with_extra_cd
                    }
                    pluralStringResource(pluralRes, extraPhotoCount, extraPhotoCount)
                } else {
                    stringResource(
                        when (photo.itemType) {
                            ItemType.FOOD -> R.string.meal_photo_cd
                            ItemType.DRINK -> R.string.drink_photo_cd
                        }
                    )
                }
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(itemHeight)
                        .maskClip(itemShape)
                        .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                        .clearAndSetSemantics { contentDescription = photoDescription }
                ) {
                    if (imageLoader != null) {
                        AsyncImage(
                            model = EncryptedPhotoRequest(fileName = photo.fileName, thumbnail = false),
                            imageLoader = imageLoader,
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                }
            }

            is LogCarouselPhoto.Pending -> {
                val cd = stringResource(
                    if (photo.status == PendingPhotoUiStatus.UNAVAILABLE) {
                        R.string.sync_photo_unavailable_cd
                    } else {
                        R.string.sync_photo_pending_cd
                    }
                )
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(itemHeight)
                        .maskClip(itemShape)
                        .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                        .clearAndSetSemantics { contentDescription = cd }
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_cloud_download),
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(28.dp)
                    )
                }
            }
        }
    }
}

@Composable
internal fun PendingPhotoDownloadActionRow(
    pendingPhoto: PendingItemPhoto,
    status: PendingPhotoUiStatus,
    onDownload: () -> Unit,
    modifier: Modifier = Modifier
) {
    if (status == PendingPhotoUiStatus.UNAVAILABLE) {
        Text(
            text = stringResource(R.string.sync_photo_unavailable),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = modifier
        )
    } else {
        TextButton(
            onClick = onDownload,
            enabled = status == PendingPhotoUiStatus.PENDING && pendingPhoto.blobId != null,
            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
            modifier = modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_cloud_download),
                contentDescription = null,
                modifier = Modifier.size(16.dp)
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = stringResource(
                    if (status == PendingPhotoUiStatus.DOWNLOADING) {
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
