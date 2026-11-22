package fyi.morsel.ui.log

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.ImageLoader
import coil3.compose.AsyncImage
import fyi.morsel.R
import fyi.morsel.data.ItemType
import fyi.morsel.data.LogEntry
import fyi.morsel.data.LogItem
import fyi.morsel.data.PlannedEntry
import fyi.morsel.data.photo.EncryptedPhotoRequest
import fyi.morsel.ui.common.DateTimeFormatting
import fyi.morsel.ui.common.labelRes
import java.time.ZoneId
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PlannedDayEntryCard(
    plan: PlannedEntry,
    isFuture: Boolean,
    is24Hour: Boolean,
    locale: Locale,
    swipeEnabled: Boolean,
    onLogNow: () -> Unit,
    onLogWithPhoto: () -> Unit,
    onOpenActions: () -> Unit,
    onEdit: () -> Unit,
    onSkip: () -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier
) {
    val slotLabel = stringResource(plan.slot.labelRes())
    val formattedTime = DateTimeFormatting.formatLocalTime(plan.effectiveTime, is24Hour = is24Hour, locale = locale)
    val itemsSummary = plan.items.joinToString(separator = ", ") { it.description }
    val cardCd = stringResource(R.string.calendar_planned_card_cd, slotLabel, formattedTime, itemsSummary)
    val logActionLabel = stringResource(R.string.calendar_planned_action_log)
    val logWithPhotoLabel = stringResource(R.string.calendar_planned_action_log_with_photo)
    val editLabel = stringResource(R.string.calendar_planned_action_edit)
    val skipLabel = stringResource(R.string.calendar_planned_action_skip)
    val deleteLabel = stringResource(R.string.calendar_planned_action_delete)
    val logButtonCd = stringResource(R.string.calendar_planned_action_log_cd, slotLabel)

    val cardContent: @Composable () -> Unit = {
        val borderColor = MaterialTheme.colorScheme.outline
        Surface(
            shape = RoundedCornerShape(14.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            modifier = Modifier
                .fillMaxWidth()
                .dashedRoundedBorder(color = borderColor, cornerRadius = 14.dp, strokeWidth = 1.dp)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = if (isFuture) onEdit else onOpenActions)
                    .semantics {
                        contentDescription = cardCd
                        customActions = buildList {
                            if (!isFuture) {
                                add(
                                    CustomAccessibilityAction(logActionLabel) {
                                        onLogNow()
                                        true
                                    }
                                )
                                add(
                                    CustomAccessibilityAction(logWithPhotoLabel) {
                                        onLogWithPhoto()
                                        true
                                    }
                                )
                                add(
                                    CustomAccessibilityAction(skipLabel) {
                                        onSkip()
                                        true
                                    }
                                )
                            }
                            add(
                                CustomAccessibilityAction(editLabel) {
                                    onEdit()
                                    true
                                }
                            )
                            add(
                                CustomAccessibilityAction(deleteLabel) {
                                    onDelete()
                                    true
                                }
                            )
                        }
                    }
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Surface(
                        shape = RoundedCornerShape(6.dp),
                        color = MaterialTheme.colorScheme.secondaryContainer
                    ) {
                        Text(
                            text = stringResource(R.string.calendar_planned_badge),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                    Text(
                        text = stringResource(R.string.calendar_planned_header, slotLabel, formattedTime),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    if (!isFuture) {
                        FilledTonalIconButton(
                            onClick = onLogNow,
                            modifier = Modifier.size(48.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Check,
                                contentDescription = logButtonCd
                            )
                        }
                    }
                }

                plan.items.forEach { item ->
                    val iconTint = when (item.type) {
                        ItemType.FOOD -> MaterialTheme.colorScheme.primary
                        ItemType.DRINK -> MaterialTheme.colorScheme.tertiary
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.Top
                    ) {
                        Icon(
                            painter = painterResource(
                                when (item.type) {
                                    ItemType.FOOD -> R.drawable.ic_food
                                    ItemType.DRINK -> R.drawable.ic_drink
                                }
                            ),
                            contentDescription = null,
                            tint = iconTint,
                            modifier = Modifier
                                .padding(top = 3.dp)
                                .size(16.dp)
                        )
                        Text(
                            text = item.description,
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }

                if (!isFuture) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        TextButton(
                            onClick = onLogWithPhoto,
                            modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        ) {
                            Text(text = logWithPhotoLabel, style = MaterialTheme.typography.labelLarge)
                        }
                        TextButton(
                            onClick = onSkip,
                            modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        ) {
                            Text(text = skipLabel, style = MaterialTheme.typography.labelLarge)
                        }
                    }
                }
            }
        }
    }

    if (isFuture) {
        val dismissState = rememberSwipeToDismissBoxState()
        SwipeToDismissBox(
            state = dismissState,
            modifier = modifier.clip(RoundedCornerShape(14.dp)),
            gesturesEnabled = swipeEnabled,
            enableDismissFromStartToEnd = false,
            onDismiss = { direction ->
                if (direction == SwipeToDismissBoxValue.EndToStart) {
                    onDelete()
                }
            },
            backgroundContent = {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(MaterialTheme.colorScheme.errorContainer)
                        .padding(horizontal = 20.dp),
                    contentAlignment = Alignment.CenterEnd
                ) {
                    Icon(
                        imageVector = Icons.Filled.Delete,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onErrorContainer
                    )
                }
            }
        ) {
            cardContent()
        }
    } else {
        Box(modifier = modifier) {
            cardContent()
        }
    }
}

internal fun Modifier.dashedRoundedBorder(color: Color, cornerRadius: Dp, strokeWidth: Dp): Modifier = drawWithContent {
    drawContent()
    val strokePx = strokeWidth.toPx()
    val half = strokePx / 2f
    val radiusPx = cornerRadius.toPx()
    drawRoundRect(
        color = color,
        topLeft = Offset(half, half),
        size = Size(size.width - strokePx, size.height - strokePx),
        cornerRadius = CornerRadius(radiusPx, radiusPx),
        style = Stroke(
            width = strokePx,
            pathEffect = PathEffect.dashPathEffect(floatArrayOf(14f, 8f), 0f)
        )
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SwipeableDayEntryCard(
    entry: LogEntry,
    isToday: Boolean,
    zoneId: ZoneId,
    imageLoader: ImageLoader?,
    swipeEnabled: Boolean,
    onClick: () -> Unit,
    onAddItem: () -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier
) {
    val dismissState = rememberSwipeToDismissBoxState()
    val singleItem = entry.items.singleOrNull()
    val deleteLabel = stringResource(
        when {
            singleItem != null && entry.slot == null -> when (singleItem.type) {
                ItemType.FOOD -> R.string.action_delete
                ItemType.DRINK -> R.string.action_delete_drink
            }

            else -> R.string.action_delete_entry
        }
    )
    val addItemLabel = stringResource(R.string.action_add_item)
    val accentColor = when {
        singleItem != null && singleItem.type == ItemType.DRINK && entry.slot == null ->
            MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.42f)

        entry.hasFood -> MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.42f)

        else -> MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.42f)
    }
    val formattedTime = DateTimeFormatting.formatShortTime(entry.consumedAt, zoneId)

    SwipeToDismissBox(
        state = dismissState,
        modifier = modifier.clip(RoundedCornerShape(14.dp)),
        gesturesEnabled = swipeEnabled,
        enableDismissFromStartToEnd = false,
        onDismiss = { direction ->
            if (direction == SwipeToDismissBoxValue.EndToStart) {
                onDelete()
            }
        },
        backgroundContent = {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(MaterialTheme.colorScheme.errorContainer)
                    .padding(horizontal = 20.dp),
                contentAlignment = Alignment.CenterEnd
            ) {
                Icon(
                    imageVector = Icons.Filled.Delete,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onErrorContainer
                )
            }
        }
    ) {
        Surface(
            shape = RoundedCornerShape(14.dp),
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 1.dp,
            modifier = Modifier.fillMaxWidth()
        ) {
            if (entry.slot == null && singleItem != null) {
                SingleItemEntryContent(
                    entry = entry,
                    item = singleItem,
                    formattedTime = formattedTime,
                    accentColor = accentColor,
                    deleteLabel = deleteLabel,
                    imageLoader = imageLoader,
                    onClick = onClick,
                    onDelete = onDelete
                )
            } else {
                StructuredEntryContent(
                    entry = entry,
                    isToday = isToday,
                    formattedTime = formattedTime,
                    accentColor = accentColor,
                    deleteLabel = deleteLabel,
                    addItemLabel = addItemLabel,
                    imageLoader = imageLoader,
                    onClick = onClick,
                    onAddItem = onAddItem,
                    onDelete = onDelete
                )
            }
        }
    }
}

@Composable
private fun SingleItemEntryContent(
    entry: LogEntry,
    item: LogItem,
    formattedTime: String,
    accentColor: Color,
    deleteLabel: String,
    imageLoader: ImageLoader?,
    onClick: () -> Unit,
    onDelete: () -> Unit
) {
    val iconTint = when (item.type) {
        ItemType.FOOD -> MaterialTheme.colorScheme.primary
        ItemType.DRINK -> MaterialTheme.colorScheme.tertiary
    }
    val originLabel = item.origin?.let { stringResource(it.labelRes()) }
    val metadataText = buildList {
        add(formattedTime)
        if (originLabel != null) add(originLabel)
        entry.location?.let { add(it.label) }
    }.joinToString(separator = " · ")

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(accentColor)
            .defaultMinSize(minHeight = 60.dp)
            .semantics {
                customActions = listOf(
                    CustomAccessibilityAction(deleteLabel) {
                        onDelete()
                        true
                    }
                )
            }
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        val firstPhoto = item.photos.firstOrNull()
        if (firstPhoto != null) {
            ItemRowThumbnail(
                itemType = item.type,
                fileName = firstPhoto.fileName,
                extraPhotoCount = (item.photos.size - 1).coerceAtLeast(0),
                imageLoader = imageLoader
            )
        }

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Text(
                text = item.description,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis
            )
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    painter = painterResource(
                        when (item.type) {
                            ItemType.FOOD -> R.drawable.ic_food
                            ItemType.DRINK -> R.drawable.ic_drink
                        }
                    ),
                    contentDescription = stringResource(
                        when (item.type) {
                            ItemType.FOOD -> R.string.item_type_food
                            ItemType.DRINK -> R.string.item_type_drink
                        }
                    ),
                    tint = iconTint,
                    modifier = Modifier.size(14.dp)
                )
                Text(
                    text = metadataText,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
private fun StructuredEntryContent(
    entry: LogEntry,
    isToday: Boolean,
    formattedTime: String,
    accentColor: Color,
    deleteLabel: String,
    addItemLabel: String,
    imageLoader: ImageLoader?,
    onClick: () -> Unit,
    onAddItem: () -> Unit,
    onDelete: () -> Unit
) {
    val slotLabel = entry.slot?.let { stringResource(it.labelRes()) }
    val headerText = buildList {
        if (slotLabel != null) add(slotLabel)
        add(formattedTime)
        entry.location?.let { add(it.label) }
    }.joinToString(separator = " · ")

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(accentColor)
            .semantics {
                customActions = buildList {
                    add(
                        CustomAccessibilityAction(deleteLabel) {
                            onDelete()
                            true
                        }
                    )
                    if (isToday) {
                        add(
                            CustomAccessibilityAction(addItemLabel) {
                                onAddItem()
                                true
                            }
                        )
                    }
                }
            }
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(
            text = headerText,
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )

        entry.items.forEachIndexed { index, item ->
            if (index > 0) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.14f))
            }
            EntryChildItemRow(item = item, imageLoader = imageLoader)
        }

        if (isToday) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End
            ) {
                TextButton(
                    onClick = onAddItem,
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                ) {
                    Icon(
                        imageVector = Icons.Filled.Add,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(text = addItemLabel, style = MaterialTheme.typography.labelLarge)
                }
            }
        }
    }
}

@Composable
private fun EntryChildItemRow(item: LogItem, imageLoader: ImageLoader?) {
    val iconTint = when (item.type) {
        ItemType.FOOD -> MaterialTheme.colorScheme.primary
        ItemType.DRINK -> MaterialTheme.colorScheme.tertiary
    }
    val originLabel = item.origin?.let { stringResource(it.labelRes()) }

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        val firstPhoto = item.photos.firstOrNull()
        if (firstPhoto != null) {
            ItemRowThumbnail(
                itemType = item.type,
                fileName = firstPhoto.fileName,
                extraPhotoCount = (item.photos.size - 1).coerceAtLeast(0),
                imageLoader = imageLoader
            )
        }

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = item.description,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis
            )
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    painter = painterResource(
                        when (item.type) {
                            ItemType.FOOD -> R.drawable.ic_food
                            ItemType.DRINK -> R.drawable.ic_drink
                        }
                    ),
                    contentDescription = stringResource(
                        when (item.type) {
                            ItemType.FOOD -> R.string.item_type_food
                            ItemType.DRINK -> R.string.item_type_drink
                        }
                    ),
                    tint = iconTint,
                    modifier = Modifier.size(14.dp)
                )
                if (originLabel != null) {
                    Text(
                        text = originLabel,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

@Composable
private fun ItemRowThumbnail(itemType: ItemType, fileName: String, extraPhotoCount: Int, imageLoader: ImageLoader?) {
    val photoDescription = if (extraPhotoCount > 0) {
        val pluralRes = when (itemType) {
            ItemType.FOOD -> R.plurals.meal_photo_with_extra_cd
            ItemType.DRINK -> R.plurals.drink_photo_with_extra_cd
        }
        pluralStringResource(pluralRes, extraPhotoCount, extraPhotoCount)
    } else {
        stringResource(
            when (itemType) {
                ItemType.FOOD -> R.string.meal_photo_cd
                ItemType.DRINK -> R.string.drink_photo_cd
            }
        )
    }
    Box(
        modifier = Modifier
            .size(56.dp)
            .clearAndSetSemantics { contentDescription = photoDescription }
    ) {
        if (imageLoader != null) {
            AsyncImage(
                model = EncryptedPhotoRequest(fileName = fileName, thumbnail = true),
                imageLoader = imageLoader,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .fillMaxSize()
                    .clip(RoundedCornerShape(10.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant)
            )
        } else {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .clip(RoundedCornerShape(10.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant)
            )
        }

        if (extraPhotoCount > 0) {
            Surface(
                shape = RoundedCornerShape(6.dp),
                color = Color.Black.copy(alpha = 0.72f),
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(3.dp)
            ) {
                Text(
                    text = stringResource(R.string.meal_photo_extra_badge, extraPhotoCount),
                    style = MaterialTheme.typography.labelMedium,
                    color = Color.White,
                    modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
                )
            }
        }
    }
}
