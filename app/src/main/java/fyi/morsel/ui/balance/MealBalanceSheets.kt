package fyi.morsel.ui.balance

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.material.icons.filled.Close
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
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import fyi.morsel.R
import fyi.morsel.data.balance.DayBalanceSummary
import fyi.morsel.data.balance.ParseSource
import fyi.morsel.data.balance.ParsedFoodSpan
import fyi.morsel.data.balance.ParsedItemBalance
import fyi.morsel.data.balance.PersonalPhraseOverride
import fyi.morsel.data.balance.PlateCategory
import fyi.morsel.data.balance.SlotBalanceStatus
import fyi.morsel.data.balance.SlotBalanceSummary
import fyi.morsel.ui.common.DateTimeFormatting
import fyi.morsel.ui.common.labelRes
import fyi.morsel.ui.theme.LocalMorselPlateColors
import kotlin.math.roundToInt

private data class EditingSpanTarget(
    val item: ParsedItemBalance,
    val startIndex: Int,
    val endIndex: Int,
    val phrase: String,
    val initialCategories: List<PlateCategory>
)

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SpanRow(span: ParsedFoodSpan, plateColors: fyi.morsel.ui.theme.MorselPlateColors, onEdit: () -> Unit) {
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
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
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

@OptIn(ExperimentalLayoutApi::class)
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

        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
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

@OptIn(ExperimentalLayoutApi::class)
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
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DayBalanceBottomSheet(summary: DayBalanceSummary, onOpenAbout: () -> Unit, onDismiss: () -> Unit) {
    val sheetState = rememberBottomSheetState(
        SheetValue.Hidden,
        setOf(SheetValue.Hidden, SheetValue.Expanded)
    )
    val locale = LocalLocale.current.platformLocale
    val dateTitle = DateTimeFormatting.formatFullDate(summary.date, locale)

    val vegPhrases = remember(summary) { collectPhrases(summary, PlateCategory.VEGETABLES) }
    val fruitPhrases = remember(summary) { collectPhrases(summary, PlateCategory.FRUITS) }
    val grainPhrases = remember(summary) { collectPhrases(summary, PlateCategory.WHOLE_GRAINS) }
    val proteinPhrases = remember(summary) { collectPhrases(summary, PlateCategory.HEALTHY_PROTEIN) }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = dateTitle,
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
                horizontalArrangement = Arrangement.spacedBy(16.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                MiniPlateIndicator(
                    coveredSections = summary.coveredSections,
                    hasVegetables = summary.vegUnits > 0,
                    hasFruits = summary.fruitUnits > 0,
                    size = 96.dp
                )
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        text = formatDayBalanceStatus(summary),
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    if (summary.loggedMainMeals > 0) {
                        Text(
                            text = pluralStringResource(
                                R.plurals.meal_balance_day_meals_ratio,
                                summary.loggedMainMeals,
                                summary.balancedMainMeals,
                                summary.loggedMainMeals
                            ),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Text(
                        text = stringResource(R.string.meal_balance_sheet_day_target_summary),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

            Text(
                text = stringResource(R.string.meal_balance_sheet_day_sections_heading),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.semantics { heading() }
            )

            DaySectionBreakdownRow(
                label = stringResource(R.string.meal_balance_sheet_section_veg_fruit),
                sharePercent = (summary.vegAndFruitShare * 100f).roundToInt(),
                phrases = (vegPhrases + fruitPhrases).distinct()
            )
            DaySectionBreakdownRow(
                label = stringResource(R.string.meal_balance_sheet_section_whole_grains),
                sharePercent = (summary.wholeGrainShare * 100f).roundToInt(),
                phrases = grainPhrases
            )
            DaySectionBreakdownRow(
                label = stringResource(R.string.meal_balance_sheet_section_healthy_protein),
                sharePercent = (summary.proteinShare * 100f).roundToInt(),
                phrases = proteinPhrases
            )

            if (summary.slotSummaries.isNotEmpty()) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Text(
                    text = stringResource(R.string.meal_balance_sheet_day_slots_heading),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.semantics { heading() }
                )
                summary.slotSummaries.forEach { slotSummary ->
                    val slotTitle = slotSummary.slot?.let { stringResource(it.labelRes()) }
                        ?: stringResource(R.string.meal_balance_slot_unslotted_meal)
                    val slotHint = formatSlotBalanceHint(slotSummary)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (slotSummary.status != SlotBalanceStatus.SNACK_OR_DRINK) {
                            MiniPlateIndicator(
                                coveredSections = slotSummary.coveredSections,
                                hasVegetables = PlateCategory.VEGETABLES in slotSummary.coveredCategories,
                                hasFruits = PlateCategory.FRUITS in slotSummary.coveredCategories,
                                size = 18.dp,
                                includeSemantics = false
                            )
                        }
                        Text(
                            text = if (slotHint != null) "$slotTitle · $slotHint" else slotTitle,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                }
            }

            val notes = buildDayModerationAndAccompanyingNotes(summary)
            if (notes.isNotEmpty()) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Text(
                    text = stringResource(R.string.meal_balance_sheet_day_notes_heading),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.semantics { heading() }
                )
                notes.forEach { note ->
                    Text(
                        text = note,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            Spacer(modifier = Modifier.height(12.dp))
        }
    }
}

@Composable
private fun DaySectionBreakdownRow(label: String, sharePercent: Int, phrases: List<String>) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = stringResource(R.string.meal_balance_sheet_section_share, sharePercent),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        if (phrases.isNotEmpty()) {
            Text(
                text = phrases.joinToString(", "),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun buildDayModerationAndAccompanyingNotes(summary: DayBalanceSummary): List<String> = buildList {
    if (summary.hasHealthyOils) {
        add(stringResource(R.string.meal_balance_sheet_note_healthy_oils))
    }
    if (summary.healthyDrinkCount > 0) {
        add(
            pluralStringResource(
                R.plurals.meal_balance_sheet_note_healthy_drinks,
                summary.healthyDrinkCount,
                summary.healthyDrinkCount
            )
        )
    }
    if (summary.dairyCount > 2) {
        add(pluralStringResource(R.plurals.meal_balance_sheet_note_dairy, summary.dairyCount, summary.dairyCount))
    }
    if (summary.fruitJuiceCount > 1) {
        add(
            pluralStringResource(
                R.plurals.meal_balance_sheet_note_juice,
                summary.fruitJuiceCount,
                summary.fruitJuiceCount
            )
        )
    }
    if (summary.refinedGrainCount > 0) {
        add(
            pluralStringResource(
                R.plurals.meal_balance_sheet_note_refined_grains,
                summary.refinedGrainCount,
                summary.refinedGrainCount
            )
        )
    }
    if (summary.potatoCount > 0) {
        add(
            pluralStringResource(
                R.plurals.meal_balance_sheet_note_potatoes,
                summary.potatoCount,
                summary.potatoCount
            )
        )
    }
    if (summary.redOrProcessedMeatCount > 0) {
        add(
            pluralStringResource(
                R.plurals.meal_balance_sheet_note_red_meat,
                summary.redOrProcessedMeatCount,
                summary.redOrProcessedMeatCount
            )
        )
    }
    if (summary.sugaryDrinkCount > 0) {
        add(
            pluralStringResource(
                R.plurals.meal_balance_sheet_note_sugary_drinks,
                summary.sugaryDrinkCount,
                summary.sugaryDrinkCount
            )
        )
    }
    if (summary.sweetsCount > 0) {
        add(pluralStringResource(R.plurals.meal_balance_sheet_note_sweets, summary.sweetsCount, summary.sweetsCount))
    }
    if (summary.alcoholCount > 0) {
        add(
            pluralStringResource(
                R.plurals.meal_balance_sheet_note_alcohol,
                summary.alcoholCount,
                summary.alcoholCount
            )
        )
    }
}

private fun collectPhrases(summary: DayBalanceSummary, category: PlateCategory): List<String> = summary.slotSummaries
    .flatMap { it.parsedItems }
    .flatMap { it.spans }
    .filter { category in it.categories }
    .map { it.text }
    .distinct()

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HealthyEatingPlateAboutSheet(onDismiss: () -> Unit) {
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
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = stringResource(R.string.meal_balance_about_title),
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.semantics { heading() }
            )
            Text(
                text = stringResource(R.string.meal_balance_about_proportions),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = stringResource(R.string.meal_balance_about_rules),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = stringResource(R.string.meal_balance_about_math),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Text(
                text = stringResource(R.string.meal_balance_about_attribution),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(12.dp))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PersonalPlateRulesSheet(
    rules: List<PersonalPhraseOverride>,
    onDeleteRule: (PersonalPhraseOverride) -> Unit,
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
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = stringResource(R.string.settings_meal_balance_rules_sheet_title),
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.semantics { heading() }
            )
            if (rules.isEmpty()) {
                Text(
                    text = stringResource(R.string.settings_meal_balance_rules_sheet_empty),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                rules.forEach { rule ->
                    val categoriesText = if (rule.categories.isEmpty()) {
                        stringResource(R.string.settings_meal_balance_rules_ignored)
                    } else {
                        rule.categories.map { stringResource(it.labelRes()) }.joinToString(", ")
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 48.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = rule.displayPhrase,
                                style = MaterialTheme.typography.bodyLarge,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = categoriesText,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        IconButton(
                            onClick = { onDeleteRule(rule) },
                            modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Close,
                                contentDescription = stringResource(
                                    R.string.settings_meal_balance_rules_delete_cd,
                                    rule.displayPhrase
                                )
                            )
                        }
                    }
                }
            }
            Spacer(modifier = Modifier.height(12.dp))
        }
    }
}
