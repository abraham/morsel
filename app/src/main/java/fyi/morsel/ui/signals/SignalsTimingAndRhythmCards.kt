package fyi.morsel.ui.signals

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import fyi.morsel.R
import fyi.morsel.data.EntrySlot
import fyi.morsel.data.signals.ConsistencyBand
import fyi.morsel.data.signals.DailyEatingWindowSignal
import fyi.morsel.data.signals.FoodDrinkCadenceSignal
import fyi.morsel.data.signals.LoggingRhythmSignal
import fyi.morsel.data.signals.MealTimingConsistencySignal
import fyi.morsel.ui.common.labelRes
import java.util.Locale
import kotlin.math.abs

@Composable
internal fun MealTimingConsistencyCard(
    signal: MealTimingConsistencySignal?,
    is24Hour: Boolean,
    locale: Locale,
    onInfoClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    SignalCardFrame(
        title = stringResource(R.string.signals_meal_timing_title),
        onInfoClick = onInfoClick,
        modifier = modifier
    ) {
        if (signal == null) {
            InsufficientDataText(stringResource(R.string.signals_meal_timing_insufficient))
            return@SignalCardFrame
        }

        val bandText = when (signal.band) {
            ConsistencyBand.VERY_CONSISTENT -> stringResource(R.string.signals_meal_timing_band_very_consistent)
            ConsistencyBand.CONSISTENT -> stringResource(R.string.signals_meal_timing_band_consistent)
            ConsistencyBand.SOMEWHAT_VARIABLE -> stringResource(R.string.signals_meal_timing_band_variable)
            ConsistencyBand.IRREGULAR -> stringResource(R.string.signals_meal_timing_band_irregular)
        }
        Text(
            text = stringResource(R.string.signals_meal_timing_headline, bandText, signal.overallScore),
            style = MaterialTheme.typography.headlineSmall,
            color = MaterialTheme.colorScheme.onSurface
        )

        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            for (slotSignal in signal.slots) {
                val slotLabel = stringResource(slotSignal.slot.labelRes())
                val medianTime = SignalsFormatting.formatMinuteOfDay(slotSignal.medianMinuteOfDay, is24Hour, locale)
                val q1Time = SignalsFormatting.formatMinuteOfDay(slotSignal.q1MinuteOfDay, is24Hour, locale)
                val q3Time = SignalsFormatting.formatMinuteOfDay(slotSignal.q3MinuteOfDay, is24Hour, locale)
                val (rangeStart, rangeEnd) = slotPlotRange(slotSignal.slot)
                val plotCd = stringResource(
                    R.string.signals_meal_timing_plot_cd,
                    slotLabel,
                    medianTime,
                    pluralStringResource(R.plurals.signals_minutes_count, slotSignal.madMinutes, slotSignal.madMinutes),
                    q1Time,
                    q3Time,
                    pluralStringResource(R.plurals.signals_days_count, slotSignal.sampleDays, slotSignal.sampleDays)
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = slotLabel,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.width(80.dp)
                    )
                    Text(
                        text = medianTime,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        modifier = Modifier.width(72.dp)
                    )
                    Text(
                        text = stringResource(R.string.signals_meal_timing_spread, slotSignal.madMinutes),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        modifier = Modifier.width(64.dp)
                    )
                    MealTimingRangePlot(
                        medianMinute = slotSignal.medianMinuteOfDay,
                        q1Minute = slotSignal.q1MinuteOfDay,
                        q3Minute = slotSignal.q3MinuteOfDay,
                        rangeStartMinute = rangeStart,
                        rangeEndMinute = rangeEnd,
                        contentDescriptionText = plotCd,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }

        signal.weekdayWeekendDrift?.let { drift ->
            val driftText = when {
                !drift.isSignificant -> stringResource(R.string.signals_meal_timing_drift_similar)

                drift.driftMinutes > 0 -> stringResource(
                    R.string.signals_meal_timing_drift_later,
                    drift.driftMinutes
                )

                else -> stringResource(
                    R.string.signals_meal_timing_drift_earlier,
                    abs(drift.driftMinutes)
                )
            }
            Text(
                text = driftText,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        val totalMealSamples = signal.slots.sumOf { it.sampleDays }
        Text(
            text = stringResource(
                R.string.signals_meal_timing_sample_size,
                pluralStringResource(R.plurals.signals_meals_count, totalMealSamples, totalMealSamples)
            ),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
internal fun DailyEatingWindowCard(
    signal: DailyEatingWindowSignal?,
    is24Hour: Boolean,
    locale: Locale,
    onInfoClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    SignalCardFrame(
        title = stringResource(R.string.signals_eating_window_title),
        onInfoClick = onInfoClick,
        modifier = modifier
    ) {
        if (signal == null) {
            InsufficientDataText(stringResource(R.string.signals_eating_window_insufficient))
            return@SignalCardFrame
        }

        val spanText = SignalsFormatting.formatDurationMinutes(signal.medianWindowMinutes)
        val firstFoodText = SignalsFormatting.formatMinuteOfDay(signal.medianFirstFoodMinute, is24Hour, locale)
        val lastFoodText = SignalsFormatting.formatMinuteOfDay(signal.medianLastFoodMinute, is24Hour, locale)
        val overnightText = SignalsFormatting.formatDurationMinutes(signal.medianOvernightGapMinutes)
        val lateNightText = SignalsFormatting.formatHour(signal.lateNightHour, is24Hour, locale)
        val rolloverTime = SignalsFormatting.formatHour(4, is24Hour, locale)

        Text(
            text = stringResource(R.string.signals_eating_window_headline, spanText),
            style = MaterialTheme.typography.headlineSmall,
            color = MaterialTheme.colorScheme.onSurface
        )
        Text(
            text = stringResource(R.string.signals_eating_window_bounds, firstFoodText, lastFoodText),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        EatingWindowBar(
            firstFoodMinute = signal.medianFirstFoodMinute,
            lastFoodMinute = signal.medianLastFoodMinute,
            lateNightHour = signal.lateNightHour,
            axisLabel = stringResource(R.string.signals_eating_window_axis_range, rolloverTime, rolloverTime),
            contentDescriptionText = stringResource(
                R.string.signals_eating_window_bar_cd,
                firstFoodText,
                lastFoodText,
                spanText,
                overnightText,
                lateNightText
            )
        )
        Text(
            text = stringResource(
                R.string.signals_eating_window_overnight_and_late,
                overnightText,
                lateNightText,
                signal.lateNightFoodDays,
                signal.foodActiveDays
            ),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            text = stringResource(
                R.string.signals_eating_window_sample_size,
                pluralStringResource(R.plurals.signals_days_count, signal.qualifyingDays, signal.qualifyingDays)
            ),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
internal fun LoggingRhythmCard(
    signal: LoggingRhythmSignal?,
    locale: Locale,
    onInfoClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    SignalCardFrame(
        title = stringResource(R.string.signals_rhythm_title),
        onInfoClick = onInfoClick,
        modifier = modifier
    ) {
        if (signal == null) {
            InsufficientDataText(stringResource(R.string.signals_rhythm_insufficient))
            return@SignalCardFrame
        }

        Text(
            text = stringResource(
                R.string.signals_rhythm_headline,
                signal.activeDays,
                pluralStringResource(R.plurals.signals_days_count, signal.windowDays, signal.windowDays),
                signal.activeDayPercent
            ),
            style = MaterialTheme.typography.headlineSmall,
            color = MaterialTheme.colorScheme.onSurface
        )
        val currentRunText = pluralStringResource(
            R.plurals.signals_days_count,
            signal.currentRunDays,
            signal.currentRunDays
        )
        val longestRunText = pluralStringResource(
            R.plurals.signals_days_count,
            signal.longestRunInWindowDays,
            signal.longestRunInWindowDays
        )
        Text(
            text = stringResource(R.string.signals_rhythm_runs, currentRunText, longestRunText),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        if (signal.longestGapDays > 0) {
            val gapText = pluralStringResource(
                R.plurals.signals_days_count,
                signal.longestGapDays,
                signal.longestGapDays
            )
            Text(
                text = stringResource(R.string.signals_rhythm_gap, gapText),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Text(
            text = stringResource(
                R.string.signals_rhythm_averages,
                SignalsFormatting.formatOneDecimal(signal.avgEntriesPerActiveDay, locale),
                SignalsFormatting.formatOneDecimal(signal.avgItemsPerActiveDay, locale),
                signal.photoRatePercent
            ),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
internal fun FoodDrinkCadenceCard(
    signal: FoodDrinkCadenceSignal?,
    locale: Locale,
    onInfoClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    SignalCardFrame(
        title = stringResource(R.string.signals_cadence_title),
        onInfoClick = onInfoClick,
        modifier = modifier
    ) {
        if (signal == null) {
            InsufficientDataText(stringResource(R.string.signals_cadence_insufficient))
            return@SignalCardFrame
        }

        Text(
            text = stringResource(
                R.string.signals_cadence_headline,
                pluralStringResource(R.plurals.signals_food_count, signal.foodCount, signal.foodCount),
                pluralStringResource(R.plurals.signals_drinks_count, signal.drinkCount, signal.drinkCount)
            ),
            style = MaterialTheme.typography.headlineSmall,
            color = MaterialTheme.colorScheme.onSurface
        )

        val avgDrinks = SignalsFormatting.formatOneDecimal(signal.avgDrinksPerActiveDay, locale)
        val spacing = signal.medianDrinkSpacingMinutes
        Text(
            text = if (spacing != null) {
                stringResource(
                    R.string.signals_cadence_drinks_with_spacing,
                    avgDrinks,
                    SignalsFormatting.formatDurationMinutes(spacing)
                )
            } else {
                stringResource(R.string.signals_cadence_drinks_only, avgDrinks)
            },
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        signal.drinkTimeOfDay?.let { tod ->
            SegmentedDistributionBar(
                segments = listOf(
                    DistributionSegment(tod.morningPercent / 100f, MaterialTheme.colorScheme.primary),
                    DistributionSegment(tod.afternoonPercent / 100f, MaterialTheme.colorScheme.secondary),
                    DistributionSegment(tod.eveningPercent / 100f, MaterialTheme.colorScheme.tertiary)
                ),
                contentDescriptionText = stringResource(
                    R.string.signals_cadence_tod_bar_cd,
                    tod.morningPercent,
                    tod.afternoonPercent,
                    tod.eveningPercent
                )
            )
            Text(
                text = stringResource(
                    R.string.signals_cadence_tod_legend,
                    tod.morningPercent,
                    tod.afternoonPercent,
                    tod.eveningPercent
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

private fun slotPlotRange(slot: EntrySlot): Pair<Int, Int> = when (slot) {
    EntrySlot.BREAKFAST -> (5 * 60) to (11 * 60)

    EntrySlot.LUNCH -> (11 * 60) to (16 * 60)

    EntrySlot.DINNER -> (16 * 60) to (23 * 60)

    EntrySlot.MORNING_SNACK,
    EntrySlot.AFTERNOON_SNACK -> (4 * 60) to (24 * 60)
}
