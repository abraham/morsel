package fyi.morsel.data.signals

import androidx.annotation.Keep
import fyi.morsel.data.EntrySlot
import fyi.morsel.data.ItemType
import fyi.morsel.data.notifications.MealReminderSlot
import java.time.Instant

/**
 * Stable action event types persisted in the encrypted `signal_events` table.
 * Stored by enum name (never ordinal) and kept under R8.
 */
@Keep
enum class SignalEventType {
    ENTRY_SAVED,
    ENTRY_EDITED,
    ENTRY_DELETED,
    ENTRY_DELETE_UNDONE,
    REMINDER_FIRED,
    REMINDER_SUPPRESSED,
    REMINDER_TAPPED,
    AI_PREFILL_GENERATED,
    AI_PREFILL_CANCELLED,
    AI_PREFILL_OUTCOME,
    AI_TYPE_SUGGESTION_OUTCOME,
    GOAL_CREATED,
    GOAL_STATUS_CHANGED
}

/**
 * Entry flow token for [SignalEventType.ENTRY_SAVED] and navigation attribution.
 * Stored by enum name in `signal_events.entry_source`; never contains free text.
 */
@Keep
enum class SignalEntrySource {
    CAMERA_FIRST,
    TEXT_FIRST,
    NOTIFICATION_DEEP_LINK
}

/**
 * Outcome token for [SignalEventType.AI_PREFILL_OUTCOME].
 * Stored by enum name in `signal_events.entry_source`; never contains free text.
 */
@Keep
enum class AiPrefillOutcome {
    AI_ACCEPTED_UNCHANGED,
    AI_EDITED,
    AI_CLEARED
}

/**
 * Creation-flow token for [SignalEventType.GOAL_CREATED].
 * Stored by enum name in `signal_events.entry_source`; never contains goal text.
 */
@Keep
enum class GoalCreationSource {
    FORM,
    TEMPLATE,
    QUICK_INPUT_DETERMINISTIC,
    QUICK_INPUT_AI
}

/**
 * Lifecycle action token for [SignalEventType.GOAL_STATUS_CHANGED].
 * Stored by enum name in `signal_events.entry_source`; never contains goal text.
 */
@Keep
enum class GoalStatusChangeAction {
    PAUSED,
    RESUMED,
    ARCHIVED,
    DELETED
}

/**
 * Persisted local action signal read from `signal_events`.
 */
data class SignalEvent(
    val id: Long,
    val eventType: SignalEventType,
    val occurredAt: Instant,
    val utcOffsetMinutes: Int,
    val itemType: ItemType? = null,
    val entrySource: SignalEntrySource? = null,
    val aiPrefillOutcome: AiPrefillOutcome? = null,
    val goalCreationSource: GoalCreationSource? = null,
    val goalStatusChangeAction: GoalStatusChangeAction? = null,
    val slot: EntrySlot? = null,
    val durationMs: Long? = null,
    val countValue: Int? = null,
    val boolFlag: Boolean? = null
) {
    init {
        val setTokens = listOfNotNull(entrySource, aiPrefillOutcome, goalCreationSource, goalStatusChangeAction).size
        require(setTokens <= 1) {
            "SignalEvent can set at most one entry_source enum token"
        }
    }
}

/**
 * Strongly typed event input passed to [SignalEventCollector.record].
 * Restricts every field to enums, numbers, booleans, and timestamps so free text cannot enter `signal_events`.
 */
data class SignalEventDraft(
    val eventType: SignalEventType,
    val itemType: ItemType? = null,
    val entrySource: SignalEntrySource? = null,
    val aiPrefillOutcome: AiPrefillOutcome? = null,
    val goalCreationSource: GoalCreationSource? = null,
    val goalStatusChangeAction: GoalStatusChangeAction? = null,
    val slot: EntrySlot? = null,
    val durationMs: Long? = null,
    val countValue: Int? = null,
    val boolFlag: Boolean? = null,
    val occurredAt: Instant? = null,
    val utcOffsetMinutes: Int? = null
) {
    init {
        val setTokens = listOfNotNull(entrySource, aiPrefillOutcome, goalCreationSource, goalStatusChangeAction).size
        require(setTokens <= 1) {
            "SignalEventDraft can set at most one entry_source enum token"
        }
    }

    companion object {
        /** Upper bound for clamped durations (30 days in milliseconds) to prevent overflow/outliers. */
        const val MAX_DURATION_MS: Long = 2_592_000_000L

        fun clampDurationMs(durationMs: Long): Long = durationMs.coerceIn(0L, MAX_DURATION_MS)

        fun clampCountValue(countValue: Int): Int = countValue.coerceAtLeast(0)

        fun entrySaved(
            primaryItemType: ItemType,
            entrySource: SignalEntrySource,
            slot: EntrySlot?,
            logDelayMs: Long,
            itemCount: Int,
            hasLocation: Boolean,
            occurredAt: Instant? = null
        ): SignalEventDraft = SignalEventDraft(
            eventType = SignalEventType.ENTRY_SAVED,
            itemType = primaryItemType,
            entrySource = entrySource,
            slot = slot,
            durationMs = clampDurationMs(logDelayMs),
            countValue = clampCountValue(itemCount),
            boolFlag = hasLocation,
            occurredAt = occurredAt
        )

        fun entryEdited(
            primaryItemType: ItemType,
            slot: EntrySlot?,
            itemCount: Int,
            consumedAtChanged: Boolean,
            occurredAt: Instant? = null
        ): SignalEventDraft = SignalEventDraft(
            eventType = SignalEventType.ENTRY_EDITED,
            itemType = primaryItemType,
            slot = slot,
            countValue = clampCountValue(itemCount),
            boolFlag = consumedAtChanged,
            occurredAt = occurredAt
        )

        fun entryDeleted(
            primaryItemType: ItemType,
            slot: EntrySlot?,
            itemCount: Int,
            occurredAt: Instant? = null
        ): SignalEventDraft = SignalEventDraft(
            eventType = SignalEventType.ENTRY_DELETED,
            itemType = primaryItemType,
            slot = slot,
            countValue = clampCountValue(itemCount),
            occurredAt = occurredAt
        )

        fun entryDeleteUndone(
            primaryItemType: ItemType,
            slot: EntrySlot?,
            itemCount: Int,
            occurredAt: Instant? = null
        ): SignalEventDraft = SignalEventDraft(
            eventType = SignalEventType.ENTRY_DELETE_UNDONE,
            itemType = primaryItemType,
            slot = slot,
            countValue = clampCountValue(itemCount),
            occurredAt = occurredAt
        )

        fun reminderFired(slot: MealReminderSlot, exactAlarm: Boolean, occurredAt: Instant? = null): SignalEventDraft =
            SignalEventDraft(
                eventType = SignalEventType.REMINDER_FIRED,
                itemType = ItemType.FOOD,
                slot = slot.toEntrySlot(),
                boolFlag = exactAlarm,
                occurredAt = occurredAt
            )

        fun reminderSuppressed(slot: MealReminderSlot, occurredAt: Instant? = null): SignalEventDraft =
            SignalEventDraft(
                eventType = SignalEventType.REMINDER_SUPPRESSED,
                itemType = ItemType.FOOD,
                slot = slot.toEntrySlot(),
                occurredAt = occurredAt
            )

        fun reminderTapped(slot: MealReminderSlot, occurredAt: Instant? = null): SignalEventDraft = SignalEventDraft(
            eventType = SignalEventType.REMINDER_TAPPED,
            itemType = ItemType.FOOD,
            slot = slot.toEntrySlot(),
            occurredAt = occurredAt
        )

        fun aiPrefillGenerated(
            itemType: ItemType,
            inferenceLatencyMs: Long,
            photosAnalyzed: Int,
            autoPrefill: Boolean,
            occurredAt: Instant? = null
        ): SignalEventDraft = SignalEventDraft(
            eventType = SignalEventType.AI_PREFILL_GENERATED,
            itemType = itemType,
            durationMs = clampDurationMs(inferenceLatencyMs),
            countValue = clampCountValue(photosAnalyzed),
            boolFlag = autoPrefill,
            occurredAt = occurredAt
        )

        fun aiPrefillCancelled(
            itemType: ItemType,
            elapsedMs: Long,
            cancelledByTyping: Boolean,
            occurredAt: Instant? = null
        ): SignalEventDraft = SignalEventDraft(
            eventType = SignalEventType.AI_PREFILL_CANCELLED,
            itemType = itemType,
            durationMs = clampDurationMs(elapsedMs),
            boolFlag = cancelledByTyping,
            occurredAt = occurredAt
        )

        fun aiPrefillOutcome(
            itemType: ItemType,
            outcome: AiPrefillOutcome,
            slot: EntrySlot?,
            autoPrefill: Boolean,
            occurredAt: Instant? = null
        ): SignalEventDraft = SignalEventDraft(
            eventType = SignalEventType.AI_PREFILL_OUTCOME,
            itemType = itemType,
            aiPrefillOutcome = outcome,
            slot = slot,
            boolFlag = autoPrefill,
            occurredAt = occurredAt
        )

        fun aiTypeSuggestionOutcome(
            itemType: ItemType,
            accepted: Boolean,
            occurredAt: Instant? = null
        ): SignalEventDraft = SignalEventDraft(
            eventType = SignalEventType.AI_TYPE_SUGGESTION_OUTCOME,
            itemType = itemType,
            boolFlag = accepted,
            occurredAt = occurredAt
        )

        fun goalCreated(source: GoalCreationSource, targetCount: Int, occurredAt: Instant? = null): SignalEventDraft =
            SignalEventDraft(
                eventType = SignalEventType.GOAL_CREATED,
                goalCreationSource = source,
                countValue = clampCountValue(targetCount),
                occurredAt = occurredAt
            )

        fun goalStatusChanged(action: GoalStatusChangeAction, occurredAt: Instant? = null): SignalEventDraft =
            SignalEventDraft(
                eventType = SignalEventType.GOAL_STATUS_CHANGED,
                goalStatusChangeAction = action,
                occurredAt = occurredAt
            )
    }
}

/**
 * Non-sensitive Signals settings stored in app-private `SharedPreferences` (`morsel_signals_prefs`).
 */
data class SignalsPreferences(
    val actionCollectionEnabled: Boolean = true,
    val selectedWindowDays: Int = DEFAULT_WINDOW_DAYS,
    val lateNightHour: Int = DEFAULT_LATE_NIGHT_HOUR
) {
    fun normalized(): SignalsPreferences = copy(
        selectedWindowDays = normalizeWindowDays(selectedWindowDays),
        lateNightHour = normalizeLateNightHour(lateNightHour)
    )

    companion object {
        val ALLOWED_WINDOW_DAYS: List<Int> = listOf(7, 30, 90)
        const val DEFAULT_WINDOW_DAYS: Int = 30
        const val MIN_LATE_NIGHT_HOUR: Int = 19
        const val MAX_LATE_NIGHT_HOUR: Int = 23
        const val DEFAULT_LATE_NIGHT_HOUR: Int = 21

        fun normalizeWindowDays(days: Int): Int = if (days in ALLOWED_WINDOW_DAYS) days else DEFAULT_WINDOW_DAYS

        fun normalizeLateNightHour(hour: Int): Int =
            if (hour in MIN_LATE_NIGHT_HOUR..MAX_LATE_NIGHT_HOUR) hour else DEFAULT_LATE_NIGHT_HOUR
    }
}
