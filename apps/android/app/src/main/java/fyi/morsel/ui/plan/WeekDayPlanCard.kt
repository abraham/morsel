package fyi.morsel.ui.plan

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Refresh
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
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import fyi.morsel.R
import fyi.morsel.data.EntrySlot
import fyi.morsel.data.ItemType
import fyi.morsel.data.WeekDayDraft
import fyi.morsel.data.WeekSlotDraft
import fyi.morsel.data.WeekSlotSeedSource
import fyi.morsel.data.balance.DayBalanceSummary
import fyi.morsel.data.balance.PlateCategory
import fyi.morsel.data.balance.SlotBalanceStatus
import fyi.morsel.data.balance.SlotBalanceSummary
import fyi.morsel.ui.balance.DayBalanceStrip
import fyi.morsel.ui.balance.HighlightedFoodText
import fyi.morsel.ui.balance.MiniPlateIndicator
import fyi.morsel.ui.common.DateTimeFormatting
import fyi.morsel.ui.common.MorselCard
import fyi.morsel.ui.common.labelRes
import java.time.LocalDate
import java.util.Locale

private val MAIN_ENTRY_SLOTS = listOf(EntrySlot.BREAKFAST, EntrySlot.LUNCH, EntrySlot.DINNER)
private val SNACK_ENTRY_SLOTS = listOf(EntrySlot.MORNING_SNACK, EntrySlot.AFTERNOON_SNACK)

@Composable
internal fun WeekDayPlanCard(
    day: WeekDayDraft,
    today: LocalDate,
    locale: Locale,
    swapOrigin: WeekSlotKey?,
    dayBalance: DayBalanceSummary?,
    slotBalances: Map<WeekSlotKey, SlotBalanceSummary>,
    onTapSlot: (EntrySlot) -> Unit,
    onStartSwap: (EntrySlot) -> Unit,
    onClearSlot: (EntrySlot) -> Unit,
    modifier: Modifier = Modifier
) {
    val dayTitle = "${DateTimeFormatting.formatFullWeekday(day.date.dayOfWeek, locale)}, " +
        DateTimeFormatting.formatMonthDay(day.date, includeYear = day.date.year != today.year, locale = locale)
    val populatedSnacks = SNACK_ENTRY_SLOTS.filter { slot ->
        day.slots[slot]?.isEmpty == false
    }
    val visibleSlots = MAIN_ENTRY_SLOTS + populatedSnacks
    val availableSnacksToAdd = SNACK_ENTRY_SLOTS.filter { it !in populatedSnacks }
    var snackMenuExpanded by remember { mutableStateOf(false) }

    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = dayTitle,
                style = MaterialTheme.typography.titleSmall,
                color = if (day.isEditable) {
                    MaterialTheme.colorScheme.onSurface
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
                modifier = Modifier.semantics { heading() }
            )
            if (!day.isEditable) {
                Text(
                    text = stringResource(R.string.plan_next_week_past_day_label),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        if (day.isEditable && dayBalance != null) {
            DayBalanceStrip(summary = dayBalance, onClick = null)
        }

        if (day.isEditable) {
            MorselCard(
                contentPadding = PaddingValues(vertical = 4.dp),
                verticalSpacing = 0.dp
            ) {
                visibleSlots.forEachIndexed { idx, slot ->
                    if (idx > 0) {
                        HorizontalDivider(
                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f),
                            modifier = Modifier.padding(horizontal = 16.dp)
                        )
                    }
                    val slotDraft = day.slots[slot] ?: WeekSlotDraft(day.date, slot)
                    val slotKey = WeekSlotKey(day.date, slot)
                    val isSwapSource = swapOrigin == slotKey
                    WeekSlotRow(
                        slotDraft = slotDraft,
                        slotBalance = slotBalances[slotKey],
                        isSwapMode = swapOrigin != null,
                        isSwapSource = isSwapSource,
                        onTap = { onTapSlot(slot) },
                        onSwap = { onStartSwap(slot) },
                        onClear = { onClearSlot(slot) }
                    )
                }

                if (availableSnacksToAdd.isNotEmpty() && swapOrigin == null) {
                    HorizontalDivider(
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f),
                        modifier = Modifier.padding(horizontal = 16.dp)
                    )
                    Box(modifier = Modifier.padding(horizontal = 8.dp)) {
                        TextButton(
                            onClick = {
                                if (availableSnacksToAdd.size == 1) {
                                    onTapSlot(availableSnacksToAdd.single())
                                } else {
                                    snackMenuExpanded = true
                                }
                            },
                            modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Add,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(text = stringResource(R.string.plan_next_week_add_snack))
                        }
                        DropdownMenu(
                            expanded = snackMenuExpanded,
                            onDismissRequest = { snackMenuExpanded = false }
                        ) {
                            availableSnacksToAdd.forEach { snackSlot ->
                                DropdownMenuItem(
                                    text = { Text(text = stringResource(snackSlot.labelRes())) },
                                    onClick = {
                                        snackMenuExpanded = false
                                        onTapSlot(snackSlot)
                                    }
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun WeekSlotRow(
    slotDraft: WeekSlotDraft,
    slotBalance: SlotBalanceSummary?,
    isSwapMode: Boolean,
    isSwapSource: Boolean,
    onTap: () -> Unit,
    onSwap: () -> Unit,
    onClear: () -> Unit
) {
    val slotLabel = stringResource(slotDraft.slot.labelRes())
    val provenanceLabel = when (slotDraft.source) {
        WeekSlotSeedSource.EXISTING_TARGET_PLAN -> stringResource(R.string.plan_next_week_source_existing)

        WeekSlotSeedSource.PREVIOUS_WEEK_LOGGED,
        WeekSlotSeedSource.PREVIOUS_WEEK_PLANNED,
        WeekSlotSeedSource.PREVIOUS_WEEK_INFERRED -> stringResource(R.string.plan_next_week_source_last_week)

        WeekSlotSeedSource.USER_EDITED,
        WeekSlotSeedSource.EMPTY -> null
    }
    val swapCd = stringResource(R.string.plan_next_week_swap_slot_cd, slotLabel)
    val clearCd = stringResource(R.string.plan_next_week_clear_slot_cd, slotLabel)

    val rowBackground = if (isSwapSource) {
        MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.45f)
    } else {
        MaterialTheme.colorScheme.surfaceContainerLow
    }

    Surface(color = rowBackground) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = 56.dp)
                .clickable(role = Role.Button, onClick = onTap)
                .padding(start = 16.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = slotLabel,
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (slotBalance != null &&
                        slotBalance.status != SlotBalanceStatus.SNACK_OR_DRINK &&
                        slotBalance.status != SlotBalanceStatus.UNCLASSIFIED
                    ) {
                        MiniPlateIndicator(
                            coveredSections = slotBalance.coveredSections,
                            hasVegetables = PlateCategory.VEGETABLES in slotBalance.coveredCategories,
                            hasFruits = PlateCategory.FRUITS in slotBalance.coveredCategories,
                            size = 16.dp,
                            includeSemantics = false
                        )
                    }
                    if (provenanceLabel != null) {
                        Text(
                            text = "· $provenanceLabel",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                if (slotDraft.isEmpty) {
                    val emptyLabelRes = if (isSwapMode) {
                        R.string.plan_next_week_tap_to_swap_here
                    } else {
                        R.string.plan_next_week_slot_empty
                    }
                    Text(
                        text = stringResource(emptyLabelRes),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f)
                    )
                } else {
                    slotDraft.items.forEachIndexed { idx, item ->
                        val parsedItem = slotBalance?.parsedItems?.getOrNull(idx)
                        Row(
                            verticalAlignment = Alignment.Top,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            if (item.type == ItemType.DRINK) {
                                Icon(
                                    painter = painterResource(R.drawable.ic_drink),
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.tertiary,
                                    modifier = Modifier
                                        .padding(top = 3.dp)
                                        .size(14.dp)
                                )
                            }
                            HighlightedFoodText(
                                description = item.description,
                                parsedItem = parsedItem,
                                style = MaterialTheme.typography.bodyLarge,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }

            if (!isSwapMode && !slotDraft.isEmpty) {
                IconButton(onClick = onSwap) {
                    Icon(
                        imageVector = Icons.Filled.Refresh,
                        contentDescription = swapCd,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(20.dp)
                    )
                }
                IconButton(onClick = onClear) {
                    Icon(
                        imageVector = Icons.Filled.Close,
                        contentDescription = clearCd,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(20.dp)
                    )
                }
            } else {
                Spacer(modifier = Modifier.width(12.dp))
            }
        }
    }
}
