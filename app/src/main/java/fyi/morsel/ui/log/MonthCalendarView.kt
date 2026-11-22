package fyi.morsel.ui.log

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import fyi.morsel.R
import fyi.morsel.ui.common.DateTimeFormatting
import java.time.LocalDate

private const val MAX_MONTH_DOTS = 4
private const val DAYS_PER_WEEK = 7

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
