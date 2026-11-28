package fyi.morsel.ui.signals

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import fyi.morsel.R
import fyi.morsel.data.balance.PlateSection
import fyi.morsel.data.signals.MealBalanceSignal
import fyi.morsel.ui.common.labelRes
import fyi.morsel.ui.theme.LocalMorselPlateColors
import java.util.Locale
import kotlin.math.roundToInt

@Composable
internal fun MealBalanceCard(
    signal: MealBalanceSignal?,
    locale: Locale,
    onInfoClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    SignalCardFrame(
        title = stringResource(R.string.signals_meal_balance_title),
        onInfoClick = onInfoClick,
        modifier = modifier
    ) {
        if (signal == null) {
            InsufficientDataText(stringResource(R.string.signals_meal_balance_empty))
            return@SignalCardFrame
        }

        val plateColors = LocalMorselPlateColors.current
        val trackColor = MaterialTheme.colorScheme.surfaceContainerHighest
        val tickColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f)

        signal.balancedMealsPercent?.let { mealsPct ->
            Text(
                text = stringResource(
                    R.string.signals_meal_balance_meals_share,
                    mealsPct,
                    signal.balancedMainMeals,
                    signal.mainMealsEvaluated
                ),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface
            )
        }

        Text(
            text = pluralStringResource(
                R.plurals.signals_meal_balance_days_ratio,
                signal.activeFoodDays,
                signal.balancedDays,
                signal.activeFoodDays
            ),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        val vegPct = (signal.avgVegShare * 100f).roundToInt()
        val fruitPct = (signal.avgFruitShare * 100f).roundToInt()
        val grainPct = (signal.avgWholeGrainShare * 100f).roundToInt()
        val proteinPct = (signal.avgProteinShare * 100f).roundToInt()
        val mixLegend = stringResource(
            R.string.signals_meal_balance_mix_legend,
            vegPct,
            fruitPct,
            grainPct,
            proteinPct
        )

        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(8.dp)
                .semantics { contentDescription = mixLegend }
        ) {
            val corner = CornerRadius(size.height / 2f, size.height / 2f)
            drawRoundRect(color = trackColor, size = size, cornerRadius = corner)
            val segments = listOf(
                signal.avgVegShare to plateColors.vegetables.accent,
                signal.avgFruitShare to plateColors.fruits.accent,
                signal.avgWholeGrainShare to plateColors.wholeGrains.accent,
                signal.avgProteinShare to plateColors.healthyProtein.accent
            )
            var cursorX = 0f
            for ((share, segColor) in segments) {
                if (share <= 0f) continue
                val segWidth = (size.width * share).coerceAtMost(size.width - cursorX)
                drawRoundRect(
                    color = segColor,
                    topLeft = Offset(cursorX, 0f),
                    size = Size(segWidth, size.height),
                    cornerRadius = corner
                )
                cursorX += segWidth
            }
            val tickWidth = 1.dp.toPx()
            drawLine(
                color = tickColor,
                start = Offset(size.width * 0.50f, 0f),
                end = Offset(size.width * 0.50f, size.height),
                strokeWidth = tickWidth
            )
            drawLine(
                color = tickColor,
                start = Offset(size.width * 0.75f, 0f),
                end = Offset(size.width * 0.75f, size.height),
                strokeWidth = tickWidth
            )
        }

        Text(
            text = mixLegend,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        val patternNote = when {
            signal.mostOftenMissingSection != null && signal.mostOftenMissingSlot != null -> {
                val sectionName = stringResource(
                    when (signal.mostOftenMissingSection) {
                        PlateSection.VEGETABLES_AND_FRUITS -> R.string.meal_balance_sheet_section_veg_fruit
                        PlateSection.WHOLE_GRAINS -> R.string.meal_balance_sheet_section_whole_grains
                        PlateSection.HEALTHY_PROTEIN -> R.string.meal_balance_sheet_section_healthy_protein
                    }
                )
                val slotName = stringResource(signal.mostOftenMissingSlot.labelRes()).lowercase(locale)
                stringResource(R.string.signals_meal_balance_missing_at_slot, sectionName, slotName)
            }

            signal.strongestSlot != null && signal.strongestSlotPercent != null -> {
                stringResource(
                    R.string.signals_meal_balance_strongest_slot,
                    stringResource(signal.strongestSlot.labelRes()),
                    signal.strongestSlotPercent
                )
            }

            signal.mostOftenMissingSection != null -> {
                val sectionName = stringResource(
                    when (signal.mostOftenMissingSection) {
                        PlateSection.VEGETABLES_AND_FRUITS -> R.string.meal_balance_sheet_section_veg_fruit
                        PlateSection.WHOLE_GRAINS -> R.string.meal_balance_sheet_section_whole_grains
                        PlateSection.HEALTHY_PROTEIN -> R.string.meal_balance_sheet_section_healthy_protein
                    }
                )
                stringResource(R.string.signals_meal_balance_missing_overall, sectionName)
            }

            else -> null
        }

        if (patternNote != null) {
            Text(
                text = patternNote,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}
