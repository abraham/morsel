package fyi.morsel.ui.log

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FloatingActionButtonMenu
import androidx.compose.material3.FloatingActionButtonMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ToggleButton
import androidx.compose.material3.ToggleFloatingActionButton
import androidx.compose.material3.ToggleFloatingActionButtonDefaults.animateIcon
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.tooling.preview.PreviewLightDark
import androidx.compose.ui.unit.dp
import coil3.ImageLoader
import coil3.compose.AsyncImage
import fyi.morsel.R
import fyi.morsel.data.ItemPhoto
import fyi.morsel.data.ItemType
import fyi.morsel.data.LogItem
import fyi.morsel.data.photo.EncryptedPhotoRequest
import fyi.morsel.ui.common.DateTimeFormatting
import fyi.morsel.ui.common.DayHeaderLabel
import fyi.morsel.ui.common.MaxContentWidth
import fyi.morsel.ui.theme.MorselTheme
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset

@OptIn(
    ExperimentalMaterial3Api::class,
    ExperimentalFoundationApi::class,
    ExperimentalMaterial3ExpressiveApi::class
)
@Composable
fun LogScreen(
    uiState: LogUiState,
    zoneId: ZoneId,
    imageLoader: ImageLoader?,
    onAddFood: () -> Unit,
    onAddDrink: () -> Unit,
    onFilterChange: (ItemType?) -> Unit,
    onItemClick: (Long) -> Unit,
    onDeleteItem: (Long) -> Unit,
    onUndoDelete: () -> Unit,
    onDismissUndo: (Long) -> Unit,
    modifier: Modifier = Modifier
) {
    val snackbarHostState = remember { SnackbarHostState() }
    val mealDeletedMessage = stringResource(R.string.snackbar_meal_deleted)
    val drinkDeletedMessage = stringResource(R.string.snackbar_drink_deleted)
    val undoLabel = stringResource(R.string.action_undo)
    val openLogMenuCd = stringResource(R.string.action_log_menu_open_cd)
    val closeLogMenuCd = stringResource(R.string.action_log_menu_close_cd)
    var fabMenuExpanded by rememberSaveable { mutableStateOf(false) }

    BackHandler(enabled = fabMenuExpanded) {
        fabMenuExpanded = false
    }

    LaunchedEffect(uiState.pendingUndo?.eventId) {
        val pending = uiState.pendingUndo ?: return@LaunchedEffect
        val message = when (pending.item.type) {
            ItemType.FOOD -> mealDeletedMessage
            ItemType.DRINK -> drinkDeletedMessage
        }
        val result = snackbarHostState.showSnackbar(
            message = message,
            actionLabel = undoLabel,
            withDismissAction = true,
            duration = SnackbarDuration.Short
        )
        when (result) {
            SnackbarResult.ActionPerformed -> onUndoDelete()
            SnackbarResult.Dismissed -> onDismissUndo(pending.eventId)
        }
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = stringResource(R.string.app_name),
                        style = MaterialTheme.typography.titleLarge
                    )
                }
            )
        },
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        floatingActionButton = {
            FloatingActionButtonMenu(
                expanded = fabMenuExpanded,
                button = {
                    ToggleFloatingActionButton(
                        checked = fabMenuExpanded,
                        onCheckedChange = { fabMenuExpanded = it },
                        modifier = Modifier.semantics {
                            contentDescription = if (fabMenuExpanded) closeLogMenuCd else openLogMenuCd
                        }
                    ) {
                        val iconVector = if (checkedProgress > 0.5f) Icons.Filled.Close else Icons.Filled.Add
                        Icon(
                            imageVector = iconVector,
                            contentDescription = null,
                            modifier = Modifier.animateIcon({ checkedProgress })
                        )
                    }
                }
            ) {
                FloatingActionButtonMenuItem(
                    onClick = {
                        fabMenuExpanded = false
                        onAddDrink()
                    },
                    icon = {
                        Icon(
                            painter = painterResource(R.drawable.ic_drink),
                            contentDescription = null
                        )
                    },
                    text = { Text(text = stringResource(R.string.action_log_drink)) }
                )
                FloatingActionButtonMenuItem(
                    onClick = {
                        fabMenuExpanded = false
                        onAddFood()
                    },
                    icon = {
                        Icon(
                            painter = painterResource(R.drawable.ic_food),
                            contentDescription = null
                        )
                    },
                    text = { Text(text = stringResource(R.string.action_log_food)) }
                )
            }
        }
    ) { innerPadding ->
        when {
            uiState.isLoading -> {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding)
                )
            }

            !uiState.hasAnyItems && uiState.selectedFilter == null -> {
                EmptyLogState(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding)
                )
            }

            else -> {
                BoxWithConstraints(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding)
                ) {
                    // Center a readable column on wide screens while keeping the full width scrollable.
                    val sidePadding = ((maxWidth - MaxContentWidth) / 2).coerceAtLeast(0.dp)
                    Column(modifier = Modifier.fillMaxSize()) {
                        if (uiState.showTypeFilter) {
                            ItemTypeFilterBar(
                                selectedFilter = uiState.selectedFilter,
                                onFilterChange = onFilterChange,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(
                                        start = sidePadding + 16.dp,
                                        end = sidePadding + 16.dp,
                                        top = 4.dp,
                                        bottom = 8.dp
                                    )
                            )
                        }

                        if (uiState.sections.isEmpty()) {
                            EmptyFilteredLogState(
                                filter = uiState.selectedFilter,
                                onShowAll = { onFilterChange(null) },
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxWidth()
                            )
                        } else {
                            LazyColumn(
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxWidth(),
                                contentPadding = PaddingValues(
                                    start = sidePadding,
                                    end = sidePadding,
                                    bottom = 96.dp
                                )
                            ) {
                                uiState.sections.forEach { section ->
                                    stickyHeader(key = "header_${section.date}") {
                                        DaySectionHeader(header = section.header)
                                    }
                                    items(
                                        items = section.items,
                                        key = { item -> item.id }
                                    ) { item ->
                                        SwipeableItemRow(
                                            item = item,
                                            zoneId = zoneId,
                                            imageLoader = imageLoader,
                                            onClick = { onItemClick(item.id) },
                                            onDelete = { onDeleteItem(item.id) },
                                            modifier = Modifier.animateItem()
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun ItemTypeFilterBar(
    selectedFilter: ItemType?,
    onFilterChange: (ItemType?) -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier.selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween)
    ) {
        ToggleButton(
            checked = selectedFilter == null,
            onCheckedChange = { if (it) onFilterChange(null) },
            shapes = ButtonGroupDefaults.connectedLeadingButtonShapes(),
            modifier = Modifier
                .weight(1f)
                .semantics { role = Role.RadioButton }
        ) {
            Text(text = stringResource(R.string.filter_all))
        }
        ToggleButton(
            checked = selectedFilter == ItemType.FOOD,
            onCheckedChange = { if (it) onFilterChange(ItemType.FOOD) },
            shapes = ButtonGroupDefaults.connectedMiddleButtonShapes(),
            modifier = Modifier
                .weight(1f)
                .semantics { role = Role.RadioButton }
        ) {
            Text(text = stringResource(R.string.filter_food))
        }
        ToggleButton(
            checked = selectedFilter == ItemType.DRINK,
            onCheckedChange = { if (it) onFilterChange(ItemType.DRINK) },
            shapes = ButtonGroupDefaults.connectedTrailingButtonShapes(),
            modifier = Modifier
                .weight(1f)
                .semantics { role = Role.RadioButton }
        ) {
            Text(text = stringResource(R.string.filter_drinks))
        }
    }
}

@Composable
private fun EmptyFilteredLogState(filter: ItemType?, onShowAll: () -> Unit, modifier: Modifier = Modifier) {
    val titleRes = when (filter) {
        ItemType.FOOD -> R.string.empty_filter_food_title
        ItemType.DRINK -> R.string.empty_filter_drink_title
        null -> R.string.empty_log_title
    }
    Column(
        modifier = modifier.padding(horizontal = 32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            text = stringResource(titleRes),
            style = MaterialTheme.typography.titleMedium,
            textAlign = TextAlign.Center
        )
        if (filter != null) {
            Spacer(modifier = Modifier.height(8.dp))
            TextButton(onClick = onShowAll) {
                Text(text = stringResource(R.string.action_show_all))
            }
        }
    }
}

@Composable
private fun EmptyLogState(modifier: Modifier = Modifier) {
    Column(
        modifier = modifier.padding(horizontal = 32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Surface(
            shape = CircleShape,
            color = MaterialTheme.colorScheme.primaryContainer,
            modifier = Modifier.size(96.dp)
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    painter = painterResource(R.drawable.ic_launcher_monochrome),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.size(72.dp)
                )
            }
        }
        Spacer(modifier = Modifier.height(20.dp))
        Text(
            text = stringResource(R.string.empty_log_title),
            style = MaterialTheme.typography.titleMedium,
            textAlign = TextAlign.Center
        )
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = stringResource(R.string.empty_log_subtitle),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center
        )
    }
}

@Composable
private fun DaySectionHeader(header: DayHeaderLabel) {
    val label = when (header) {
        DayHeaderLabel.Today -> stringResource(R.string.day_today)
        DayHeaderLabel.Yesterday -> stringResource(R.string.day_yesterday)
        is DayHeaderLabel.Date -> DateTimeFormatting.formatDay(header.date, header.includeYear)
    }
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.surface
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier
                .semantics { heading() }
                .padding(horizontal = 16.dp, vertical = 10.dp)
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SwipeableItemRow(
    item: LogItem,
    zoneId: ZoneId,
    imageLoader: ImageLoader?,
    onClick: () -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier
) {
    val dismissState = rememberSwipeToDismissBoxState()
    val deleteLabel = stringResource(
        when (item.type) {
            ItemType.FOOD -> R.string.action_delete
            ItemType.DRINK -> R.string.action_delete_drink
        }
    )

    SwipeToDismissBox(
        state = dismissState,
        modifier = modifier,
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
                    .padding(horizontal = 24.dp),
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
        Surface(color = MaterialTheme.colorScheme.surface) {
            Column(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 64.dp)
                        .semantics {
                            customActions = listOf(
                                CustomAccessibilityAction(deleteLabel) {
                                    onDelete()
                                    true
                                }
                            )
                        }
                        .clickable(onClick = onClick)
                        .padding(horizontal = 16.dp, vertical = 14.dp),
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
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(14.dp)
                            )
                            Text(
                                text = item.location?.let { location ->
                                    stringResource(
                                        R.string.date_time_joined,
                                        DateTimeFormatting.formatShortTime(item.consumedAt, zoneId),
                                        location.label
                                    )
                                } ?: DateTimeFormatting.formatShortTime(item.consumedAt, zoneId),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
                HorizontalDivider(
                    modifier = Modifier.padding(horizontal = 16.dp),
                    color = MaterialTheme.colorScheme.outline.copy(alpha = 0.2f)
                )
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

private val PreviewNow: Instant = Instant.parse("2026-11-21T18:30:00Z")

private fun previewItem(id: Long, type: ItemType, description: String, consumedAt: Instant, photoCount: Int = 0) =
    LogItem(
        id = id,
        uuid = "00000000-0000-4000-8000-%012d".format(id),
        type = type,
        description = description,
        consumedAt = consumedAt,
        createdAt = consumedAt,
        updatedAt = consumedAt,
        photos = List(photoCount) { index ->
            ItemPhoto(index.toLong(), id, "preview-$id-$index.enc", index, consumedAt)
        }
    )

@PreviewLightDark
@Composable
private fun LogScreenPreview() {
    val olderDay = LocalDate.of(2026, 11, 17)
    MorselTheme(dynamicColor = false) {
        LogScreen(
            uiState = LogUiState(
                isLoading = false,
                showTypeFilter = true,
                hasAnyItems = true,
                sections = listOf(
                    ItemDaySection(
                        date = LocalDate.of(2026, 11, 21),
                        header = DayHeaderLabel.Today,
                        items = listOf(
                            previewItem(
                                3,
                                ItemType.FOOD,
                                "Sourdough toast with avocado and eggs",
                                PreviewNow,
                                photoCount = 3
                            ),
                            previewItem(2, ItemType.DRINK, "Oat milk latte", PreviewNow.minusSeconds(3 * 3600))
                        )
                    ),
                    ItemDaySection(
                        date = olderDay,
                        header = DayHeaderLabel.Date(olderDay, includeYear = false),
                        items = listOf(
                            previewItem(
                                1,
                                ItemType.FOOD,
                                "Tonkotsu ramen",
                                PreviewNow.minusSeconds(4 * 24 * 3600),
                                1
                            )
                        )
                    )
                )
            ),
            zoneId = ZoneOffset.UTC,
            imageLoader = null,
            onAddFood = {},
            onAddDrink = {},
            onFilterChange = {},
            onItemClick = {},
            onDeleteItem = {},
            onUndoDelete = {},
            onDismissUndo = {}
        )
    }
}

@Preview
@Composable
private fun LogScreenEmptyPreview() {
    MorselTheme(dynamicColor = false) {
        LogScreen(
            uiState = LogUiState(isLoading = false),
            zoneId = ZoneOffset.UTC,
            imageLoader = null,
            onAddFood = {},
            onAddDrink = {},
            onFilterChange = {},
            onItemClick = {},
            onDeleteItem = {},
            onUndoDelete = {},
            onDismissUndo = {}
        )
    }
}
