package fyi.morsel.ui.log

import android.text.format.DateFormat
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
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
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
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
import fyi.morsel.ui.common.DayHeaderLabel
import fyi.morsel.ui.common.labelRes
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale

private const val MAX_WEEK_CHIPS_PER_DAY = 6
private const val MAX_MONTH_DOTS = 4
private const val DAYS_PER_WEEK = 7

@Composable
internal fun DayCalendarList(
    sections: List<CalendarDaySection>,
    today: LocalDate,
    listState: LazyListState,
    sidePadding: Dp,
    zoneId: ZoneId,
    imageLoader: ImageLoader?,
    isPinching: Boolean,
    onEntryClick: (Long) -> Unit,
    onAddItemToEntry: (Long) -> Unit,
    onDeleteEntry: (Long) -> Unit,
    modifier: Modifier = Modifier,
    onLogPlannedEntry: (Long) -> Unit = {},
    onLogPlannedWithPhoto: (PlannedEntry) -> Unit = {},
    onOpenPlannedActions: (PlannedEntry) -> Unit = {},
    onEditPlannedEntry: (Long) -> Unit = {},
    onSkipPlannedEntry: (Long) -> Unit = {},
    onDeletePlannedEntry: (Long) -> Unit = {},
    onPlanForDate: ((LocalDate) -> Unit)? = null
) {
    val context = LocalContext.current
    val locale = LocalLocale.current.platformLocale
    val is24Hour = remember(context) { DateFormat.is24HourFormat(context) }

    LazyColumn(
        state = listState,
        modifier = modifier,
        contentPadding = PaddingValues(start = sidePadding, end = sidePadding, bottom = 96.dp)
    ) {
        items(
            items = sections,
            key = { section -> "day_${section.date}" }
        ) { section ->
            DayScheduleBlock(
                section = section,
                currentYear = today.year,
                listState = listState,
                zoneId = zoneId,
                is24Hour = is24Hour,
                locale = locale,
                imageLoader = imageLoader,
                isPinching = isPinching,
                onEntryClick = onEntryClick,
                onAddItemToEntry = onAddItemToEntry,
                onDeleteEntry = onDeleteEntry,
                onLogPlannedEntry = onLogPlannedEntry,
                onLogPlannedWithPhoto = onLogPlannedWithPhoto,
                onOpenPlannedActions = onOpenPlannedActions,
                onEditPlannedEntry = onEditPlannedEntry,
                onSkipPlannedEntry = onSkipPlannedEntry,
                onDeletePlannedEntry = onDeletePlannedEntry,
                onPlanForDate = onPlanForDate,
                modifier = Modifier.animateItem()
            )
        }
    }
}

@Composable
private fun DayScheduleBlock(
    section: CalendarDaySection,
    currentYear: Int,
    listState: LazyListState,
    zoneId: ZoneId,
    is24Hour: Boolean,
    locale: Locale,
    imageLoader: ImageLoader?,
    isPinching: Boolean,
    onEntryClick: (Long) -> Unit,
    onAddItemToEntry: (Long) -> Unit,
    onDeleteEntry: (Long) -> Unit,
    onLogPlannedEntry: (Long) -> Unit,
    onLogPlannedWithPhoto: (PlannedEntry) -> Unit,
    onOpenPlannedActions: (PlannedEntry) -> Unit,
    onEditPlannedEntry: (Long) -> Unit,
    onSkipPlannedEntry: (Long) -> Unit,
    onDeletePlannedEntry: (Long) -> Unit,
    onPlanForDate: ((LocalDate) -> Unit)?,
    modifier: Modifier = Modifier
) {
    var monthHeaderHeightPx by remember { mutableIntStateOf(0) }
    var rowHeightPx by remember { mutableIntStateOf(0) }
    var gutterHeightPx by remember { mutableIntStateOf(0) }
    val itemKey = "day_${section.date}"

    Column(modifier = modifier.fillMaxWidth()) {
        if (section.showMonthHeader) {
            MonthBoundaryDivider(
                label = DateTimeFormatting.formatMonthYear(
                    yearMonth = section.yearMonth,
                    includeYear = section.yearMonth.year != currentYear
                ),
                modifier = Modifier.onSizeChanged { monthHeaderHeightPx = it.height }
            )
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .onSizeChanged { rowHeightPx = it.height }
                .padding(start = 12.dp, end = 16.dp, top = 8.dp, bottom = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.Top
        ) {
            // Pins the date gutter to the top of the viewport while a tall multi-entry day scrolls past.
            DayDateGutter(
                section = section,
                modifier = Modifier
                    .width(60.dp)
                    .onSizeChanged { gutterHeightPx = it.height }
                    .graphicsLayer {
                        val info = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.key == itemKey }
                        val scrolledPast = if (info != null) -info.offset - monthHeaderHeightPx else 0
                        val maxTravel = (rowHeightPx - gutterHeightPx - 16).coerceAtLeast(0)
                        translationY = scrolledPast.coerceIn(0, maxTravel).toFloat()
                    }
            )

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (section.entries.isEmpty() && section.plannedEntries.isEmpty() && section.isToday) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = stringResource(R.string.calendar_empty_today),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 16.dp)
                        )
                    }
                } else {
                    section.plannedEntries.forEach { plan ->
                        PlannedDayEntryCard(
                            plan = plan,
                            isFuture = section.isFuture,
                            is24Hour = is24Hour,
                            locale = locale,
                            swipeEnabled = !isPinching,
                            onLogNow = { onLogPlannedEntry(plan.id) },
                            onLogWithPhoto = { onLogPlannedWithPhoto(plan) },
                            onOpenActions = { onOpenPlannedActions(plan) },
                            onEdit = { onEditPlannedEntry(plan.id) },
                            onSkip = { onSkipPlannedEntry(plan.id) },
                            onDelete = { onDeletePlannedEntry(plan.id) }
                        )
                    }

                    section.entries.forEach { entry ->
                        SwipeableDayEntryCard(
                            entry = entry,
                            isToday = section.isToday,
                            zoneId = zoneId,
                            imageLoader = imageLoader,
                            swipeEnabled = !isPinching,
                            onClick = { onEntryClick(entry.id) },
                            onAddItem = { onAddItemToEntry(entry.id) },
                            onDelete = { onDeleteEntry(entry.id) }
                        )
                    }

                    if (section.isFuture && onPlanForDate != null) {
                        val planDateCd = stringResource(
                            R.string.calendar_future_plan_cd,
                            DateTimeFormatting.formatFullDate(section.date, locale)
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.End
                        ) {
                            TextButton(
                                onClick = { onPlanForDate(section.date) },
                                modifier = Modifier
                                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                    .semantics { contentDescription = planDateCd }
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Add,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(4.dp))
                                Text(
                                    text = stringResource(R.string.calendar_future_plan_action),
                                    style = MaterialTheme.typography.labelLarge
                                )
                            }
                        }
                    }
                }
            }
        }

        HorizontalDivider(
            modifier = Modifier.padding(horizontal = 16.dp),
            color = MaterialTheme.colorScheme.outline.copy(alpha = 0.16f)
        )
    }
}

@Composable
private fun MonthBoundaryDivider(label: String, modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f)
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier
                .semantics { heading() }
                .padding(horizontal = 16.dp, vertical = 8.dp)
        )
    }
}

@Composable
private fun DayDateGutter(section: CalendarDaySection, modifier: Modifier = Modifier) {
    val locale = LocalLocale.current.platformLocale
    val fullDate = DateTimeFormatting.formatFullDate(section.date, locale)
    val gutterCd = when (section.header) {
        DayHeaderLabel.Today -> "${stringResource(R.string.day_today)}, $fullDate"
        DayHeaderLabel.Yesterday -> "${stringResource(R.string.day_yesterday)}, $fullDate"
        is DayHeaderLabel.Date -> "${DateTimeFormatting.formatFullWeekday(section.date.dayOfWeek, locale)}, $fullDate"
    }
    val topLabel = if (section.isToday) {
        stringResource(R.string.day_today)
    } else {
        DateTimeFormatting.formatShortWeekday(section.date.dayOfWeek, locale).uppercase(locale)
    }

    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = modifier
            .padding(top = 2.dp)
            .semantics(mergeDescendants = true) {
                heading()
                contentDescription = gutterCd
            }
    ) {
        Text(
            text = topLabel,
            style = MaterialTheme.typography.labelMedium,
            color = if (section.isToday) {
                MaterialTheme.colorScheme.primary
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Spacer(modifier = Modifier.height(2.dp))
        if (section.isToday) {
            Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(36.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Text(
                        text = section.date.dayOfMonth.toString(),
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onPrimary
                    )
                }
            }
        } else {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier.size(36.dp)
            ) {
                Text(
                    text = section.date.dayOfMonth.toString(),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PlannedDayEntryCard(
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

private fun Modifier.dashedRoundedBorder(color: Color, cornerRadius: Dp, strokeWidth: Dp): Modifier = drawWithContent {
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
private fun SwipeableDayEntryCard(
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

@Composable
internal fun WeekCalendarList(
    sections: List<CalendarWeekSection>,
    today: LocalDate,
    listState: LazyListState,
    sidePadding: Dp,
    onEntryClick: (Long) -> Unit,
    onOpenDateInDayView: (LocalDate) -> Unit,
    modifier: Modifier = Modifier
) {
    LazyColumn(
        state = listState,
        modifier = modifier,
        contentPadding = PaddingValues(start = sidePadding, end = sidePadding, bottom = 96.dp)
    ) {
        items(
            items = sections,
            key = { section -> "week_${section.weekStart}" }
        ) { section ->
            WeekSectionCard(
                section = section,
                currentYear = today.year,
                onEntryClick = onEntryClick,
                onOpenDateInDayView = onOpenDateInDayView,
                modifier = Modifier.animateItem()
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun WeekSectionCard(
    section: CalendarWeekSection,
    currentYear: Int,
    onEntryClick: (Long) -> Unit,
    onOpenDateInDayView: (LocalDate) -> Unit,
    modifier: Modifier = Modifier
) {
    val rangeText = DateTimeFormatting.formatWeekRange(section.weekStart, section.weekEnd, currentYear)
    val headerText = if (section.isCurrentWeek) {
        stringResource(R.string.calendar_this_week, rangeText)
    } else {
        rangeText
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(
            text = headerText,
            style = MaterialTheme.typography.titleSmall,
            color = if (section.isCurrentWeek) {
                MaterialTheme.colorScheme.primary
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
            modifier = Modifier.semantics { heading() }
        )

        section.days.forEach { day ->
            WeekDayRow(
                day = day,
                onEntryClick = onEntryClick,
                onOpenDateInDayView = onOpenDateInDayView
            )
        }

        HorizontalDivider(
            modifier = Modifier.padding(top = 4.dp),
            color = MaterialTheme.colorScheme.outline.copy(alpha = 0.18f)
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun WeekDayRow(day: CalendarWeekDay, onEntryClick: (Long) -> Unit, onOpenDateInDayView: (LocalDate) -> Unit) {
    val locale = LocalLocale.current.platformLocale
    val openDayCd = stringResource(
        R.string.calendar_week_open_day_cd,
        DateTimeFormatting.formatFullDate(day.date, locale)
    )
    val dayShortLabel = DateTimeFormatting.formatShortWeekday(day.date.dayOfWeek, locale).uppercase(locale)

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.Top
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
            modifier = Modifier
                .defaultMinSize(minWidth = 52.dp, minHeight = 48.dp)
                .clip(RoundedCornerShape(10.dp))
                .clickable(role = Role.Button) { onOpenDateInDayView(day.date) }
                .semantics(mergeDescendants = true) { contentDescription = openDayCd }
                .padding(horizontal = 4.dp, vertical = 4.dp)
        ) {
            Text(
                text = dayShortLabel,
                style = MaterialTheme.typography.labelSmall,
                color = if (day.isToday) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
                maxLines = 1
            )
            if (day.isToday) {
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(26.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Text(
                            text = day.date.dayOfMonth.toString(),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onPrimary
                        )
                    }
                }
            } else {
                Text(
                    text = day.date.dayOfMonth.toString(),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
        }

        val dayLoggedItems = day.entries.flatMap { entry -> entry.items.map { item -> entry.id to item } }
        val totalChipCount = day.plannedEntries.size + dayLoggedItems.size
        if (totalChipCount == 0 && day.isToday) {
            Text(
                text = stringResource(R.string.calendar_empty_today),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .weight(1f)
                    .padding(vertical = 12.dp)
            )
        } else {
            val visiblePlanned = day.plannedEntries.take(MAX_WEEK_CHIPS_PER_DAY)
            val remainingSlots = (MAX_WEEK_CHIPS_PER_DAY - visiblePlanned.size).coerceAtLeast(0)
            val visibleLogged = dayLoggedItems.take(remainingSlots)
            val overflowCount = (totalChipCount - visiblePlanned.size - visibleLogged.size).coerceAtLeast(0)
            FlowRow(
                modifier = Modifier.weight(1f),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                visiblePlanned.forEach { plan ->
                    WeekPlannedChip(
                        plan = plan,
                        onClick = { onOpenDateInDayView(day.date) }
                    )
                }
                visibleLogged.forEach { (entryId, item) ->
                    WeekItemChip(item = item, onClick = { onEntryClick(entryId) })
                }
                if (overflowCount > 0) {
                    Surface(
                        onClick = { onOpenDateInDayView(day.date) },
                        shape = RoundedCornerShape(10.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .semantics { contentDescription = openDayCd }
                    ) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)
                        ) {
                            Text(
                                text = stringResource(R.string.calendar_week_more_items, overflowCount),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun WeekPlannedChip(plan: PlannedEntry, onClick: () -> Unit) {
    val slotLabel = stringResource(plan.slot.labelRes())
    val summary = plan.items.firstOrNull()?.description.orEmpty()
    val chipText = stringResource(R.string.calendar_week_planned_chip, slotLabel, summary)

    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        contentColor = MaterialTheme.colorScheme.onSurface,
        modifier = Modifier
            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
            .widthIn(max = 220.dp)
            .dashedRoundedBorder(
                color = MaterialTheme.colorScheme.outline,
                cornerRadius = 10.dp,
                strokeWidth = 1.dp
            )
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 12.dp)
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_calendar_plan),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.secondary,
                modifier = Modifier.size(14.dp)
            )
            Text(
                text = chipText,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun WeekItemChip(item: LogItem, onClick: () -> Unit) {
    val containerColor = when (item.type) {
        ItemType.FOOD -> MaterialTheme.colorScheme.primaryContainer
        ItemType.DRINK -> MaterialTheme.colorScheme.tertiaryContainer
    }
    val contentColor = when (item.type) {
        ItemType.FOOD -> MaterialTheme.colorScheme.onPrimaryContainer
        ItemType.DRINK -> MaterialTheme.colorScheme.onTertiaryContainer
    }
    val iconRes = when (item.type) {
        ItemType.FOOD -> R.drawable.ic_food
        ItemType.DRINK -> R.drawable.ic_drink
    }
    val typeLabel = stringResource(
        when (item.type) {
            ItemType.FOOD -> R.string.item_type_food
            ItemType.DRINK -> R.string.item_type_drink
        }
    )

    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(10.dp),
        color = containerColor,
        contentColor = contentColor,
        modifier = Modifier
            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
            .widthIn(max = 220.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 12.dp)
        ) {
            Icon(
                painter = painterResource(iconRes),
                contentDescription = typeLabel,
                tint = contentColor,
                modifier = Modifier.size(14.dp)
            )
            Text(
                text = item.description,
                style = MaterialTheme.typography.bodyMedium,
                color = contentColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
internal fun MonthCalendarList(
    sections: List<CalendarMonthSection>,
    listState: LazyListState,
    sidePadding: Dp,
    onOpenDateInDayView: (LocalDate) -> Unit,
    modifier: Modifier = Modifier,
    onPlanForDate: ((LocalDate) -> Unit)? = null
) {
    LazyColumn(
        state = listState,
        modifier = modifier,
        contentPadding = PaddingValues(start = sidePadding, end = sidePadding, bottom = 96.dp)
    ) {
        items(
            items = sections,
            key = { section -> "month_${section.yearMonth}" }
        ) { section ->
            MonthGridSection(
                section = section,
                onOpenDateInDayView = onOpenDateInDayView,
                onPlanForDate = onPlanForDate,
                modifier = Modifier.animateItem()
            )
        }
    }
}

@Composable
private fun MonthGridSection(
    section: CalendarMonthSection,
    onOpenDateInDayView: (LocalDate) -> Unit,
    onPlanForDate: ((LocalDate) -> Unit)?,
    modifier: Modifier = Modifier
) {
    val orderedWeekdays = remember(section.firstDayOfWeek) {
        DateTimeFormatting.orderedDaysOfWeek(section.firstDayOfWeek)
    }
    val totalSlots = section.leadingEmptyCells + section.days.size
    val weekRowCount = (totalSlots + DAYS_PER_WEEK - 1) / DAYS_PER_WEEK

    Column(
        modifier = modifier
            .fillMaxWidth()
            // 8.dp horizontal padding keeps every day cell >= 48.dp wide on 360.dp screens.
            .padding(horizontal = 8.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Text(
            text = DateTimeFormatting.formatMonthYear(section.yearMonth, includeYear = true),
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier
                .padding(horizontal = 8.dp)
                .semantics { heading() }
        )

        Row(modifier = Modifier.fillMaxWidth()) {
            orderedWeekdays.forEach { dayOfWeek ->
                Text(
                    text = DateTimeFormatting.formatNarrowWeekday(dayOfWeek),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.weight(1f)
                )
            }
        }

        for (rowIndex in 0 until weekRowCount) {
            Row(modifier = Modifier.fillMaxWidth()) {
                for (colIndex in 0 until DAYS_PER_WEEK) {
                    val slotIndex = rowIndex * DAYS_PER_WEEK + colIndex
                    val dayIndex = slotIndex - section.leadingEmptyCells
                    if (dayIndex in section.days.indices) {
                        MonthDayCell(
                            day = section.days[dayIndex],
                            onOpenDateInDayView = onOpenDateInDayView,
                            onPlanForDate = onPlanForDate,
                            modifier = Modifier.weight(1f)
                        )
                    } else {
                        Spacer(
                            modifier = Modifier
                                .weight(1f)
                                .height(54.dp)
                        )
                    }
                }
            }
        }

        HorizontalDivider(
            modifier = Modifier.padding(top = 8.dp, start = 8.dp, end = 8.dp),
            color = MaterialTheme.colorScheme.outline.copy(alpha = 0.16f)
        )
    }
}

@Composable
private fun MonthDayCell(
    day: MonthDaySummary,
    onOpenDateInDayView: (LocalDate) -> Unit,
    onPlanForDate: ((LocalDate) -> Unit)?,
    modifier: Modifier = Modifier
) {
    val fullDate = DateTimeFormatting.formatFullDate(day.date)
    val cellDescription = monthDayAccessibilityDescription(fullDate = fullDate, day = day)
    val canOpenInDayView = day.hasAnyActivity || day.isToday
    val canQuickPlan = !canOpenInDayView && day.isFuture && onPlanForDate != null

    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Top,
        modifier = modifier
            .defaultMinSize(minWidth = 48.dp, minHeight = 54.dp)
            .clip(RoundedCornerShape(10.dp))
            .then(
                when {
                    canOpenInDayView -> Modifier.clickable(role = Role.Button) { onOpenDateInDayView(day.date) }
                    canQuickPlan -> Modifier.clickable(role = Role.Button) { onPlanForDate(day.date) }
                    else -> Modifier
                }
            )
            .clearAndSetSemantics { contentDescription = cellDescription }
            .padding(vertical = 4.dp, horizontal = 2.dp)
    ) {
        if (day.isToday) {
            Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(28.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Text(
                        text = day.date.dayOfMonth.toString(),
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onPrimary
                    )
                }
            }
        } else {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier.size(28.dp)
            ) {
                Text(
                    text = day.date.dayOfMonth.toString(),
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = if (day.hasAnyActivity) FontWeight.Medium else FontWeight.Normal,
                    color = if (day.hasAnyActivity) {
                        MaterialTheme.colorScheme.onSurface
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    }
                )
            }
        }

        Spacer(modifier = Modifier.height(3.dp))
        MonthDayIndicators(
            foodCount = day.foodCount,
            drinkCount = day.drinkCount,
            plannedCount = day.plannedCount
        )
    }
}

@Composable
private fun MonthDayIndicators(foodCount: Int, drinkCount: Int, plannedCount: Int) {
    val total = foodCount + drinkCount + plannedCount
    if (total == 0) return

    if (total <= MAX_MONTH_DOTS) {
        // Distinct shapes (rounded square for food, filled circle for drink, hollow ring for planned)
        // reinforce color for colorblind users.
        Row(
            horizontalArrangement = Arrangement.spacedBy(3.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            repeat(foodCount) {
                Box(
                    modifier = Modifier
                        .size(6.dp)
                        .clip(RoundedCornerShape(2.dp))
                        .background(MaterialTheme.colorScheme.primary)
                )
            }
            repeat(drinkCount) {
                Box(
                    modifier = Modifier
                        .size(6.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.tertiary)
                )
            }
            repeat(plannedCount) {
                Box(
                    modifier = Modifier
                        .size(7.dp)
                        .border(
                            width = 1.5.dp,
                            color = MaterialTheme.colorScheme.secondary,
                            shape = CircleShape
                        )
                )
            }
        }
    } else {
        Row(
            horizontalArrangement = Arrangement.spacedBy(2.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (foodCount > 0) {
                MonthCountPill(
                    count = foodCount,
                    shape = RoundedCornerShape(4.dp),
                    containerColor = MaterialTheme.colorScheme.primaryContainer,
                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer
                )
            }
            if (drinkCount > 0) {
                MonthCountPill(
                    count = drinkCount,
                    shape = CircleShape,
                    containerColor = MaterialTheme.colorScheme.tertiaryContainer,
                    contentColor = MaterialTheme.colorScheme.onTertiaryContainer
                )
            }
            if (plannedCount > 0) {
                Surface(
                    shape = CircleShape,
                    color = Color.Transparent,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.secondary)
                ) {
                    Text(
                        text = plannedCount.toString(),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.secondary,
                        modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun MonthCountPill(count: Int, shape: RoundedCornerShape, containerColor: Color, contentColor: Color) {
    Surface(shape = shape, color = containerColor) {
        Text(
            text = count.toString(),
            style = MaterialTheme.typography.labelSmall,
            color = contentColor,
            modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp)
        )
    }
}

@Composable
private fun monthDayAccessibilityDescription(fullDate: String, day: MonthDaySummary): String {
    if (!day.hasAnyActivity) {
        return stringResource(
            if (day.isToday) R.string.calendar_month_cell_today_no_items else R.string.calendar_month_cell_no_items,
            fullDate
        )
    }
    val parts = buildList {
        if (day.foodCount > 0) {
            add(pluralStringResource(R.plurals.calendar_meal_count, day.foodCount, day.foodCount))
        }
        if (day.drinkCount > 0) {
            add(pluralStringResource(R.plurals.calendar_drink_count, day.drinkCount, day.drinkCount))
        }
        if (day.plannedCount > 0) {
            add(pluralStringResource(R.plurals.calendar_planned_count, day.plannedCount, day.plannedCount))
        }
    }
    var summary = parts.first()
    for (index in 1 until parts.size) {
        summary = stringResource(R.string.calendar_counts_joined, summary, parts[index])
    }
    return stringResource(
        if (day.isToday) R.string.calendar_month_cell_today_summary else R.string.calendar_month_cell_summary,
        fullDate,
        summary
    )
}
