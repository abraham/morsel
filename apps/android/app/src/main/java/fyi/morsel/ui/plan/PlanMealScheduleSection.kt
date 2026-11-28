package fyi.morsel.ui.plan

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlexAlignItems
import androidx.compose.foundation.layout.FlexBox
import androidx.compose.foundation.layout.FlexWrap
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.ToggleButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import fyi.morsel.R
import fyi.morsel.data.EntrySlot
import fyi.morsel.data.PlannedEntryScheduleCalculator
import fyi.morsel.ui.common.DateTimeFormatting
import fyi.morsel.ui.common.countPluralsRes
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.WeekFields
import java.util.Locale

@Composable
internal fun EditSingleDateSection(
    date: LocalDate,
    today: LocalDate,
    locale: Locale,
    enabled: Boolean,
    onOpenDatePicker: () -> Unit
) {
    val label = formatPlanDateWithWeekday(date, today, locale)
    val dateCd = stringResource(R.string.plan_meal_date_cd, label)
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            text = stringResource(R.string.plan_meal_date_label),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        AssistChip(
            onClick = onOpenDatePicker,
            enabled = enabled,
            label = { Text(text = label) },
            leadingIcon = {
                Icon(
                    painter = painterResource(R.drawable.ic_calendar_plan),
                    contentDescription = null,
                    modifier = Modifier.size(AssistChipDefaults.IconSize)
                )
            },
            modifier = Modifier
                .defaultMinSize(minHeight = 48.dp)
                .semantics { contentDescription = dateCd }
        )
    }
}

@Composable
internal fun WhenScheduleSection(
    uiState: PlanMealUiState,
    locale: Locale,
    onModeChange: (PlanScheduleMode) -> Unit,
    onOpenDatePicker: () -> Unit,
    onDayCountChange: (Int) -> Unit,
    onSelectTodayPreset: () -> Unit,
    onSelectTomorrowPreset: () -> Unit,
    onSelectNextDaysPreset: (Int) -> Unit,
    onToggleWeekday: (DayOfWeek) -> Unit,
    onSelectMonFriPreset: () -> Unit,
    onWeekCountChange: (Int) -> Unit
) {
    val enabled = !uiState.isSaving

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(
            text = stringResource(R.string.plan_meal_when_label),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween)
        ) {
            ToggleButton(
                checked = uiState.scheduleMode == PlanScheduleMode.SPAN,
                onCheckedChange = { if (it) onModeChange(PlanScheduleMode.SPAN) },
                enabled = enabled,
                shapes = ButtonGroupDefaults.connectedLeadingButtonShapes(),
                modifier = Modifier
                    .weight(1f)
                    .defaultMinSize(minHeight = 48.dp)
                    .semantics { role = Role.RadioButton }
            ) {
                Text(
                    text = stringResource(R.string.plan_meal_mode_span),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            ToggleButton(
                checked = uiState.scheduleMode == PlanScheduleMode.WEEKDAYS,
                onCheckedChange = { if (it) onModeChange(PlanScheduleMode.WEEKDAYS) },
                enabled = enabled,
                shapes = ButtonGroupDefaults.connectedMiddleButtonShapes(),
                modifier = Modifier
                    .weight(1f)
                    .defaultMinSize(minHeight = 48.dp)
                    .semantics { role = Role.RadioButton }
            ) {
                Text(
                    text = stringResource(R.string.plan_meal_mode_weekdays),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            ToggleButton(
                checked = uiState.scheduleMode == PlanScheduleMode.SINGLE_DAY,
                onCheckedChange = { if (it) onModeChange(PlanScheduleMode.SINGLE_DAY) },
                enabled = enabled,
                shapes = ButtonGroupDefaults.connectedTrailingButtonShapes(),
                modifier = Modifier
                    .weight(1f)
                    .defaultMinSize(minHeight = 48.dp)
                    .semantics { role = Role.RadioButton }
            ) {
                Text(
                    text = stringResource(R.string.plan_meal_mode_single_day),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        when (uiState.scheduleMode) {
            PlanScheduleMode.SPAN -> SpanScheduleControls(
                startDate = uiState.startDate,
                dayCount = uiState.dayCount,
                today = uiState.today,
                locale = locale,
                enabled = enabled,
                onOpenDatePicker = onOpenDatePicker,
                onDayCountChange = onDayCountChange,
                onSelectTodayPreset = onSelectTodayPreset,
                onSelectTomorrowPreset = onSelectTomorrowPreset,
                onSelectNextDaysPreset = onSelectNextDaysPreset
            )

            PlanScheduleMode.WEEKDAYS -> WeekdaysScheduleControls(
                startDate = uiState.startDate,
                selectedWeekdays = uiState.selectedWeekdays,
                weekCount = uiState.weekCount,
                today = uiState.today,
                locale = locale,
                enabled = enabled,
                onOpenDatePicker = onOpenDatePicker,
                onToggleWeekday = onToggleWeekday,
                onSelectMonFriPreset = onSelectMonFriPreset,
                onWeekCountChange = onWeekCountChange
            )

            PlanScheduleMode.SINGLE_DAY -> SingleDayScheduleControls(
                date = uiState.startDate,
                today = uiState.today,
                locale = locale,
                enabled = enabled,
                onOpenDatePicker = onOpenDatePicker,
                onSelectTodayPreset = onSelectTodayPreset,
                onSelectTomorrowPreset = onSelectTomorrowPreset
            )
        }
    }
}

@Composable
private fun SpanScheduleControls(
    startDate: LocalDate,
    dayCount: Int,
    today: LocalDate,
    locale: Locale,
    enabled: Boolean,
    onOpenDatePicker: () -> Unit,
    onDayCountChange: (Int) -> Unit,
    onSelectTodayPreset: () -> Unit,
    onSelectTomorrowPreset: () -> Unit,
    onSelectNextDaysPreset: (Int) -> Unit
) {
    val tomorrow = today.plusDays(1)
    val decrementCd = stringResource(R.string.plan_meal_days_decrement_cd)
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        FlexBox(
            config = {
                wrap(FlexWrap.Wrap)
                rowGap(4.dp)
                columnGap(8.dp)
            }
        ) {
            FilterChip(
                selected = dayCount == 1 && startDate == today,
                onClick = onSelectTodayPreset,
                enabled = enabled,
                label = { Text(text = stringResource(R.string.plan_meal_preset_today)) },
                modifier = Modifier.defaultMinSize(minHeight = 48.dp)
            )
            FilterChip(
                selected = dayCount == 1 && startDate == tomorrow,
                onClick = onSelectTomorrowPreset,
                enabled = enabled,
                label = { Text(text = stringResource(R.string.plan_meal_preset_tomorrow)) },
                modifier = Modifier.defaultMinSize(minHeight = 48.dp)
            )
            FilterChip(
                selected = dayCount == 3,
                onClick = { onSelectNextDaysPreset(3) },
                enabled = enabled,
                label = { Text(text = stringResource(R.string.plan_meal_preset_next_3_days)) },
                modifier = Modifier.defaultMinSize(minHeight = 48.dp)
            )
            FilterChip(
                selected = dayCount == 7,
                onClick = { onSelectNextDaysPreset(7) },
                enabled = enabled,
                label = { Text(text = stringResource(R.string.plan_meal_preset_next_7_days)) },
                modifier = Modifier.defaultMinSize(minHeight = 48.dp)
            )
        }

        FlexBox(
            config = {
                wrap(FlexWrap.Wrap)
                alignItems(FlexAlignItems.Center)
                rowGap(8.dp)
                columnGap(16.dp)
            }
        ) {
            val startLabel = formatPlanDateWithWeekday(startDate, today, locale)
            val startCd = stringResource(R.string.plan_meal_date_cd, startLabel)
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = stringResource(R.string.plan_meal_start_date_label),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                AssistChip(
                    onClick = onOpenDatePicker,
                    enabled = enabled,
                    label = { Text(text = startLabel) },
                    leadingIcon = {
                        Icon(
                            painter = painterResource(R.drawable.ic_calendar_plan),
                            contentDescription = null,
                            modifier = Modifier.size(AssistChipDefaults.IconSize)
                        )
                    },
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .semantics { contentDescription = startCd }
                )
            }

            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = stringResource(R.string.plan_meal_days_label),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    FilledTonalIconButton(
                        onClick = { onDayCountChange(dayCount - 1) },
                        enabled = enabled && dayCount > 1,
                        modifier = Modifier
                            .size(48.dp)
                            .semantics { contentDescription = decrementCd }
                    ) {
                        Text(
                            text = "−",
                            style = MaterialTheme.typography.titleMedium,
                            modifier = Modifier.clearAndSetSemantics {}
                        )
                    }
                    Text(
                        text = dayCount.toString(),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier
                            .widthIn(min = 28.dp)
                            .wrapContentWidth(Alignment.CenterHorizontally)
                    )
                    FilledTonalIconButton(
                        onClick = { onDayCountChange(dayCount + 1) },
                        enabled = enabled && dayCount < PlannedEntryScheduleCalculator.MAX_BATCH_DATES,
                        modifier = Modifier.size(48.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Add,
                            contentDescription = stringResource(R.string.plan_meal_days_increment_cd)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun WeekdaysScheduleControls(
    startDate: LocalDate,
    selectedWeekdays: Set<DayOfWeek>,
    weekCount: Int,
    today: LocalDate,
    locale: Locale,
    enabled: Boolean,
    onOpenDatePicker: () -> Unit,
    onToggleWeekday: (DayOfWeek) -> Unit,
    onSelectMonFriPreset: () -> Unit,
    onWeekCountChange: (Int) -> Unit
) {
    val firstDayOfWeek = remember(locale) { WeekFields.of(locale).firstDayOfWeek }
    val orderedDays = remember(firstDayOfWeek) { DateTimeFormatting.orderedDaysOfWeek(firstDayOfWeek) }
    val weekOptions = listOf(1, 2, 4)

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        FlexBox(
            config = {
                wrap(FlexWrap.Wrap)
                gap(4.dp)
            }
        ) {
            orderedDays.forEach { day ->
                val isSelected = day in selectedWeekdays
                val fullDayName = DateTimeFormatting.formatFullWeekday(day, locale)
                val narrowDayLabel = DateTimeFormatting.formatNarrowWeekday(day, locale)
                Surface(
                    onClick = { onToggleWeekday(day) },
                    enabled = enabled,
                    shape = CircleShape,
                    color = if (isSelected) {
                        MaterialTheme.colorScheme.primaryContainer
                    } else {
                        MaterialTheme.colorScheme.surfaceContainerLow
                    },
                    contentColor = if (isSelected) {
                        MaterialTheme.colorScheme.onPrimaryContainer
                    } else {
                        MaterialTheme.colorScheme.onSurface
                    },
                    border = if (isSelected) {
                        null
                    } else {
                        BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                    },
                    modifier = Modifier
                        .size(48.dp)
                        .semantics {
                            role = Role.Checkbox
                            selected = isSelected
                            contentDescription = fullDayName
                        }
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Text(
                            text = narrowDayLabel,
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                            modifier = Modifier.clearAndSetSemantics {}
                        )
                    }
                }
            }
        }

        FlexBox(
            config = {
                wrap(FlexWrap.Wrap)
                alignItems(FlexAlignItems.Center)
                rowGap(4.dp)
                columnGap(8.dp)
            }
        ) {
            FilterChip(
                selected = selectedWeekdays == PlanMealUiState.DEFAULT_WEEKDAYS,
                onClick = onSelectMonFriPreset,
                enabled = enabled,
                label = { Text(text = stringResource(R.string.plan_meal_preset_mon_fri)) },
                modifier = Modifier.defaultMinSize(minHeight = 48.dp)
            )
            val startLabel = formatPlanDateWithWeekday(startDate, today, locale)
            val startCd = stringResource(R.string.plan_meal_date_cd, startLabel)
            AssistChip(
                onClick = onOpenDatePicker,
                enabled = enabled,
                label = { Text(text = startLabel) },
                leadingIcon = {
                    Icon(
                        painter = painterResource(R.drawable.ic_calendar_plan),
                        contentDescription = null,
                        modifier = Modifier.size(AssistChipDefaults.IconSize)
                    )
                },
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .semantics { contentDescription = startCd }
            )
        }

        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                text = stringResource(R.string.plan_meal_duration_label),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .selectableGroup(),
                horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween)
            ) {
                weekOptions.forEachIndexed { index, count ->
                    val shapes = when (index) {
                        0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                        weekOptions.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                        else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
                    }
                    ToggleButton(
                        checked = weekCount == count,
                        onCheckedChange = { if (it) onWeekCountChange(count) },
                        enabled = enabled,
                        shapes = shapes,
                        modifier = Modifier
                            .weight(1f)
                            .defaultMinSize(minHeight = 48.dp)
                            .semantics { role = Role.RadioButton }
                    ) {
                        Text(
                            text = pluralStringResource(R.plurals.plan_meal_weeks_option, count, count),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SingleDayScheduleControls(
    date: LocalDate,
    today: LocalDate,
    locale: Locale,
    enabled: Boolean,
    onOpenDatePicker: () -> Unit,
    onSelectTodayPreset: () -> Unit,
    onSelectTomorrowPreset: () -> Unit
) {
    val tomorrow = today.plusDays(1)
    val label = formatPlanDateWithWeekday(date, today, locale)
    val dateCd = stringResource(R.string.plan_meal_date_cd, label)
    FlexBox(
        config = {
            wrap(FlexWrap.Wrap)
            rowGap(4.dp)
            columnGap(8.dp)
        }
    ) {
        FilterChip(
            selected = date == today,
            onClick = onSelectTodayPreset,
            enabled = enabled,
            label = { Text(text = stringResource(R.string.plan_meal_preset_today)) },
            modifier = Modifier.defaultMinSize(minHeight = 48.dp)
        )
        FilterChip(
            selected = date == tomorrow,
            onClick = onSelectTomorrowPreset,
            enabled = enabled,
            label = { Text(text = stringResource(R.string.plan_meal_preset_tomorrow)) },
            modifier = Modifier.defaultMinSize(minHeight = 48.dp)
        )
        AssistChip(
            onClick = onOpenDatePicker,
            enabled = enabled,
            label = { Text(text = label) },
            leadingIcon = {
                Icon(
                    painter = painterResource(R.drawable.ic_calendar_plan),
                    contentDescription = null,
                    modifier = Modifier.size(AssistChipDefaults.IconSize)
                )
            },
            modifier = Modifier
                .defaultMinSize(minHeight = 48.dp)
                .semantics { contentDescription = dateCd }
        )
    }
}

@Composable
internal fun SchedulePreviewBanner(slot: EntrySlot, resolvedDates: List<LocalDate>, today: LocalDate, locale: Locale) {
    val previewText = when {
        resolvedDates.isEmpty() -> stringResource(R.string.plan_meal_preview_select_days)

        resolvedDates.size == 1 -> {
            val slotCount = pluralStringResource(slot.countPluralsRes(), 1, 1)
            stringResource(
                R.string.plan_meal_preview_single_date,
                slotCount,
                formatPlanShortDate(resolvedDates.first(), today, locale)
            )
        }

        else -> {
            val count = resolvedDates.size
            val slotCount = pluralStringResource(slot.countPluralsRes(), count, count)
            stringResource(
                R.string.plan_meal_preview_date_range,
                slotCount,
                formatPlanShortDate(resolvedDates.first(), today, locale),
                formatPlanShortDate(resolvedDates.last(), today, locale)
            )
        }
    }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.secondaryContainer
    ) {
        Text(
            text = previewText,
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSecondaryContainer,
            modifier = Modifier
                .padding(horizontal = 14.dp, vertical = 12.dp)
                .semantics { liveRegion = LiveRegionMode.Polite }
        )
    }
}

internal fun formatPlanShortDate(date: LocalDate, today: LocalDate, locale: Locale): String =
    DateTimeFormatting.formatMonthDay(date, includeYear = date.year != today.year, locale = locale)

internal fun formatPlanDateWithWeekday(date: LocalDate, today: LocalDate, locale: Locale): String =
    DateTimeFormatting.formatDay(date, includeYear = date.year != today.year, locale = locale)
