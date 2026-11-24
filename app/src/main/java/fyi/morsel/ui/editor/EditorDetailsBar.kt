package fyi.morsel.ui.editor

import android.text.format.DateFormat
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Place
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import fyi.morsel.R
import fyi.morsel.data.EntryLocation
import fyi.morsel.data.EntrySlot
import fyi.morsel.ui.common.DateTimeFormatting
import fyi.morsel.ui.common.DayHeaderLabel
import fyi.morsel.ui.common.MorselCard
import fyi.morsel.ui.common.labelRes
import fyi.morsel.ui.theme.tabularNumbers
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * Compact entry-level details bar combining a tucked-away Meal Slot picker chip, a compact Time
 * chip, and a clean single-row Location control inside one low-chrome surface.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun EditorEntryDetailsBar(
    selectedSlot: EntrySlot?,
    consumedAtLabel: String,
    consumedAtCd: String,
    location: EntryLocation?,
    enabled: Boolean,
    onSelectSlot: (EntrySlot?) -> Unit,
    onEditTime: () -> Unit,
    onEditLocation: () -> Unit,
    onRemoveLocation: () -> Unit,
    modifier: Modifier = Modifier
) {
    val dividerColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f)
    val changeLocationLabel = stringResource(R.string.editor_change_location)

    MorselCard(
        modifier = modifier,
        contentPadding = PaddingValues(top = 8.dp, bottom = 4.dp),
        verticalSpacing = 0.dp
    ) {
        FlowRow(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            CompactMealSlotChip(
                selectedSlot = selectedSlot,
                enabled = enabled,
                onSelectSlot = onSelectSlot
            )

            AssistChip(
                onClick = onEditTime,
                enabled = enabled,
                label = {
                    Text(
                        text = consumedAtLabel,
                        style = MaterialTheme.typography.labelLarge.tabularNumbers(),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                },
                leadingIcon = {
                    Icon(
                        painter = painterResource(R.drawable.ic_schedule),
                        contentDescription = null,
                        modifier = Modifier.size(AssistChipDefaults.IconSize)
                    )
                },
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .semantics { contentDescription = consumedAtCd }
            )
        }

        HorizontalDivider(
            color = dividerColor,
            modifier = Modifier.padding(start = 12.dp, end = 12.dp, top = 4.dp)
        )

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = 52.dp)
                .clickable(
                    enabled = enabled,
                    onClickLabel = if (location != null) changeLocationLabel else null,
                    onClick = onEditLocation
                )
                .padding(
                    start = 16.dp,
                    top = 6.dp,
                    bottom = 6.dp,
                    end = if (location != null) 4.dp else 16.dp
                )
        ) {
            Icon(
                imageVector = Icons.Filled.Place,
                contentDescription = null,
                tint = if (location != null) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
                modifier = Modifier.size(20.dp)
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                if (location == null) {
                    Text(
                        text = stringResource(R.string.editor_add_location),
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    Text(
                        text = location.label,
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    location.address?.let { address ->
                        Text(
                            text = address,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
            if (location == null) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                IconButton(onClick = onRemoveLocation, enabled = enabled) {
                    Icon(
                        imageVector = Icons.Filled.Close,
                        contentDescription = stringResource(R.string.editor_remove_location_cd)
                    )
                }
            }
        }
    }
}

@Composable
private fun CompactMealSlotChip(selectedSlot: EntrySlot?, enabled: Boolean, onSelectSlot: (EntrySlot?) -> Unit) {
    var menuExpanded by remember { mutableStateOf(false) }
    val chipLabel = selectedSlot?.let { stringResource(it.labelRes()) }
        ?: stringResource(R.string.editor_slot_chip_unset)
    val pickerCd = stringResource(R.string.editor_slot_picker_cd, chipLabel)

    Box {
        FilterChip(
            selected = selectedSlot != null,
            onClick = { menuExpanded = true },
            enabled = enabled,
            label = {
                Text(
                    text = chipLabel,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            },
            leadingIcon = {
                Icon(
                    painter = painterResource(R.drawable.ic_food),
                    contentDescription = null,
                    modifier = Modifier.size(FilterChipDefaults.IconSize)
                )
            },
            trailingIcon = {
                Icon(
                    imageVector = Icons.Filled.ArrowDropDown,
                    contentDescription = null,
                    modifier = Modifier.size(FilterChipDefaults.IconSize)
                )
            },
            modifier = Modifier
                .defaultMinSize(minHeight = 48.dp)
                .semantics { contentDescription = pickerCd }
        )

        DropdownMenu(
            expanded = menuExpanded,
            onDismissRequest = { menuExpanded = false }
        ) {
            EntrySlot.entries.forEach { slot ->
                DropdownMenuItem(
                    text = { Text(text = stringResource(slot.labelRes())) },
                    trailingIcon = if (selectedSlot == slot) {
                        { Icon(imageVector = Icons.Filled.Check, contentDescription = null) }
                    } else {
                        null
                    },
                    onClick = {
                        menuExpanded = false
                        onSelectSlot(slot)
                    }
                )
            }
            if (selectedSlot != null) {
                HorizontalDivider()
                DropdownMenuItem(
                    text = { Text(text = stringResource(R.string.editor_slot_clear)) },
                    onClick = {
                        menuExpanded = false
                        onSelectSlot(null)
                    }
                )
            }
        }
    }
}

@Composable
internal fun EditorPlannedBanner(
    banner: PlannedEntryBannerUiState,
    enabled: Boolean,
    onLogNow: () -> Unit,
    modifier: Modifier = Modifier
) {
    val slotLabel = stringResource(banner.slot.labelRes())
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.secondaryContainer,
        modifier = modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 12.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_calendar_plan),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSecondaryContainer,
                modifier = Modifier.size(18.dp)
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = stringResource(R.string.planned_banner_title, slotLabel),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = banner.itemSummaries.joinToString(separator = " · "),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
            TextButton(
                onClick = onLogNow,
                enabled = enabled,
                modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
            ) {
                Text(
                    text = stringResource(R.string.planned_banner_log_now),
                    color = MaterialTheme.colorScheme.onSecondaryContainer
                )
            }
        }
    }
}

@Composable
internal fun EditorDiscardDialog(onDiscard: () -> Unit, onKeepEditing: () -> Unit) {
    AlertDialog(
        onDismissRequest = onKeepEditing,
        title = { Text(text = stringResource(R.string.editor_discard_title)) },
        text = { Text(text = stringResource(R.string.editor_discard_message)) },
        confirmButton = {
            TextButton(onClick = onDiscard) {
                Text(text = stringResource(R.string.action_discard))
            }
        },
        dismissButton = {
            TextButton(onClick = onKeepEditing) {
                Text(text = stringResource(R.string.action_keep_editing))
            }
        }
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun EditorDateTimePickers(
    consumedAt: Instant,
    zoneId: ZoneId,
    showDatePicker: Boolean,
    pickedUtcDateMillis: Long?,
    onDatePicked: (Long?) -> Unit,
    onDismissDatePicker: () -> Unit,
    onTimeConfirmed: (Instant) -> Unit,
    onDismissTimePicker: () -> Unit
) {
    if (showDatePicker) {
        val datePickerState = rememberDatePickerState(
            initialSelectedDateMillis = DateTimeFormatting.toDatePickerUtcMillis(consumedAt, zoneId)
        )
        DatePickerDialog(
            onDismissRequest = onDismissDatePicker,
            confirmButton = {
                TextButton(
                    onClick = { onDatePicked(datePickerState.selectedDateMillis) },
                    enabled = datePickerState.selectedDateMillis != null
                ) {
                    Text(text = stringResource(R.string.action_next))
                }
            },
            dismissButton = {
                TextButton(onClick = onDismissDatePicker) {
                    Text(text = stringResource(R.string.action_cancel))
                }
            }
        ) {
            DatePicker(state = datePickerState)
        }
    }

    if (pickedUtcDateMillis != null) {
        val currentZoned = consumedAt.atZone(zoneId)
        val context = LocalContext.current
        val timePickerState = rememberTimePickerState(
            initialHour = currentZoned.hour,
            initialMinute = currentZoned.minute,
            is24Hour = DateFormat.is24HourFormat(context)
        )
        AlertDialog(
            onDismissRequest = onDismissTimePicker,
            title = { Text(text = stringResource(R.string.editor_time_picker_title)) },
            text = { TimePicker(state = timePickerState) },
            confirmButton = {
                TextButton(
                    onClick = {
                        val updated = DateTimeFormatting.combinePickedDateAndTime(
                            utcDateMillis = pickedUtcDateMillis,
                            hour = timePickerState.hour,
                            minute = timePickerState.minute,
                            zoneId = zoneId
                        )
                        onTimeConfirmed(updated)
                    }
                ) {
                    Text(text = stringResource(R.string.action_confirm))
                }
            },
            dismissButton = {
                TextButton(onClick = onDismissTimePicker) {
                    Text(text = stringResource(R.string.action_cancel))
                }
            }
        )
    }
}

@Composable
internal fun formatConsumedAtChipLabel(instant: Instant, today: LocalDate, zoneId: ZoneId): String {
    val localDate = instant.atZone(zoneId).toLocalDate()
    val dayText = when (val header = DateTimeFormatting.dayHeader(date = localDate, today = today)) {
        DayHeaderLabel.Today -> stringResource(R.string.day_today)
        DayHeaderLabel.Yesterday -> stringResource(R.string.day_yesterday)
        is DayHeaderLabel.Date -> DateTimeFormatting.formatDay(header.date, header.includeYear)
    }
    val timeText = DateTimeFormatting.formatShortTime(instant, zoneId)
    return stringResource(R.string.date_time_joined, dayText, timeText)
}
