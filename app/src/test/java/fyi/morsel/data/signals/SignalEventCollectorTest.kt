package fyi.morsel.data.signals

import fyi.morsel.data.EntrySlot
import fyi.morsel.data.ItemType
import fyi.morsel.data.MutableClock
import fyi.morsel.data.RecordingTransactionRunner
import fyi.morsel.data.notifications.MealReminderSlot
import java.io.IOException
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SignalEventCollectorTest {
    private val baseTime = Instant.parse("2026-11-22T18:00:00Z")

    @Test
    fun record_isNoOpWhenActionCollectionDisabled() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val dao = FakeSignalEventDao()
        val prefsStore = InMemorySignalsPreferencesStore(
            SignalsPreferences(actionCollectionEnabled = false)
        )
        val repository = SignalEventRepository(
            signalEventDao = dao,
            transactionRunner = RecordingTransactionRunner(),
            clock = MutableClock(baseTime),
            ioDispatcher = dispatcher
        )
        val collector = DefaultSignalEventCollector(
            scope = this,
            preferencesStore = prefsStore,
            repositoryProvider = { repository },
            ioDispatcher = dispatcher,
            logWarning = { _, _ -> }
        )

        collector.record(
            SignalEventDraft.entrySaved(
                primaryItemType = ItemType.FOOD,
                entrySource = SignalEntrySource.TEXT_FIRST,
                slot = EntrySlot.LUNCH,
                logDelayMs = 60_000L,
                itemCount = 1,
                hasLocation = false
            )
        )
        advanceUntilIdle()

        assertEquals(0, dao.countEvents())
    }

    @Test
    fun record_clampsNegativeAndHugeDurationsAndTriggersPruning() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val dao = FakeSignalEventDao()
        val clock = MutableClock(baseTime)
        val repository = SignalEventRepository(
            signalEventDao = dao,
            transactionRunner = RecordingTransactionRunner(),
            clock = clock,
            zoneIdProvider = { ZoneOffset.UTC },
            ioDispatcher = dispatcher,
            maxAge = Duration.ofDays(365),
            maxRows = 2
        )
        // Seed an expired row that should be pruned opportunistically after a write.
        repository.recordEvent(
            SignalEventDraft.reminderTapped(
                slot = MealReminderSlot.BREAKFAST,
                occurredAt = baseTime.minus(Duration.ofDays(400))
            )
        )

        val collector = DefaultSignalEventCollector(
            scope = this,
            preferencesStore = InMemorySignalsPreferencesStore(),
            repositoryProvider = { repository },
            ioDispatcher = dispatcher,
            logWarning = { _, _ -> }
        )

        collector.record(
            SignalEventDraft(
                eventType = SignalEventType.ENTRY_SAVED,
                itemType = ItemType.FOOD,
                entrySource = SignalEntrySource.CAMERA_FIRST,
                durationMs = -10_000L,
                countValue = 1,
                boolFlag = true
            )
        )
        clock.advance(Duration.ofSeconds(5))
        collector.record(
            SignalEventDraft(
                eventType = SignalEventType.ENTRY_SAVED,
                itemType = ItemType.DRINK,
                entrySource = SignalEntrySource.TEXT_FIRST,
                durationMs = Long.MAX_VALUE,
                countValue = 2,
                boolFlag = false
            )
        )
        advanceUntilIdle()

        val events = repository.getEventsBetween(Instant.EPOCH, baseTime.plusSeconds(60))
        assertEquals(2, events.size)
        assertEquals(0L, events[0].durationMs)
        assertEquals(SignalEventDraft.MAX_DURATION_MS, events[1].durationMs)
    }

    @Test
    fun record_isolatesDatabaseExceptionsWithoutThrowingToCaller() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val dao = FakeSignalEventDao(onInsert = { throw IOException("device locked") })
        val repository = SignalEventRepository(
            signalEventDao = dao,
            transactionRunner = RecordingTransactionRunner(),
            clock = MutableClock(baseTime),
            ioDispatcher = dispatcher
        )
        val warnings = mutableListOf<String>()
        val collector = DefaultSignalEventCollector(
            scope = this,
            preferencesStore = InMemorySignalsPreferencesStore(),
            repositoryProvider = { repository },
            ioDispatcher = dispatcher,
            logWarning = { message, _ -> warnings += message }
        )

        collector.record(SignalEventDraft.reminderFired(MealReminderSlot.DINNER, exactAlarm = true))
        advanceUntilIdle()

        assertEquals(0, dao.countEvents())
        assertEquals(1, warnings.size)
        assertTrue(warnings.single().contains("REMINDER_FIRED"))
    }

    @Test
    fun record_skipsCleanlyWhenStorageIsNotReady() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val dao = FakeSignalEventDao()
        var storageReady = false
        val repository = SignalEventRepository(
            signalEventDao = dao,
            transactionRunner = RecordingTransactionRunner(),
            clock = MutableClock(baseTime),
            ioDispatcher = dispatcher
        )
        val collector = DefaultSignalEventCollector(
            scope = this,
            preferencesStore = InMemorySignalsPreferencesStore(),
            repositoryProvider = { repository },
            isStorageReady = { storageReady },
            ioDispatcher = dispatcher,
            logWarning = { _, _ -> }
        )

        // Must skip while locked / not ready and never buffer for later flush.
        collector.record(SignalEventDraft.reminderSuppressed(MealReminderSlot.BREAKFAST))
        advanceUntilIdle()
        assertEquals(0, dao.countEvents())

        storageReady = true
        collector.record(SignalEventDraft.reminderTapped(MealReminderSlot.BREAKFAST))
        advanceUntilIdle()
        assertEquals(1, dao.countEvents())
        assertEquals(
            SignalEventType.REMINDER_TAPPED,
            repository.getEventsBetween(Instant.EPOCH, baseTime.plusSeconds(60)).single().eventType
        )
    }
}
