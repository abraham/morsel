package fyi.morsel.ui.plan

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import fyi.morsel.R
import fyi.morsel.data.WeekDayDraft
import fyi.morsel.ui.common.DateTimeFormatting
import fyi.morsel.ui.theme.tabularNumbers
import java.time.LocalDate
import java.util.Locale

@Composable
internal fun WeekControlsHeader(
    targetWeekStart: LocalDate,
    targetWeekEnd: LocalDate,
    todayYear: Int,
    sourceWeeksBack: Int?,
    canStepBack: Boolean,
    canStepForward: Boolean,
    hasManualEdits: Boolean,
    locale: Locale,
    onStepWeek: (Int) -> Unit,
    onPickStartDate: () -> Unit,
    onSelectBase: (Int?) -> Unit,
    onResetEdits: () -> Unit,
    modifier: Modifier = Modifier
) {
    var baseMenuExpanded by remember { mutableStateOf(false) }
    val rangeLabel = DateTimeFormatting.formatWeekRange(
        weekStart = targetWeekStart,
        weekEnd = targetWeekEnd,
        currentYear = todayYear,
        locale = locale
    )
    val baseLabel = when (sourceWeeksBack) {
        1 -> stringResource(R.string.plan_next_week_base_last_week)
        2 -> stringResource(R.string.plan_next_week_base_two_weeks_ago)
        else -> stringResource(R.string.plan_next_week_base_blank)
    }

    val startDateCd = stringResource(R.string.plan_next_week_start_date_cd, rangeLabel)

    // Ranges across two years and large fonts leave no room for the base menu next to them.
    FlowRow(
        modifier = modifier.padding(horizontal = 8.dp, vertical = 4.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { onStepWeek(-1) }, enabled = canStepBack) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.KeyboardArrowLeft,
                    contentDescription = stringResource(R.string.plan_next_week_prev_week_cd)
                )
            }
            TextButton(
                onClick = onPickStartDate,
                contentPadding = PaddingValues(horizontal = 4.dp),
                modifier = Modifier
                    .weight(1f, fill = false)
                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                    .semantics { contentDescription = startDateCd }
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_calendar_plan),
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
                Text(
                    text = rangeLabel,
                    style = MaterialTheme.typography.titleSmall.tabularNumbers(),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(start = 6.dp)
                )
            }
            IconButton(onClick = { onStepWeek(1) }, enabled = canStepForward) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                    contentDescription = stringResource(R.string.plan_next_week_next_week_cd)
                )
            }
        }

        Box {
            TextButton(
                onClick = { baseMenuExpanded = true },
                modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
            ) {
                Text(
                    text = stringResource(R.string.plan_next_week_base_chip, baseLabel),
                    style = MaterialTheme.typography.labelLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Icon(
                    imageVector = Icons.Filled.ArrowDropDown,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
            }
            DropdownMenu(
                expanded = baseMenuExpanded,
                onDismissRequest = { baseMenuExpanded = false }
            ) {
                DropdownMenuItem(
                    text = { Text(text = stringResource(R.string.plan_next_week_base_last_week)) },
                    trailingIcon = if (sourceWeeksBack == 1) {
                        { Icon(imageVector = Icons.Filled.Check, contentDescription = null) }
                    } else {
                        null
                    },
                    onClick = {
                        baseMenuExpanded = false
                        onSelectBase(1)
                    }
                )
                DropdownMenuItem(
                    text = { Text(text = stringResource(R.string.plan_next_week_base_two_weeks_ago)) },
                    trailingIcon = if (sourceWeeksBack == 2) {
                        { Icon(imageVector = Icons.Filled.Check, contentDescription = null) }
                    } else {
                        null
                    },
                    onClick = {
                        baseMenuExpanded = false
                        onSelectBase(2)
                    }
                )
                DropdownMenuItem(
                    text = { Text(text = stringResource(R.string.plan_next_week_base_blank)) },
                    trailingIcon = if (sourceWeeksBack == null) {
                        { Icon(imageVector = Icons.Filled.Check, contentDescription = null) }
                    } else {
                        null
                    },
                    onClick = {
                        baseMenuExpanded = false
                        onSelectBase(null)
                    }
                )
                if (hasManualEdits) {
                    HorizontalDivider()
                    DropdownMenuItem(
                        text = { Text(text = stringResource(R.string.plan_next_week_reset_edits)) },
                        onClick = {
                            baseMenuExpanded = false
                            onResetEdits()
                        }
                    )
                }
            }
        }
    }
}

@Composable
internal fun StickyDayJumpStrip(
    days: List<WeekDayDraft>,
    selectedDayIndex: Int,
    locale: Locale,
    onSelectDay: (Int) -> Unit,
    modifier: Modifier = Modifier,
    listState: LazyListState = rememberLazyListState()
) {
    LazyRow(
        state = listState,
        modifier = modifier.padding(bottom = 6.dp),
        contentPadding = PaddingValues(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        itemsIndexed(days, key = { _, day -> "strip_${day.date}" }) { index, day ->
            val isSelected = index == selectedDayIndex
            val shortWeekday = DateTimeFormatting.formatShortWeekday(day.date.dayOfWeek, locale)
            val fullDate = DateTimeFormatting.formatFullDate(day.date, locale)
            val pillCd = pluralStringResource(
                R.plurals.plan_next_week_day_strip_cd,
                day.populatedSlotCount,
                fullDate,
                day.populatedSlotCount
            )
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = when {
                    isSelected -> MaterialTheme.colorScheme.secondaryContainer
                    day.isEditable -> MaterialTheme.colorScheme.surfaceContainerLow
                    else -> MaterialTheme.colorScheme.surfaceContainerLowest
                },
                border = if (isSelected) {
                    BorderStroke(1.dp, MaterialTheme.colorScheme.primary)
                } else {
                    null
                },
                modifier = Modifier
                    .defaultMinSize(minWidth = 52.dp, minHeight = 56.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .clickable(role = Role.Button, onClick = { onSelectDay(index) })
                    .semantics(mergeDescendants = true) {
                        contentDescription = pillCd
                        selected = isSelected
                    }
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Text(
                        text = shortWeekday,
                        style = MaterialTheme.typography.labelSmall,
                        color = if (isSelected) {
                            MaterialTheme.colorScheme.onSecondaryContainer
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        }
                    )
                    Text(
                        text = day.date.dayOfMonth.toString(),
                        style = MaterialTheme.typography.titleSmall.tabularNumbers(),
                        color = if (isSelected) {
                            MaterialTheme.colorScheme.onSecondaryContainer
                        } else if (day.isEditable) {
                            MaterialTheme.colorScheme.onSurface
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
                        }
                    )
                    Text(
                        text = if (day.populatedSlotCount > 0) day.populatedSlotCount.toString() else "·",
                        style = MaterialTheme.typography.labelSmall.tabularNumbers(),
                        color = if (day.populatedSlotCount > 0) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.outlineVariant
                        }
                    )
                }
            }
        }
    }
}

@Composable
internal fun SwapModeBanner(sourceLabel: String, onCancel: () -> Unit, modifier: Modifier = Modifier) {
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.tertiaryContainer,
        modifier = modifier
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 14.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = stringResource(R.string.plan_next_week_swap_banner, sourceLabel),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onTertiaryContainer,
                modifier = Modifier
                    .weight(1f)
                    .semantics { liveRegion = LiveRegionMode.Polite }
            )
            TextButton(
                onClick = onCancel,
                modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
            ) {
                Text(
                    text = stringResource(R.string.action_cancel),
                    color = MaterialTheme.colorScheme.onTertiaryContainer
                )
            }
        }
    }
}
