package fyi.morsel.ui.log

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlexAlignItems
import androidx.compose.foundation.layout.FlexBox
import androidx.compose.foundation.layout.FlexWrap
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import fyi.morsel.R
import fyi.morsel.data.EntrySlot
import fyi.morsel.data.ItemType
import fyi.morsel.data.PlannedEntry
import fyi.morsel.data.PlannedEntryItem
import fyi.morsel.data.PlannedEntryStatus
import fyi.morsel.data.balance.PlateCategory
import fyi.morsel.data.balance.SlotBalanceStatus
import fyi.morsel.data.balance.SlotBalanceSummary
import fyi.morsel.ui.balance.HighlightedFoodText
import fyi.morsel.ui.balance.MiniPlateIndicator
import fyi.morsel.ui.balance.SlotBalanceHintRow
import fyi.morsel.ui.common.DateTimeFormatting
import fyi.morsel.ui.common.labelRes
import fyi.morsel.ui.theme.MorselPreviewLightDark
import fyi.morsel.ui.theme.tabularNumbers
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.util.Locale

@Composable
internal fun PlannedDayEntryCard(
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
    modifier: Modifier = Modifier,
    slotBalance: SlotBalanceSummary? = null,
    onInspectBalance: (() -> Unit)? = null
) {
    val slotLabel = stringResource(plan.slot.labelRes())
    val formattedTime = DateTimeFormatting.formatLocalTime(plan.effectiveTime, is24Hour = is24Hour, locale = locale)
    val itemsSummary = plan.items.joinToString(separator = ", ") { it.description }
    val cardCd = stringResource(R.string.calendar_planned_card_cd, slotLabel, formattedTime, itemsSummary)
    val logActionLabel = stringResource(R.string.calendar_planned_action_log)
    val logShortLabel = stringResource(R.string.calendar_planned_action_log_short)
    val logWithPhotoLabel = stringResource(R.string.calendar_planned_action_log_with_photo)
    val editLabel = stringResource(R.string.calendar_planned_action_edit)
    val skipLabel = stringResource(R.string.calendar_planned_action_skip)
    val deleteLabel = stringResource(R.string.calendar_planned_action_delete)
    val logButtonCd = stringResource(R.string.calendar_planned_action_log_cd, slotLabel)

    val cardContent: @Composable () -> Unit = {
        val borderColor = MaterialTheme.colorScheme.outlineVariant
        Surface(
            shape = MaterialTheme.shapes.large,
            color = MaterialTheme.colorScheme.surfaceContainer,
            modifier = Modifier
                .fillMaxWidth()
                .dashedRoundedBorder(color = borderColor, cornerRadius = 20.dp, strokeWidth = 1.dp)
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
                    .padding(
                        start = 16.dp,
                        end = 16.dp,
                        top = 14.dp,
                        bottom = if (isFuture) 14.dp else 10.dp
                    ),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Surface(
                        shape = MaterialTheme.shapes.extraSmall,
                        color = MaterialTheme.colorScheme.secondaryContainer
                    ) {
                        Text(
                            text = stringResource(R.string.calendar_planned_badge),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                        )
                    }
                    Text(
                        text = slotLabel,
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    if (slotBalance != null &&
                        slotBalance.status != SlotBalanceStatus.SNACK_OR_DRINK &&
                        slotBalance.status != SlotBalanceStatus.UNCLASSIFIED
                    ) {
                        MiniPlateIndicator(
                            coveredSections = slotBalance.coveredSections,
                            hasVegetables = PlateCategory.VEGETABLES in slotBalance.coveredCategories,
                            hasFruits = PlateCategory.FRUITS in slotBalance.coveredCategories,
                            size = 18.dp,
                            includeSemantics = false
                        )
                    }
                    Text(
                        text = formattedTime,
                        style = MaterialTheme.typography.labelMedium.tabularNumbers(),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        softWrap = false
                    )
                }

                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    val parsedByItemId = slotBalance?.parsedItems?.associateBy { it.itemId }.orEmpty()
                    plan.items.forEachIndexed { idx, item ->
                        val parsedItem = parsedByItemId[item.id] ?: slotBalance?.parsedItems?.getOrNull(idx)
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.Top
                        ) {
                            ItemTypeBadge(
                                itemType = item.type,
                                badgeSize = 24.dp,
                                iconSize = 14.dp,
                                modifier = Modifier.padding(top = 1.dp)
                            )
                            HighlightedFoodText(
                                description = item.description,
                                parsedItem = parsedItem,
                                style = MaterialTheme.typography.bodyLarge,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 3,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                    if (slotBalance != null) {
                        SlotBalanceHintRow(summary = slotBalance, onClick = onInspectBalance)
                    }
                }

                if (!isFuture) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
                    FlexBox(
                        modifier = Modifier.fillMaxWidth(),
                        config = {
                            wrap(FlexWrap.Wrap)
                            alignItems(FlexAlignItems.Center)
                            rowGap(4.dp)
                            columnGap(8.dp)
                        }
                    ) {
                        FilledTonalButton(
                            onClick = onLogNow,
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 0.dp),
                            modifier = Modifier
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .semantics { contentDescription = logButtonCd }
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Check,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(text = logShortLabel, style = MaterialTheme.typography.labelLarge)
                        }
                        OutlinedButton(
                            onClick = onLogWithPhoto,
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
                            modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        ) {
                            Icon(
                                painter = painterResource(R.drawable.ic_camera),
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(text = logWithPhotoLabel, style = MaterialTheme.typography.labelLarge)
                        }
                        TextButton(
                            onClick = onSkip,
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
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
            modifier = modifier.clip(MaterialTheme.shapes.large),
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

internal fun Modifier.dashedRoundedBorder(color: Color, cornerRadius: Dp, strokeWidth: Dp): Modifier = drawWithContent {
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

@MorselPreviewLightDark
@Composable
private fun PlannedDayEntryCardPreview() {
    val now = Instant.parse("2026-11-22T14:15:00Z")
    val plannedLunch = PlannedEntry(
        id = 4L,
        uuid = "plan-4",
        plannedDate = LocalDate.of(2026, 11, 22),
        slot = EntrySlot.LUNCH,
        plannedTime = LocalTime.of(12, 30),
        status = PlannedEntryStatus.PLANNED,
        createdAt = now,
        updatedAt = now,
        items = listOf(
            PlannedEntryItem(
                id = 40L,
                plannedEntryId = 4L,
                position = 0,
                type = ItemType.FOOD,
                description = "Chicken grain bowl"
            ),
            PlannedEntryItem(
                id = 41L,
                plannedEntryId = 4L,
                position = 1,
                type = ItemType.DRINK,
                description = "Sparkling lime water"
            )
        )
    )

    Surface(color = MaterialTheme.colorScheme.surface) {
        Box(modifier = Modifier.padding(16.dp)) {
            PlannedDayEntryCard(
                plan = plannedLunch,
                isFuture = false,
                is24Hour = false,
                locale = Locale.US,
                swipeEnabled = false,
                onLogNow = {},
                onLogWithPhoto = {},
                onOpenActions = {},
                onEdit = {},
                onSkip = {},
                onDelete = {}
            )
        }
    }
}
