package fyi.morsel.ui.signals

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import fyi.morsel.R
import fyi.morsel.data.signals.LoggingHabitsSignal
import fyi.morsel.data.signals.PlacesHabitsSignal
import fyi.morsel.ui.common.labelRes
import java.util.Locale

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
