package fyi.morsel.ui.editor

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Place
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import fyi.morsel.R
import fyi.morsel.data.EntryLocation
import fyi.morsel.data.EntrySlot
import fyi.morsel.data.Preparation
import fyi.morsel.ui.common.DateTimeFormatting
import fyi.morsel.ui.common.DayHeaderLabel
import fyi.morsel.ui.common.MaxContentWidth
import fyi.morsel.ui.common.labelRes
import fyi.morsel.ui.theme.tabularNumbers
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * Resolves which item's `localId` should currently be expanded for editing so only one item is
 * edited at a time:
 * - On initial hydration, expands a newly appended blank item (e.g., "Add item" from the log card),
 *   otherwise the first item.
 * - When the user adds a new item, immediately switches editing to the newly added item.
 * - When the active item is removed, falls back to the nearest surviving item.
 */
internal fun resolveNextActiveItemLocalId(
    currentActiveId: Int?,
    previousItemIds: List<Int>,
    items: List<EditorItemUiState>
): Int? {
    if (items.isEmpty()) return null
    if (previousItemIds.isEmpty()) {
        val last = items.last()
        return if (items.size > 1 && last.existingItemId == null && last.description.isBlank()) {
            last.localId
        } else {
            items.first().localId
        }
    }
    val previousSet = previousItemIds.toSet()
    val newlyAdded = items.lastOrNull { it.localId !in previousSet }
    if (newlyAdded != null) {
        return newlyAdded.localId
    }
    if (currentActiveId != null && items.any { it.localId == currentActiveId }) {
        return currentActiveId
    }
    val previousIndex = previousItemIds.indexOf(currentActiveId).coerceAtLeast(0)
    return items[previousIndex.coerceAtMost(items.lastIndex)].localId
}

/**
 * Sticky bottom bar with a left-aligned horizontally scrolling row of metadata chips
 * (Preparation, Slot, Time, Location) and a right-aligned Save button on the same row.
 */
@Composable
internal fun EditorBottomActionBar(
    selectedPreparation: Preparation?,
    selectedSlot: EntrySlot?,
    consumedAtLabel: String,
    consumedAtCd: String,
    location: EntryLocation?,
    enabled: Boolean,
    canSave: Boolean,
    onEditPreparation: () -> Unit,
    onEditSlot: () -> Unit,
    onEditTime: () -> Unit,
    onEditLocation: () -> Unit,
    onSave: () -> Unit,
    modifier: Modifier = Modifier
) {
    val preparationLabel = selectedPreparation?.let { stringResource(it.labelRes()) }
        ?: stringResource(R.string.editor_preparation_label)
    val preparationSelected = selectedPreparation != null
    val preparationCd = stringResource(R.string.editor_preparation_picker_cd, preparationLabel)

    val slotLabel = selectedSlot?.let { stringResource(it.labelRes()) }
        ?: stringResource(R.string.editor_slot_chip_unset)
    val slotCd = stringResource(R.string.editor_slot_picker_cd, slotLabel)

    val locationLabel = location?.label ?: stringResource(R.string.editor_location_chip_unset)
    val locationCd = if (location != null) {
        stringResource(R.string.editor_location_picker_cd, location.label)
    } else {
        stringResource(R.string.editor_add_location)
    }

    Surface(
        color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                contentAlignment = Alignment.Center
            ) {
                Row(
                    modifier = Modifier
                        .widthIn(max = MaxContentWidth)
                        .fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        FilterChip(
                            selected = preparationSelected,
                            onClick = onEditPreparation,
                            enabled = enabled,
                            label = {
                                Text(
                                    text = preparationLabel,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            },
                            leadingIcon = {
                                Icon(
                                    painter = painterResource(R.drawable.ic_tune),
                                    contentDescription = null,
                                    modifier = Modifier.size(FilterChipDefaults.IconSize)
                                )
                            },
                            modifier = Modifier
                                .defaultMinSize(minHeight = 48.dp)
                                .semantics { contentDescription = preparationCd }
                        )

                        FilterChip(
                            selected = selectedSlot != null,
                            onClick = onEditSlot,
                            enabled = enabled,
                            label = {
                                Text(
                                    text = slotLabel,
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
                            modifier = Modifier
                                .defaultMinSize(minHeight = 48.dp)
                                .semantics { contentDescription = slotCd }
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

                        FilterChip(
                            selected = location != null,
                            onClick = onEditLocation,
                            enabled = enabled,
                            label = {
                                Text(
                                    text = locationLabel,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            },
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.Filled.Place,
                                    contentDescription = null,
                                    modifier = Modifier.size(FilterChipDefaults.IconSize)
                                )
                            },
                            modifier = Modifier
                                .defaultMinSize(minHeight = 48.dp)
                                .semantics { contentDescription = locationCd }
                        )
                    }

                    FilledTonalButton(
                        onClick = onSave,
                        enabled = canSave,
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 0.dp),
                        modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                    ) {
                        Text(text = stringResource(R.string.action_save))
                    }
                }
            }
        }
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
