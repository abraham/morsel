package fyi.morsel.ui.balance

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Info
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberBottomSheetState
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
import androidx.compose.ui.unit.dp
import fyi.morsel.R
import fyi.morsel.data.balance.ParseSource
import fyi.morsel.data.balance.ParsedFoodSpan
import fyi.morsel.data.balance.ParsedItemBalance
import fyi.morsel.data.balance.PlateCategory
import fyi.morsel.data.balance.SlotBalanceStatus
import fyi.morsel.data.balance.SlotBalanceSummary
import fyi.morsel.ui.common.labelRes
import fyi.morsel.ui.theme.LocalMorselPlateColors
import fyi.morsel.ui.theme.MorselPlateColors

private data class EditingSpanTarget(
    val item: ParsedItemBalance,
    val startIndex: Int,
    val endIndex: Int,
    val phrase: String,
    val initialCategories: List<PlateCategory>
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SlotBalanceBottomSheet(
    title: String,
    summary: SlotBalanceSummary,
    canAnalyzeWithGemma: Boolean,
    isAnalyzingWithGemma: Boolean,
    gemmaError: Boolean,
    onApplySpanOverride: (
        item: ParsedItemBalance,
        startIndex: Int,
        endIndex: Int,
        phrase: String,
        categories: List<PlateCategory>,
        rememberForPhrase: Boolean
    ) -> Unit,
    onResetItemOverride: (itemId: Long) -> Unit,
    onAnalyzeWithGemma: () -> Unit,
    onCancelGemmaAnalysis: () -> Unit,
    onOpenAbout: () -> Unit,
    onDismiss: () -> Unit
) {
    val sheetState = rememberBottomSheetState(
        SheetValue.Hidden,
        setOf(SheetValue.Hidden, SheetValue.Expanded)
    )
    var editingTarget by remember(summary) { mutableStateOf<EditingSpanTarget?>(null) }
    val plateColors = LocalMorselPlateColors.current
    val hint = formatSlotBalanceHint(summary)

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier
                        .weight(1f)
                        .semantics { heading() }
                )
                IconButton(
                    onClick = onOpenAbout,
                    modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                ) {
                    Icon(
                        imageVector = Icons.Filled.Info,
                        contentDescription = stringResource(R.string.meal_balance_info_cd),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (summary.status != SlotBalanceStatus.SNACK_OR_DRINK) {
                    MiniPlateIndicator(
                        coveredSections = summary.coveredSections,
                        hasVegetables = PlateCategory.VEGETABLES in summary.coveredCategories,
                        hasFruits = PlateCategory.FRUITS in summary.coveredCategories,
                        size = 24.dp
                    )
                }
                Text(
                    text = hint ?: stringResource(R.string.meal_balance_live_preview_title),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

            Text(
                text = stringResource(R.string.meal_balance_sheet_parsed_items_heading),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.semantics { heading() }
            )

            summary.parsedItems.forEach { item ->
                val hasUserOverride = item.spans.any { it.source == ParseSource.USER_OVERRIDE }
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    item.spans.forEach { span ->
                        SpanRow(
                            span = span,
                            plateColors = plateColors,
                            onEdit = {
                                editingTarget = EditingSpanTarget(
                                    item = item,
                                    startIndex = span.startIndex,
                                    endIndex = span.endIndex,
                                    phrase = span.text,
                                    initialCategories = span.categories
                                )
                            }
                        )
                    }

                    item.unclassifiedClauses.forEach { clause ->
                        val startIdx = item.description.indexOf(clause).coerceAtLeast(0)
                        val endIdx = (startIdx + clause.length).coerceAtMost(item.description.length)
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = stringResource(R.string.meal_balance_sheet_unclassified_label, clause),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.weight(1f)
                            )
                            TextButton(
                                onClick = {
                                    editingTarget = EditingSpanTarget(
                                        item = item,
                                        startIndex = startIdx,
                                        endIndex = endIdx,
                                        phrase = clause,
                                        initialCategories = emptyList()
                                    )
                                },
                                modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            ) {
                                Text(text = stringResource(R.string.meal_balance_sheet_tag_action))
                            }
                        }
                    }

                    if (hasUserOverride && item.itemId != null) {
                        TextButton(
                            onClick = { onResetItemOverride(item.itemId) },
                            modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                        ) {
                            Text(text = stringResource(R.string.meal_balance_sheet_reset_item_action))
                        }
                    }
                }
            }

            editingTarget?.let { target ->
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                CategoryOverridePicker(
                    target = target,
                    onApply = { categories, rememberForPhrase ->
                        onApplySpanOverride(
                            target.item,
                            target.startIndex,
                            target.endIndex,
                            target.phrase,
                            categories,
                            rememberForPhrase
                        )
                        editingTarget = null
                    },
                    onCancel = { editingTarget = null }
                )
            }

            if (canAnalyzeWithGemma || isAnalyzingWithGemma) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                if (isAnalyzingWithGemma) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 48.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp
                        )
                        Text(
                            text = stringResource(R.string.meal_balance_sheet_analyzing_gemma),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(
                            onClick = onCancelGemmaAnalysis,
                            modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        ) {
                            Text(text = stringResource(R.string.action_cancel))
                        }
                    }
                } else {
                    OutlinedButton(
                        onClick = onAnalyzeWithGemma,
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 48.dp)
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_sparkle),
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(text = stringResource(R.string.meal_balance_sheet_analyze_gemma))
                    }
                }
            }

            if (gemmaError) {
                Text(
                    text = stringResource(R.string.meal_balance_sheet_gemma_error),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            Spacer(modifier = Modifier.height(12.dp))
        }
    }
}

@Composable
private fun SpanRow(span: ParsedFoodSpan, plateColors: MorselPlateColors, onEdit: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Text(
                text = span.text,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface
            )
            FlexBox(
                config = {
                    wrap(FlexWrap.Wrap)
                    rowGap(4.dp)
                    columnGap(6.dp)
                }
            ) {
                span.categories.forEach { category ->
                    val catColors = plateColors.forCategory(category)
                    Surface(
                        shape = MaterialTheme.shapes.extraSmall,
                        color = catColors.container
                    ) {
                        Text(
                            text = stringResource(category.labelRes()),
                            style = MaterialTheme.typography.labelSmall,
                            color = catColors.onContainer,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                        )
                    }
                }
            }
        }
        TextButton(
            onClick = onEdit,
            modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
        ) {
            Text(text = stringResource(R.string.meal_balance_sheet_change_action))
        }
    }
}

@Composable
private fun CategoryOverridePicker(
    target: EditingSpanTarget,
    onApply: (categories: List<PlateCategory>, rememberForPhrase: Boolean) -> Unit,
    onCancel: () -> Unit
) {
    var selected by remember(target) { mutableStateOf(target.initialCategories.toSet()) }
    var ignoreSelected by remember(target) { mutableStateOf(false) }
    var rememberForPhrase by remember(target) { mutableStateOf(false) }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text(
            text = stringResource(R.string.meal_balance_sheet_picker_title, target.phrase),
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurface
        )

        CategoryPickerGroup(
            label = stringResource(R.string.meal_balance_sheet_picker_core),
            categories = listOf(
                PlateCategory.VEGETABLES,
                PlateCategory.FRUITS,
                PlateCategory.WHOLE_GRAINS,
                PlateCategory.HEALTHY_PROTEIN
            ),
            selected = selected,
            onToggle = { cat ->
                ignoreSelected = false
                selected = if (cat in selected) selected - cat else selected + cat
            }
        )

        CategoryPickerGroup(
            label = stringResource(R.string.meal_balance_sheet_picker_accompanying),
            categories = listOf(PlateCategory.HEALTHY_OILS, PlateCategory.HEALTHY_DRINK),
            selected = selected,
            onToggle = { cat ->
                ignoreSelected = false
                selected = if (cat in selected) selected - cat else selected + cat
            }
        )

        CategoryPickerGroup(
            label = stringResource(R.string.meal_balance_sheet_picker_moderation),
            categories = listOf(
                PlateCategory.POTATOES,
                PlateCategory.REFINED_GRAINS,
                PlateCategory.RED_OR_PROCESSED_MEAT,
                PlateCategory.DAIRY,
                PlateCategory.FRUIT_JUICE,
                PlateCategory.SUGARY_DRINK,
                PlateCategory.ALCOHOL,
                PlateCategory.SWEETS_OR_TREATS
            ),
            selected = selected,
            onToggle = { cat ->
                ignoreSelected = false
                selected = if (cat in selected) selected - cat else selected + cat
            }
        )

        FlexBox(
            config = {
                wrap(FlexWrap.Wrap)
                columnGap(8.dp)
            }
        ) {
            FilterChip(
                selected = ignoreSelected,
                onClick = {
                    ignoreSelected = !ignoreSelected
                    if (ignoreSelected) selected = emptySet()
                },
                label = { Text(text = stringResource(R.string.meal_balance_sheet_ignore_option)) },
                modifier = Modifier.defaultMinSize(minHeight = 48.dp)
            )
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = 48.dp)
                .clickable(role = Role.Checkbox) { rememberForPhrase = !rememberForPhrase },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Checkbox(
                checked = rememberForPhrase,
                onCheckedChange = null
            )
            Text(
                text = stringResource(R.string.meal_balance_sheet_always_use, target.phrase),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End,
            verticalAlignment = Alignment.CenterVertically
        ) {
            TextButton(
                onClick = onCancel,
                modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
            ) {
                Text(text = stringResource(R.string.action_cancel))
            }
            Spacer(modifier = Modifier.width(8.dp))
            FilledTonalButton(
                onClick = {
                    val ordered = PlateCategory.entries.filter { it in selected }
                    onApply(if (ignoreSelected) emptyList() else ordered, rememberForPhrase)
                },
                enabled = ignoreSelected || selected.isNotEmpty(),
                modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
            ) {
                Text(text = stringResource(R.string.meal_balance_sheet_apply_action))
            }
        }
    }
}

@Composable
private fun CategoryPickerGroup(
    label: String,
    categories: List<PlateCategory>,
    selected: Set<PlateCategory>,
    onToggle: (PlateCategory) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        FlexBox(
            config = {
                wrap(FlexWrap.Wrap)
                rowGap(4.dp)
                columnGap(8.dp)
            }
        ) {
            categories.forEach { category ->
                FilterChip(
                    selected = category in selected,
                    onClick = { onToggle(category) },
                    label = { Text(text = stringResource(category.labelRes())) },
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                )
            }
        }
    }
}
