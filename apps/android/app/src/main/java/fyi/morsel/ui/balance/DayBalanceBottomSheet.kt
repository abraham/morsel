package fyi.morsel.ui.balance

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Info
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import fyi.morsel.R
import fyi.morsel.data.balance.DayBalanceSummary
import fyi.morsel.data.balance.PlateCategory
import fyi.morsel.data.balance.SlotBalanceStatus
import fyi.morsel.ui.common.DateTimeFormatting
import fyi.morsel.ui.common.labelRes
import kotlin.math.roundToInt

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
