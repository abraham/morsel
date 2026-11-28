package fyi.morsel.ui.log

import android.text.format.DateFormat
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.layout.LazyLayoutCacheWindow
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.ImageLoader
import fyi.morsel.R
import fyi.morsel.data.PlannedEntry
import fyi.morsel.ui.balance.DayBalanceStrip
import fyi.morsel.ui.common.DateTimeFormatting
import fyi.morsel.ui.common.DayHeaderLabel
import fyi.morsel.ui.common.PendingPhotoUiStatus
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale

internal val CalendarCacheWindow: LazyLayoutCacheWindow = LazyLayoutCacheWindow(
    aheadFraction = 0.5f,
    behindFraction = 0.25f
)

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
    onPlanForDate: ((LocalDate) -> Unit)? = null,
    onOpenDayBalance: ((LocalDate) -> Unit)? = null,
    onOpenEntryBalance: ((Long) -> Unit)? = null,
    onOpenPlannedBalance: ((Long) -> Unit)? = null,
    pendingPhotoStates: Map<String, PendingPhotoUiStatus> = emptyMap(),
    onDownloadPendingPhoto: ((String) -> Unit)? = null
) {
    val context = LocalContext.current
    val locale = LocalLocale.current.platformLocale
    val is24Hour = remember(context) { DateFormat.is24HourFormat(context) }

    LazyColumn(
        state = listState,
        modifier = modifier,
        contentPadding = PaddingValues(start = sidePadding, end = sidePadding, bottom = 96.dp),
        cacheWindow = CalendarCacheWindow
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
                onOpenDayBalance = onOpenDayBalance,
                onOpenEntryBalance = onOpenEntryBalance,
                onOpenPlannedBalance = onOpenPlannedBalance,
                pendingPhotoStates = pendingPhotoStates,
                onDownloadPendingPhoto = onDownloadPendingPhoto,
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
    onOpenDayBalance: ((LocalDate) -> Unit)?,
    onOpenEntryBalance: ((Long) -> Unit)?,
    onOpenPlannedBalance: ((Long) -> Unit)?,
    pendingPhotoStates: Map<String, PendingPhotoUiStatus>,
    onDownloadPendingPhoto: ((String) -> Unit)?,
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
                    val dayBalance = section.dayBalance
                    if (dayBalance != null && section.entries.isNotEmpty()) {
                        DayBalanceStrip(
                            summary = dayBalance,
                            onClick = onOpenDayBalance?.let { open -> { open(section.date) } }
                        )
                    }

                    section.plannedEntries.forEach { plan ->
                        PlannedDayEntryCard(
                            plan = plan,
                            isFuture = section.isFuture,
                            is24Hour = is24Hour,
                            locale = locale,
                            swipeEnabled = !isPinching,
                            slotBalance = section.plannedBalances[plan.id],
                            onInspectBalance = onOpenPlannedBalance?.let { open -> { open(plan.id) } },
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
                            slotBalance = section.entryBalances[entry.id],
                            onInspectBalance = onOpenEntryBalance?.let { open -> { open(entry.id) } },
                            pendingPhotoStates = pendingPhotoStates,
                            onDownloadPendingPhoto = onDownloadPendingPhoto,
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
