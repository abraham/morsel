package fyi.morsel.ui.editor

import android.text.format.DateFormat
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlexBox
import androidx.compose.foundation.layout.FlexWrap
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DatePicker
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import fyi.morsel.R
import fyi.morsel.data.EntrySlot
import fyi.morsel.data.Preparation
import fyi.morsel.ui.common.DateTimeFormatting
import fyi.morsel.ui.common.labelRes
import java.time.Instant
import java.time.ZoneId

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun EditorPreparationSheet(
    items: List<EditorItemUiState>,
    onSelectPreparation: (itemIndex: Int, preparation: Preparation?) -> Unit,
    onDismiss: () -> Unit
) {
    val sheetState = rememberBottomSheetState(
        SheetValue.Hidden,
        setOf(SheetValue.Hidden, SheetValue.Expanded)
    )

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = stringResource(R.string.editor_preparation_label),
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.semantics { heading() }
            )

            if (items.size <= 1) {
                val current = items.firstOrNull()?.preparation
                Preparation.entries.forEach { preparation ->
                    SheetOptionRow(
                        label = stringResource(preparation.labelRes()),
                        selected = current == preparation,
                        onClick = {
                            onSelectPreparation(0, preparation)
                            onDismiss()
                        }
                    )
                }
                if (current != null) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    SheetOptionRow(
                        label = stringResource(R.string.editor_preparation_clear),
                        selected = false,
                        onClick = {
                            onSelectPreparation(0, null)
                            onDismiss()
                        }
                    )
                }
            } else {
                items.forEachIndexed { index, item ->
                    val headingText = item.description.trim().takeIf { it.isNotEmpty() }?.let { desc ->
                        "${stringResource(R.string.editor_item_header, index + 1)} · $desc"
                    } ?: stringResource(R.string.editor_item_header, index + 1)

                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = headingText,
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        FlexBox(
                            config = {
                                wrap(FlexWrap.Wrap)
                                rowGap(4.dp)
                                columnGap(8.dp)
                            }
                        ) {
                            Preparation.entries.forEach { preparation ->
                                val selected = item.preparation == preparation
                                FilterChip(
                                    selected = selected,
                                    onClick = {
                                        onSelectPreparation(index, if (selected) null else preparation)
                                    },
                                    label = { Text(text = stringResource(preparation.labelRes())) },
                                    modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                                )
                            }
                        }
                    }
                    if (index < items.lastIndex) {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End
                ) {
                    FilledTonalButton(
                        onClick = onDismiss,
                        modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                    ) {
                        Text(text = stringResource(R.string.editor_sheet_done))
                    }
                }
            }

            Spacer(modifier = Modifier.height(12.dp))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun EditorSlotSheet(selectedSlot: EntrySlot?, onSelectSlot: (EntrySlot?) -> Unit, onDismiss: () -> Unit) {
    val sheetState = rememberBottomSheetState(
        SheetValue.Hidden,
        setOf(SheetValue.Hidden, SheetValue.Expanded)
    )

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Text(
                text = stringResource(R.string.editor_slot_chip_unset),
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier
                    .padding(bottom = 4.dp)
                    .semantics { heading() }
            )

            EntrySlot.entries.forEach { slot ->
                SheetOptionRow(
                    label = stringResource(slot.labelRes()),
                    selected = selectedSlot == slot,
                    onClick = {
                        onSelectSlot(slot)
                        onDismiss()
                    }
                )
            }

            if (selectedSlot != null) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                SheetOptionRow(
                    label = stringResource(R.string.editor_slot_clear),
                    selected = false,
                    onClick = {
                        onSelectSlot(null)
                        onDismiss()
                    }
                )
            }

            Spacer(modifier = Modifier.height(12.dp))
        }
    }
}

private enum class DateTimeSheetTab {
    TIME,
    DATE
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun EditorDateTimeSheet(
    consumedAt: Instant,
    zoneId: ZoneId,
    onConfirm: (Instant) -> Unit,
    onDismiss: () -> Unit
) {
    val sheetState = rememberBottomSheetState(
        SheetValue.Hidden,
        setOf(SheetValue.Hidden, SheetValue.Expanded)
    )
    var activeTab by rememberSaveable { mutableStateOf(DateTimeSheetTab.TIME) }
    val currentZoned = consumedAt.atZone(zoneId)
    val initialUtcMillis = DateTimeFormatting.toDatePickerUtcMillis(consumedAt, zoneId)
    val datePickerState = rememberDatePickerState(initialSelectedDateMillis = initialUtcMillis)
    val context = LocalContext.current
    val timePickerState = rememberTimePickerState(
        initialHour = currentZoned.hour,
        initialMinute = currentZoned.minute,
        is24Hour = DateFormat.is24HourFormat(context)
    )

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = stringResource(R.string.editor_date_time_sheet_title),
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.semantics { heading() }
            )

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(
                    selected = activeTab == DateTimeSheetTab.TIME,
                    onClick = { activeTab = DateTimeSheetTab.TIME },
                    label = { Text(text = stringResource(R.string.editor_time_tab_label)) },
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                )
                FilterChip(
                    selected = activeTab == DateTimeSheetTab.DATE,
                    onClick = { activeTab = DateTimeSheetTab.DATE },
                    label = { Text(text = stringResource(R.string.editor_date_tab_label)) },
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                )
            }

            when (activeTab) {
                DateTimeSheetTab.TIME -> {
                    Box(
                        modifier = Modifier.fillMaxWidth(),
                        contentAlignment = Alignment.Center
                    ) {
                        TimePicker(state = timePickerState)
                    }
                }

                DateTimeSheetTab.DATE -> {
                    DatePicker(
                        state = datePickerState,
                        title = null,
                        headline = null,
                        showModeToggle = false
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically
            ) {
                TextButton(
                    onClick = onDismiss,
                    modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                ) {
                    Text(text = stringResource(R.string.action_cancel))
                }
                Spacer(modifier = Modifier.width(8.dp))
                FilledTonalButton(
                    onClick = {
                        val pickedDateMillis = datePickerState.selectedDateMillis ?: initialUtcMillis
                        val updated = DateTimeFormatting.combinePickedDateAndTime(
                            utcDateMillis = pickedDateMillis,
                            hour = timePickerState.hour,
                            minute = timePickerState.minute,
                            zoneId = zoneId
                        )
                        onConfirm(updated)
                    },
                    modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                ) {
                    Text(text = stringResource(R.string.action_confirm))
                }
            }

            Spacer(modifier = Modifier.height(12.dp))
        }
    }
}

@Composable
private fun SheetOptionRow(label: String, selected: Boolean, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 48.dp)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 4.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyLarge,
            color = if (selected) {
                MaterialTheme.colorScheme.primary
            } else {
                MaterialTheme.colorScheme.onSurface
            },
            modifier = Modifier.weight(1f)
        )
        if (selected) {
            Icon(
                imageVector = Icons.Filled.Check,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary
            )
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
