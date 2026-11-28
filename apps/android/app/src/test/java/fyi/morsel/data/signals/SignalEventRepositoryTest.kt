package fyi.morsel.data.signals

import fyi.morsel.data.EntrySlot
import fyi.morsel.data.ItemType
import fyi.morsel.data.MutableClock
import fyi.morsel.data.RecordingTransactionRunner
import fyi.morsel.data.db.SignalEventEntity
import fyi.morsel.data.notifications.MealReminderSlot
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SignalEventRepositoryTest {
    private val baseTime = Instant.parse("2026-11-22T18:00:00Z")

    @Test
    fun recordAndQueryBetween_roundTripsAllTypedFieldsAndClampsOutliers() = runTest {
        val dao = FakeSignalEventDao()
        val clock = MutableClock(baseTime)
        val repository = SignalEventRepository(
            signalEventDao = dao,
            transactionRunner = RecordingTransactionRunner(),
            clock = clock,
            zoneIdProvider = { ZoneId.of("America/Chicago") },
            ioDispatcher = UnconfinedTestDispatcher(testScheduler)
        )

        repository.recordEvent(
            SignalEventDraft.entrySaved(
                primaryItemType = ItemType.FOOD,
                entrySource = SignalEntrySource.CAMERA_FIRST,
                slot = EntrySlot.LUNCH,
                logDelayMs = -5_000L,
                itemCount = -2,
                hasLocation = true
            )
        )
        clock.advance(Duration.ofMinutes(1))
        repository.recordEvent(
            SignalEventDraft(
                eventType = SignalEventType.ENTRY_SAVED,
                itemType = ItemType.DRINK,
                entrySource = SignalEntrySource.NOTIFICATION_DEEP_LINK,
                slot = EntrySlot.DINNER,
                durationMs = SignalEventDraft.MAX_DURATION_MS + 999_999L,
                countValue = 3,
                boolFlag = false
            )
        )
        clock.advance(Duration.ofMinutes(1))
        repository.recordEvent(
            SignalEventDraft.aiPrefillOutcome(
                itemType = ItemType.FOOD,
                outcome = AiPrefillOutcome.AI_EDITED,
                slot = EntrySlot.DINNER,
                autoPrefill = true
            )
        )
        clock.advance(Duration.ofMinutes(1))
        repository.recordEvent(
            SignalEventDraft.reminderFired(
                slot = MealReminderSlot.BREAKFAST,
                exactAlarm = true
            )
        )

        val events = repository.observeEventsBetween(
            startInclusive = baseTime,
            endInclusive = baseTime.plus(Duration.ofMinutes(5))
        ).first()
        assertEquals(4, events.size)

        val savedNegative = events[0]
        assertEquals(SignalEventType.ENTRY_SAVED, savedNegative.eventType)
        assertEquals(-360, savedNegative.utcOffsetMinutes)
        assertEquals(ItemType.FOOD, savedNegative.itemType)
        assertEquals(SignalEntrySource.CAMERA_FIRST, savedNegative.entrySource)
        assertNull(savedNegative.aiPrefillOutcome)
        assertEquals(EntrySlot.LUNCH, savedNegative.slot)
        assertEquals(0L, savedNegative.durationMs)
        assertEquals(0, savedNegative.countValue)
        assertEquals(true, savedNegative.boolFlag)

        val savedCapped = events[1]
        assertEquals(SignalEventDraft.MAX_DURATION_MS, savedCapped.durationMs)
        assertEquals(SignalEntrySource.NOTIFICATION_DEEP_LINK, savedCapped.entrySource)
        assertEquals(3, savedCapped.countValue)
        assertEquals(false, savedCapped.boolFlag)

        val aiOutcome = events[2]
        assertEquals(SignalEventType.AI_PREFILL_OUTCOME, aiOutcome.eventType)
        assertNull(aiOutcome.entrySource)
        assertEquals(AiPrefillOutcome.AI_EDITED, aiOutcome.aiPrefillOutcome)
        assertEquals(true, aiOutcome.boolFlag)

        val reminder = events[3]
        assertEquals(SignalEventType.REMINDER_FIRED, reminder.eventType)
        assertEquals(ItemType.FOOD, reminder.itemType)
        assertEquals(EntrySlot.BREAKFAST, reminder.slot)
        assertEquals(true, reminder.boolFlag)
    }

    @Test
    fun getEventsBetween_ignoresUnknownEventTypeAndUnknownNullableTokens() = runTest {
        val dao = FakeSignalEventDao()
        dao.insertEvent(
            SignalEventEntity(
                eventType = "FUTURE_EVENT_V9",
                occurredAt = baseTime.toEpochMilli(),
                utcOffsetMinutes = 0
            )
        )
        dao.insertEvent(
            SignalEventEntity(
                eventType = SignalEventType.ENTRY_SAVED.name,
                occurredAt = baseTime.plusSeconds(10).toEpochMilli(),
                utcOffsetMinutes = 0,
                itemType = "UNKNOWN_TYPE",
                entrySource = "FUTURE_SOURCE",
                slotId = "UNKNOWN_SLOT"
            )
        )
        val repository = SignalEventRepository(
            signalEventDao = dao,
            transactionRunner = RecordingTransactionRunner(),
            clock = MutableClock(baseTime),
            ioDispatcher = UnconfinedTestDispatcher(testScheduler)
        )

        val events = repository.getEventsBetween(baseTime, baseTime.plusSeconds(60))
        assertEquals(1, events.size)
        assertEquals(SignalEventType.ENTRY_SAVED, events.single().eventType)
        assertNull(events.single().itemType)
        assertNull(events.single().entrySource)
        assertNull(events.single().aiPrefillOutcome)
        assertNull(events.single().slot)
    }

    @Test
    fun pruneNow_enforces365DayAgeLimitAndRollingRowCap() = runTest {
        val dao = FakeSignalEventDao()
        val clock = MutableClock(baseTime)
        val txRunner = RecordingTransactionRunner()
        val repository = SignalEventRepository(
            signalEventDao = dao,
            transactionRunner = txRunner,
            clock = clock,
            zoneIdProvider = { ZoneOffset.UTC },
            ioDispatcher = UnconfinedTestDispatcher(testScheduler),
            maxAge = Duration.ofDays(365),
            maxRows = 3
        )

        // Two expired rows (> 365 days old).
        repository.recordEvent(
            SignalEventDraft.reminderTapped(
                slot = MealReminderSlot.BREAKFAST,
                occurredAt = baseTime.minus(Duration.ofDays(400))
            )
        )
        repository.recordEvent(
            SignalEventDraft.reminderTapped(
                slot = MealReminderSlot.LUNCH,
                occurredAt = baseTime.minus(Duration.ofDays(366))
            )
        )
        // Five fresh rows -> cap of 3 keeps only the 3 most recent.
        repeat(5) { index ->
            repository.recordEvent(
                SignalEventDraft.reminderTapped(
                    slot = MealReminderSlot.DINNER,
                    occurredAt = baseTime.minus(Duration.ofDays(10L - index))
                )
            )
        }

        val deleted = repository.pruneNow()
        assertEquals(4, deleted)
        assertEquals(1, txRunner.transactionCount)

        val remaining = repository.getEventsBetween(
            Instant.EPOCH,
            baseTime.plus(Duration.ofDays(1))
        )
        assertEquals(
            listOf(
                baseTime.minus(Duration.ofDays(8)),
                baseTime.minus(Duration.ofDays(7)),
                baseTime.minus(Duration.ofDays(6))
            ),
            remaining.map { it.occurredAt }
        )
    }

    @Test
    fun pruneIfDue_throttlesToOncePer24HoursAndClearAllEmptiesTable() = runTest {
        val dao = FakeSignalEventDao()
        val clock = MutableClock(baseTime)
        val txRunner = RecordingTransactionRunner()
        val repository = SignalEventRepository(
            signalEventDao = dao,
            transactionRunner = txRunner,
            clock = clock,
            ioDispatcher = UnconfinedTestDispatcher(testScheduler),
            maxRows = 2,
            pruneInterval = Duration.ofHours(24)
        )

        repeat(3) { index ->
            repository.recordEvent(
                SignalEventDraft.reminderSuppressed(
                    slot = MealReminderSlot.LUNCH,
                    occurredAt = baseTime.minusSeconds(30L - index)
                )
            )
        }

        // First prune runs and drops 1 excess row.
        assertEquals(1, repository.pruneIfDue())
        assertEquals(1, txRunner.transactionCount)

        // Adding another row within 24h does not prune again yet.
        clock.advance(Duration.ofHours(12))
        repository.recordEvent(SignalEventDraft.reminderSuppressed(slot = MealReminderSlot.DINNER))
        assertEquals(0, repository.pruneIfDue())
        assertEquals(1, txRunner.transactionCount)
        assertEquals(3, dao.countEvents())

        // After 24h total has elapsed, pruneIfDue runs again.
        clock.advance(Duration.ofHours(12))
        assertEquals(1, repository.pruneIfDue())
        assertEquals(2, txRunner.transactionCount)
        assertEquals(2, dao.countEvents())

        // clearAll removes all remaining rows.
        assertEquals(2, repository.clearAll())
        assertTrue(repository.getEventsBetween(Instant.EPOCH, baseTime.plus(Duration.ofDays(2))).isEmpty())
    }
}
