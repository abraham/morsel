package fyi.morsel.data.signals

import fyi.morsel.data.notifications.MealReminderSchedule
import java.time.Duration
import kotlin.math.roundToInt

internal object LoggingHabitsCalculator {
    private const val MIN_TIMELINESS_SAMPLES: Int = 3
    private const val MIN_CAPTURE_MIX_SAMPLES: Int = 3
    private const val IN_THE_MOMENT_THRESHOLD_MS: Long = 15L * 60_000L
    private const val MILLIS_PER_MINUTE: Long = 60_000L

    fun calculate(
        calendarEntries: List<ProjectedEntry>,
        eventsInWindow: List<SignalEvent>,
        reminderSchedule: MealReminderSchedule
    ): LoggingHabitsSignal? {
        val entrySavedEvents = eventsInWindow.filter { it.eventType == SignalEventType.ENTRY_SAVED }
        val eventDelays = entrySavedEvents.mapNotNull { it.durationMs?.let(SignalEventDraft::clampDurationMs) }

        val timeliness = when {
            eventDelays.size >= MIN_TIMELINESS_SAMPLES -> buildTimeliness(eventDelays, fromActionEvents = true)

            calendarEntries.size >= MIN_TIMELINESS_SAMPLES -> {
                val fallbackDelays = calendarEntries.map { projected ->
                    val rawDelayMs = Duration.between(projected.entry.consumedAt, projected.entry.createdAt).toMillis()
                    SignalEventDraft.clampDurationMs(rawDelayMs)
                }
                buildTimeliness(fallbackDelays, fromActionEvents = false)
            }

            else -> null
        }

        val sourcedSaves = entrySavedEvents.mapNotNull { it.entrySource }
        val captureFlowMix = if (sourcedSaves.size >= MIN_CAPTURE_MIX_SAMPLES) {
            val cameraCount = sourcedSaves.count { it == SignalEntrySource.CAMERA_FIRST }
            val textCount = sourcedSaves.count { it == SignalEntrySource.TEXT_FIRST }
            val notifCount = sourcedSaves.count { it == SignalEntrySource.NOTIFICATION_DEEP_LINK }
            val shares = allocatePercentages(listOf(cameraCount, textCount, notifCount))
            CaptureFlowMix(
                totalCount = sourcedSaves.size,
                cameraFirstPercent = shares[0],
                textFirstPercent = shares[1],
                notificationDeepLinkPercent = shares[2]
            )
        } else {
            null
        }

        val editedCount = eventsInWindow.count { it.eventType == SignalEventType.ENTRY_EDITED }
        val deletedCount = eventsInWindow.count { it.eventType == SignalEventType.ENTRY_DELETED }
        val deleteUndoneCount = eventsInWindow.count { it.eventType == SignalEventType.ENTRY_DELETE_UNDONE }
        val editUndo = if (editedCount + deletedCount + deleteUndoneCount > 0) {
            EditUndoSummary(
                editedCount = editedCount,
                deletedCount = deletedCount,
                deleteUndoneCount = deleteUndoneCount
            )
        } else {
            null
        }

        val remindersFired = eventsInWindow.count { it.eventType == SignalEventType.REMINDER_FIRED }
        val remindersSuppressed = eventsInWindow.count { it.eventType == SignalEventType.REMINDER_SUPPRESSED }
        val remindersTapped = eventsInWindow.count { it.eventType == SignalEventType.REMINDER_TAPPED }
        val loggedFromReminder = entrySavedEvents.count { it.entrySource == SignalEntrySource.NOTIFICATION_DEEP_LINK }
        val reminderResponsiveness = if (remindersFired + remindersSuppressed + remindersTapped > 0) {
            ReminderResponsivenessSummary(
                remindersFired = remindersFired,
                remindersTapped = remindersTapped,
                loggedFromReminder = loggedFromReminder,
                remindersAutoSuppressed = remindersSuppressed
            )
        } else {
            null
        }

        val aiGeneratedEvents = eventsInWindow.filter { it.eventType == SignalEventType.AI_PREFILL_GENERATED }
        val outcomeEvents = eventsInWindow.filter { it.eventType == SignalEventType.AI_PREFILL_OUTCOME }
        val aiCancelled = eventsInWindow.count { it.eventType == SignalEventType.AI_PREFILL_CANCELLED }
        val typeSuggestions = eventsInWindow.filter { it.eventType == SignalEventType.AI_TYPE_SUGGESTION_OUTCOME }
        val aiAssist = if (aiGeneratedEvents.isNotEmpty() ||
            outcomeEvents.isNotEmpty() ||
            aiCancelled > 0 ||
            typeSuggestions.isNotEmpty()
        ) {
            val acceptedUnchanged = outcomeEvents.count {
                it.aiPrefillOutcome == AiPrefillOutcome.AI_ACCEPTED_UNCHANGED
            }
            val aiEdited = outcomeEvents.count { it.aiPrefillOutcome == AiPrefillOutcome.AI_EDITED }
            val aiCleared = outcomeEvents.count { it.aiPrefillOutcome == AiPrefillOutcome.AI_CLEARED }
            val totalOutcomes = acceptedUnchanged + aiEdited + aiCleared
            val keptPercent = if (totalOutcomes > 0) {
                ((acceptedUnchanged + aiEdited) * 100.0 / totalOutcomes).roundToInt().coerceIn(0, 100)
            } else {
                null
            }
            val latencies = aiGeneratedEvents.mapNotNull { it.durationMs }.sorted()
            AiAssistSummary(
                prefillsGenerated = aiGeneratedEvents.size,
                acceptedUnchangedCount = acceptedUnchanged,
                editedCount = aiEdited,
                clearedCount = aiCleared,
                cancelledCount = aiCancelled,
                keptPercent = keptPercent,
                medianLatencyMs = if (latencies.isNotEmpty()) medianLong(latencies) else null,
                typeSuggestionsAccepted = typeSuggestions.count { it.boolFlag == true },
                typeSuggestionsDismissed = typeSuggestions.count { it.boolFlag == false }
            )
        } else {
            null
        }

        if (timeliness == null &&
            captureFlowMix == null &&
            editUndo == null &&
            reminderResponsiveness == null &&
            aiAssist == null
        ) {
            return null
        }

        return LoggingHabitsSignal(
            timeliness = timeliness,
            captureFlowMix = captureFlowMix,
            editUndo = editUndo,
            reminderResponsiveness = reminderResponsiveness,
            aiAssist = aiAssist,
            hasEnabledReminders = reminderSchedule.enabledCount > 0
        )
    }

    private fun buildTimeliness(delaysMs: List<Long>, fromActionEvents: Boolean): LogTimelinessSummary {
        val sortedMinutes = delaysMs.map { (it / MILLIS_PER_MINUTE).toInt() }.sorted()
        val medianDelayMinutes = medianInt(sortedMinutes)
        val inTheMomentCount = delaysMs.count { it <= IN_THE_MOMENT_THRESHOLD_MS }
        val inTheMomentPercent = (inTheMomentCount * 100.0 / delaysMs.size).roundToInt().coerceIn(0, 100)
        return LogTimelinessSummary(
            sampleCount = delaysMs.size,
            medianLogDelayMinutes = medianDelayMinutes,
            inTheMomentPercent = inTheMomentPercent,
            retroactivePercent = 100 - inTheMomentPercent,
            fromActionEvents = fromActionEvents
        )
    }
}
