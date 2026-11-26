package fyi.morsel.ui.signals

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Info
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import fyi.morsel.R
import fyi.morsel.data.EntrySlot
import fyi.morsel.data.balance.PlateSection
import fyi.morsel.data.signals.ConsistencyBand
import fyi.morsel.data.signals.DailyEatingWindowSignal
import fyi.morsel.data.signals.FoodDrinkCadenceSignal
import fyi.morsel.data.signals.LoggingHabitsSignal
import fyi.morsel.data.signals.LoggingRhythmSignal
import fyi.morsel.data.signals.MealBalanceSignal
import fyi.morsel.data.signals.MealTimingConsistencySignal
import fyi.morsel.data.signals.PlacesHabitsSignal
import fyi.morsel.ui.common.MorselCard
import fyi.morsel.ui.common.MorselSpacing
import fyi.morsel.ui.common.labelRes
import fyi.morsel.ui.theme.LocalMorselPlateColors
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

@Composable
internal fun SignalCardFrame(
    title: String,
    onInfoClick: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit
) {
    MorselCard(
        modifier = modifier,
        contentPadding = androidx.compose.foundation.layout.PaddingValues(
            start = MorselSpacing.Large,
            top = MorselSpacing.Small,
            end = MorselSpacing.Small,
            bottom = MorselSpacing.Large
        ),
        verticalSpacing = MorselSpacing.Small
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier
                    .weight(1f)
                    .semantics { heading() }
            )
            IconButton(
                onClick = onInfoClick,
                modifier = Modifier.defaultMinSize(
                    minWidth = MorselSpacing.TouchTargetMin,
                    minHeight = MorselSpacing.TouchTargetMin
                )
            ) {
                Icon(
                    imageVector = Icons.Filled.Info,
                    contentDescription = stringResource(R.string.signals_card_info_cd, title),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp)
                )
            }
        }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(end = MorselSpacing.Small),
            verticalArrangement = Arrangement.spacedBy(MorselSpacing.Small),
            content = content
        )
    }
}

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

@Composable
internal fun PlacesHabitsCard(signal: PlacesHabitsSignal?, onInfoClick: () -> Unit, modifier: Modifier = Modifier) {
    SignalCardFrame(
        title = stringResource(R.string.signals_places_title),
        onInfoClick = onInfoClick,
        modifier = modifier
    ) {
        if (signal == null) {
            InsufficientDataText(stringResource(R.string.signals_places_insufficient))
            return@SignalCardFrame
        }

        if (signal.taggedEntryCount == 0) {
            InsufficientDataText(stringResource(R.string.signals_places_untagged))
        } else {
            Text(
                text = stringResource(R.string.signals_places_headline, signal.taggedPercent),
                style = MaterialTheme.typography.headlineSmall,
                color = MaterialTheme.colorScheme.onSurface
            )

            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                signal.topPlaces.forEachIndexed { index, place ->
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = stringResource(
                                    R.string.signals_places_row_rank,
                                    index + 1,
                                    place.displayLabel
                                ),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            Text(
                                text = stringResource(
                                    R.string.signals_places_row_count,
                                    place.count,
                                    place.shareOfTaggedPercent
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        PlaceShareBar(
                            fraction = place.shareOfTaggedPercent / 100f,
                            contentDescriptionText = stringResource(
                                R.string.signals_places_bar_cd,
                                place.displayLabel,
                                pluralStringResource(R.plurals.signals_visits_count, place.count, place.count),
                                place.shareOfTaggedPercent
                            )
                        )
                    }
                }
            }

            signal.primaryPlaceSplit?.let { split ->
                SegmentedDistributionBar(
                    segments = listOf(
                        DistributionSegment(split.primaryPercent / 100f, MaterialTheme.colorScheme.primary),
                        DistributionSegment(split.otherPercent / 100f, MaterialTheme.colorScheme.secondaryContainer)
                    ),
                    contentDescriptionText = stringResource(
                        R.string.signals_places_split_bar_cd,
                        split.label,
                        split.primaryPercent,
                        split.otherPercent
                    )
                )
                Text(
                    text = if (split.isHome) {
                        stringResource(
                            R.string.signals_places_split_home,
                            split.primaryPercent,
                            split.otherPercent
                        )
                    } else {
                        stringResource(
                            R.string.signals_places_split_primary,
                            split.label,
                            split.primaryPercent,
                            split.otherPercent
                        )
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        if (signal.preparationMix.isNotEmpty()) {
            val parts = signal.preparationMix.map { share ->
                stringResource(
                    R.string.signals_places_preparation_item,
                    stringResource(share.preparation.labelRes()),
                    share.sharePercent
                )
            }
            Text(
                text = stringResource(R.string.signals_places_preparation_prefix, parts.joinToString(" · ")),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
internal fun LoggingHabitsCard(
    signal: LoggingHabitsSignal?,
    actionCollectionEnabled: Boolean,
    hasActionEventsInWindow: Boolean,
    locale: Locale,
    onOpenSignalSettings: () -> Unit,
    onInfoClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    SignalCardFrame(
        title = stringResource(R.string.signals_habits_title),
        onInfoClick = onInfoClick,
        modifier = modifier
    ) {
        if (!actionCollectionEnabled && !hasActionEventsInWindow) {
            Text(
                text = stringResource(R.string.signals_habits_paused_message),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            TextButton(
                onClick = onOpenSignalSettings,
                modifier = Modifier.defaultMinSize(minHeight = 48.dp)
            ) {
                Text(text = stringResource(R.string.signals_habits_resume_action))
            }
            return@SignalCardFrame
        }

        if (signal == null) {
            InsufficientDataText(stringResource(R.string.signals_habits_insufficient))
            return@SignalCardFrame
        }

        signal.timeliness?.let { timeliness ->
            Text(
                text = stringResource(
                    R.string.signals_habits_timeliness,
                    SignalsFormatting.formatDurationMinutes(timeliness.medianLogDelayMinutes),
                    timeliness.inTheMomentPercent,
                    pluralStringResource(
                        R.plurals.signals_entries_count,
                        timeliness.sampleCount,
                        timeliness.sampleCount
                    )
                ),
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface
            )
        }

        signal.captureFlowMix?.let { capture ->
            Text(
                text = stringResource(
                    R.string.signals_habits_capture_mix,
                    capture.cameraFirstPercent,
                    capture.textFirstPercent,
                    capture.notificationDeepLinkPercent
                ),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        signal.editUndo?.let { editUndo ->
            Text(
                text = stringResource(
                    R.string.signals_habits_edit_undo,
                    editUndo.editedCount,
                    editUndo.deletedCount,
                    editUndo.deleteUndoneCount
                ),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        val reminders = signal.reminderResponsiveness
        if (reminders != null || signal.hasEnabledReminders) {
            Text(
                text = stringResource(
                    R.string.signals_habits_reminders,
                    reminders?.remindersFired ?: 0,
                    reminders?.remindersTapped ?: 0,
                    reminders?.loggedFromReminder ?: 0,
                    reminders?.remindersAutoSuppressed ?: 0
                ),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        signal.aiAssist?.let { ai ->
            val kept = ai.keptPercent
            val latency = ai.medianLatencyMs?.let { SignalsFormatting.formatLatencyMs(it, locale) }
            val prefillsText = pluralStringResource(
                R.plurals.signals_prefills_count,
                ai.prefillsGenerated,
                ai.prefillsGenerated
            )
            val aiText = when {
                kept != null && latency != null -> stringResource(
                    R.string.signals_habits_ai_full,
                    kept,
                    latency,
                    prefillsText
                )

                latency != null -> stringResource(
                    R.string.signals_habits_ai_latency_only,
                    prefillsText,
                    latency
                )

                else -> stringResource(R.string.signals_habits_ai_count_only, prefillsText)
            }
            Text(
                text = aiText,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (ai.acceptedUnchangedCount + ai.editedCount + ai.clearedCount + ai.cancelledCount > 0) {
                Text(
                    text = stringResource(
                        R.string.signals_habits_ai_breakdown,
                        ai.acceptedUnchangedCount,
                        ai.editedCount,
                        ai.clearedCount,
                        ai.cancelledCount
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (ai.typeSuggestionsAccepted + ai.typeSuggestionsDismissed > 0) {
                Text(
                    text = stringResource(
                        R.string.signals_habits_ai_type_suggestions,
                        ai.typeSuggestionsAccepted,
                        ai.typeSuggestionsDismissed
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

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

@Composable
private fun InsufficientDataText(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
}

private fun slotPlotRange(slot: EntrySlot): Pair<Int, Int> = when (slot) {
    EntrySlot.BREAKFAST -> (5 * 60) to (11 * 60)

    EntrySlot.LUNCH -> (11 * 60) to (16 * 60)

    EntrySlot.DINNER -> (16 * 60) to (23 * 60)

    EntrySlot.MORNING_SNACK,
    EntrySlot.AFTERNOON_SNACK -> (4 * 60) to (24 * 60)
}
