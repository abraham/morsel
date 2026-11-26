package fyi.morsel.ui.log

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import fyi.morsel.R
import fyi.morsel.data.ItemType
import fyi.morsel.data.LogItem
import fyi.morsel.data.PlannedEntry
import fyi.morsel.ui.common.DateTimeFormatting
import fyi.morsel.ui.common.labelRes
import java.time.LocalDate

private const val MAX_WEEK_CHIPS_PER_DAY = 6

@Composable
internal fun WeekCalendarList(
    sections: List<CalendarWeekSection>,
    today: LocalDate,
    listState: LazyListState,
    sidePadding: Dp,
    onEntryClick: (Long) -> Unit,
    onOpenDateInDayView: (LocalDate) -> Unit,
    modifier: Modifier = Modifier,
    onPlanWeek: ((LocalDate) -> Unit)? = null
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
                today = today,
                onEntryClick = onEntryClick,
                onOpenDateInDayView = onOpenDateInDayView,
                onPlanWeek = onPlanWeek,
                modifier = Modifier.animateItem()
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun WeekSectionCard(
    section: CalendarWeekSection,
    today: LocalDate,
    onEntryClick: (Long) -> Unit,
    onOpenDateInDayView: (LocalDate) -> Unit,
    onPlanWeek: ((LocalDate) -> Unit)?,
    modifier: Modifier = Modifier
) {
    val rangeText = DateTimeFormatting.formatWeekRange(section.weekStart, section.weekEnd, today.year)
    val headerText = if (section.isCurrentWeek) {
        stringResource(R.string.calendar_this_week, rangeText)
    } else {
        rangeText
    }
    val canPlanThisWeek = onPlanWeek != null && !section.weekEnd.isBefore(today)

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = headerText,
                style = MaterialTheme.typography.titleSmall,
                color = if (section.isCurrentWeek) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
                modifier = Modifier
                    .weight(1f)
                    .semantics { heading() }
            )
            if (canPlanThisWeek) {
                TextButton(
                    onClick = { onPlanWeek(section.weekStart) },
                    modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                ) {
                    Text(text = stringResource(R.string.calendar_week_plan_action))
                }
            }
        }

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
