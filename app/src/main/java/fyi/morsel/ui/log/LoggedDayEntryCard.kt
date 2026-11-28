package fyi.morsel.ui.log

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Place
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
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.ImageLoader
import fyi.morsel.R
import fyi.morsel.data.EntryLocation
import fyi.morsel.data.EntrySlot
import fyi.morsel.data.ItemPhoto
import fyi.morsel.data.ItemType
import fyi.morsel.data.LocationSource
import fyi.morsel.data.LogEntry
import fyi.morsel.data.LogItem
import fyi.morsel.data.Preparation
import fyi.morsel.data.balance.ParsedItemBalance
import fyi.morsel.data.balance.PlateCategory
import fyi.morsel.data.balance.SlotBalanceStatus
import fyi.morsel.data.balance.SlotBalanceSummary
import fyi.morsel.ui.balance.HighlightedFoodText
import fyi.morsel.ui.balance.MiniPlateIndicator
import fyi.morsel.ui.balance.SlotBalanceHintRow
import fyi.morsel.ui.common.DateTimeFormatting
import fyi.morsel.ui.common.PendingPhotoUiStatus
import fyi.morsel.ui.common.labelRes
import fyi.morsel.ui.theme.MorselPreviewLightDark
import fyi.morsel.ui.theme.tabularNumbers
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset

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
    modifier: Modifier = Modifier,
    slotBalance: SlotBalanceSummary? = null,
    onInspectBalance: (() -> Unit)? = null,
    pendingPhotoStates: Map<String, PendingPhotoUiStatus> = emptyMap(),
    onDownloadPendingPhoto: ((String) -> Unit)? = null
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
    val formattedTime = DateTimeFormatting.formatShortTime(entry.consumedAt, zoneId)

    SwipeToDismissBox(
        state = dismissState,
        modifier = modifier.clip(MaterialTheme.shapes.large),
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
            shape = MaterialTheme.shapes.large,
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            modifier = Modifier.fillMaxWidth()
        ) {
            LoggedEntryCardContent(
                entry = entry,
                isToday = isToday,
                formattedTime = formattedTime,
                deleteLabel = deleteLabel,
                addItemLabel = addItemLabel,
                imageLoader = imageLoader,
                slotBalance = slotBalance,
                onInspectBalance = onInspectBalance,
                pendingPhotoStates = pendingPhotoStates,
                onDownloadPendingPhoto = onDownloadPendingPhoto,
                onClick = onClick,
                onAddItem = onAddItem,
                onDelete = onDelete
            )
        }
    }
}

@Composable
private fun LoggedEntryCardContent(
    entry: LogEntry,
    isToday: Boolean,
    formattedTime: String,
    deleteLabel: String,
    addItemLabel: String,
    imageLoader: ImageLoader?,
    slotBalance: SlotBalanceSummary?,
    onInspectBalance: (() -> Unit)?,
    pendingPhotoStates: Map<String, PendingPhotoUiStatus>,
    onDownloadPendingPhoto: ((String) -> Unit)?,
    onClick: () -> Unit,
    onAddItem: () -> Unit,
    onDelete: () -> Unit
) {
    val singleItem = entry.items.singleOrNull()
    val isStructured = entry.slot != null || entry.items.size > 1
    val showAddItem = isToday && isStructured
    val hasFooter = entry.location != null || showAddItem
    val parsedByItemId = slotBalance?.parsedItems?.associateBy { it.itemId }.orEmpty()

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .semantics {
                customActions = buildList {
                    add(
                        CustomAccessibilityAction(deleteLabel) {
                            onDelete()
                            true
                        }
                    )
                    if (showAddItem) {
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
            .padding(
                start = 16.dp,
                end = 16.dp,
                top = 14.dp,
                bottom = if (showAddItem) 6.dp else 14.dp
            ),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        EntryTopRail(
            entry = entry,
            singleItem = singleItem,
            formattedTime = formattedTime,
            slotBalance = slotBalance
        )

        if (singleItem != null) {
            SingleItemBody(
                item = singleItem,
                parsedItem = parsedByItemId[singleItem.id] ?: slotBalance?.parsedItems?.firstOrNull()
            )
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                entry.items.forEachIndexed { index, item ->
                    if (index > 0) {
                        HorizontalDivider(
                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f),
                            modifier = Modifier.padding(start = 34.dp)
                        )
                    }
                    MultiItemChildRow(
                        item = item,
                        parsedItem = parsedByItemId[item.id] ?: slotBalance?.parsedItems?.getOrNull(index)
                    )
                }
            }
        }

        val entryCarouselPhotos = buildList {
            entry.items.forEach { item ->
                item.photos.forEach { photo ->
                    add(LogCarouselPhoto.Local(itemType = item.type, fileName = photo.fileName))
                }
                item.pendingPhotos.forEach { pending ->
                    add(
                        LogCarouselPhoto.Pending(
                            status = pendingPhotoStates[pending.uuid] ?: PendingPhotoUiStatus.PENDING
                        )
                    )
                }
            }
        }
        if (entryCarouselPhotos.isNotEmpty()) {
            MealPhotoCarousel(
                photos = entryCarouselPhotos,
                imageLoader = imageLoader,
                preferredItemWidth = 220.dp,
                itemHeight = 160.dp,
                itemShape = MaterialTheme.shapes.large
            )
        }

        val firstPending = entry.items.firstNotNullOfOrNull { it.pendingPhotos.firstOrNull() }
        if (firstPending != null && onDownloadPendingPhoto != null) {
            PendingPhotoDownloadActionRow(
                pendingPhoto = firstPending,
                status = pendingPhotoStates[firstPending.uuid] ?: PendingPhotoUiStatus.PENDING,
                onDownload = { onDownloadPendingPhoto(firstPending.uuid) }
            )
        }

        if (slotBalance != null) {
            SlotBalanceHintRow(summary = slotBalance, onClick = onInspectBalance)
        }

        if (hasFooter) {
            EntryCardFooter(
                locationLabel = entry.location?.label,
                showAddItem = showAddItem,
                addItemLabel = addItemLabel,
                onAddItem = onAddItem
            )
        }
    }
}

@Composable
private fun EntryTopRail(
    entry: LogEntry,
    singleItem: LogItem?,
    formattedTime: String,
    slotBalance: SlotBalanceSummary?
) {
    val slotLabel = entry.slot?.let { stringResource(it.labelRes()) }

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(
            modifier = Modifier.weight(1f),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (singleItem != null) {
                val iconTint = when (singleItem.type) {
                    ItemType.FOOD -> MaterialTheme.colorScheme.primary
                    ItemType.DRINK -> MaterialTheme.colorScheme.tertiary
                }
                Icon(
                    painter = painterResource(
                        when (singleItem.type) {
                            ItemType.FOOD -> R.drawable.ic_food
                            ItemType.DRINK -> R.drawable.ic_drink
                        }
                    ),
                    contentDescription = if (slotLabel != null) {
                        stringResource(
                            when (singleItem.type) {
                                ItemType.FOOD -> R.string.item_type_food
                                ItemType.DRINK -> R.string.item_type_drink
                            }
                        )
                    } else {
                        null
                    },
                    tint = iconTint,
                    modifier = Modifier.size(16.dp)
                )
            }

            when {
                slotLabel != null -> Text(
                    text = slotLabel,
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )

                singleItem != null -> Text(
                    text = stringResource(
                        when (singleItem.type) {
                            ItemType.FOOD -> R.string.item_type_food
                            ItemType.DRINK -> R.string.item_type_drink
                        }
                    ),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )

                else -> Text(
                    text = pluralStringResource(R.plurals.entry_items_count, entry.items.size, entry.items.size),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        if (slotBalance != null &&
            slotBalance.status != SlotBalanceStatus.SNACK_OR_DRINK &&
            slotBalance.status != SlotBalanceStatus.UNCLASSIFIED
        ) {
            MiniPlateIndicator(
                coveredSections = slotBalance.coveredSections,
                hasVegetables = PlateCategory.VEGETABLES in slotBalance.coveredCategories,
                hasFruits = PlateCategory.FRUITS in slotBalance.coveredCategories,
                size = 18.dp
            )
        }

        Text(
            text = formattedTime,
            style = MaterialTheme.typography.labelMedium.tabularNumbers(),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            softWrap = false
        )
    }
}

@Composable
private fun SingleItemBody(item: LogItem, parsedItem: ParsedItemBalance?) {
    val preparationLabel = item.preparation?.let { stringResource(it.labelRes()) }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        HighlightedFoodText(
            description = item.description,
            parsedItem = parsedItem,
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 3,
            overflow = TextOverflow.Ellipsis
        )
        if (preparationLabel != null) {
            PreparationPill(label = preparationLabel)
        }
    }
}

@Composable
private fun MultiItemChildRow(item: LogItem, parsedItem: ParsedItemBalance?) {
    val preparationLabel = item.preparation?.let { stringResource(it.labelRes()) }

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.Top
    ) {
        ItemTypeBadge(
            itemType = item.type,
            badgeSize = 24.dp,
            iconSize = 14.dp,
            modifier = Modifier.padding(top = 1.dp)
        )

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            HighlightedFoodText(
                description = item.description,
                parsedItem = parsedItem,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis
            )
            if (preparationLabel != null) {
                PreparationPill(label = preparationLabel)
            }
        }
    }
}

@Composable
private fun EntryCardFooter(locationLabel: String?, showAddItem: Boolean, addItemLabel: String, onAddItem: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(if (showAddItem) 2.dp else 8.dp)) {
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (locationLabel != null) {
                Row(
                    modifier = Modifier.weight(1f),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Filled.Place,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(14.dp)
                    )
                    Text(
                        text = locationLabel,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            } else {
                Spacer(modifier = Modifier.weight(1f))
            }

            if (showAddItem) {
                TextButton(
                    onClick = onAddItem,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
                    modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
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
internal fun ItemTypeBadge(itemType: ItemType, badgeSize: Dp, iconSize: Dp, modifier: Modifier = Modifier) {
    val containerColor = when (itemType) {
        ItemType.FOOD -> MaterialTheme.colorScheme.primaryContainer
        ItemType.DRINK -> MaterialTheme.colorScheme.tertiaryContainer
    }
    val contentColor = when (itemType) {
        ItemType.FOOD -> MaterialTheme.colorScheme.onPrimaryContainer
        ItemType.DRINK -> MaterialTheme.colorScheme.onTertiaryContainer
    }
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = containerColor,
        modifier = modifier.size(badgeSize)
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(
                painter = painterResource(
                    when (itemType) {
                        ItemType.FOOD -> R.drawable.ic_food
                        ItemType.DRINK -> R.drawable.ic_drink
                    }
                ),
                contentDescription = stringResource(
                    when (itemType) {
                        ItemType.FOOD -> R.string.item_type_food
                        ItemType.DRINK -> R.string.item_type_drink
                    }
                ),
                tint = contentColor,
                modifier = Modifier.size(iconSize)
            )
        }
    }
}

@Composable
private fun PreparationPill(label: String, modifier: Modifier = Modifier) {
    Surface(
        shape = MaterialTheme.shapes.extraSmall,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = modifier
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
        )
    }
}

@MorselPreviewLightDark
@Composable
private fun LoggedDayEntryCardsPreview() {
    val now = Instant.parse("2026-11-22T14:15:00Z")
    val drinkEntry = LogEntry(
        id = 1L,
        uuid = "entry-1",
        slot = null,
        consumedAt = now,
        location = EntryLocation(label = "Ritual Coffee Roasters", source = LocationSource.MANUAL),
        createdAt = now,
        updatedAt = now,
        items = listOf(
            LogItem(
                id = 10L,
                uuid = "item-10",
                entryId = 1L,
                position = 0,
                type = ItemType.DRINK,
                preparation = Preparation.TAKEOUT,
                description = "Oat milk cortado",
                createdAt = now,
                updatedAt = now,
                photos = emptyList()
            )
        )
    )
    val photoMealEntry = LogEntry(
        id = 2L,
        uuid = "entry-2",
        slot = null,
        consumedAt = now,
        location = EntryLocation(label = "Home", source = LocationSource.MANUAL),
        createdAt = now,
        updatedAt = now,
        items = listOf(
            LogItem(
                id = 20L,
                uuid = "item-20",
                entryId = 2L,
                position = 0,
                type = ItemType.FOOD,
                preparation = Preparation.HOMEMADE,
                description = "Sourdough avocado toast with poached egg and chili flakes",
                createdAt = now,
                updatedAt = now,
                photos = listOf(
                    ItemPhoto(id = 1L, itemId = 20L, fileName = "p1.enc", position = 0, createdAt = now),
                    ItemPhoto(id = 2L, itemId = 20L, fileName = "p2.enc", position = 1, createdAt = now),
                    ItemPhoto(id = 3L, itemId = 20L, fileName = "p3.enc", position = 2, createdAt = now)
                )
            )
        )
    )
    val multiItemBreakfast = LogEntry(
        id = 3L,
        uuid = "entry-3",
        slot = EntrySlot.BREAKFAST,
        consumedAt = now,
        location = EntryLocation(label = "Home", source = LocationSource.MANUAL),
        createdAt = now,
        updatedAt = now,
        items = listOf(
            LogItem(
                id = 30L,
                uuid = "item-30",
                entryId = 3L,
                position = 0,
                type = ItemType.FOOD,
                preparation = Preparation.HOMEMADE,
                description = "Granola with Greek yogurt and berries",
                createdAt = now,
                updatedAt = now,
                photos = listOf(ItemPhoto(id = 4L, itemId = 30L, fileName = "p4.enc", position = 0, createdAt = now))
            ),
            LogItem(
                id = 31L,
                uuid = "item-31",
                entryId = 3L,
                position = 1,
                type = ItemType.DRINK,
                preparation = Preparation.TAKEOUT,
                description = "Iced matcha latte",
                createdAt = now,
                updatedAt = now,
                photos = emptyList()
            )
        )
    )

    Surface(color = MaterialTheme.colorScheme.surface) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            SwipeableDayEntryCard(
                entry = drinkEntry,
                isToday = true,
                zoneId = ZoneOffset.UTC,
                imageLoader = null,
                swipeEnabled = false,
                onClick = {},
                onAddItem = {},
                onDelete = {}
            )
            SwipeableDayEntryCard(
                entry = photoMealEntry,
                isToday = true,
                zoneId = ZoneOffset.UTC,
                imageLoader = null,
                swipeEnabled = false,
                onClick = {},
                onAddItem = {},
                onDelete = {}
            )
            SwipeableDayEntryCard(
                entry = multiItemBreakfast,
                isToday = true,
                zoneId = ZoneOffset.UTC,
                imageLoader = null,
                swipeEnabled = false,
                onClick = {},
                onAddItem = {},
                onDelete = {}
            )
        }
    }
}
