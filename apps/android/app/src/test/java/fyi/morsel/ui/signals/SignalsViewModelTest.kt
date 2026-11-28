package fyi.morsel.ui.signals

import fyi.morsel.data.EntryRepository
import fyi.morsel.data.EntrySlot
import fyi.morsel.data.FakeEntryDao
import fyi.morsel.data.FakeSavedPlaceDao
import fyi.morsel.data.ItemType
import fyi.morsel.data.MutableClock
import fyi.morsel.data.NewItemInput
import fyi.morsel.data.RecordingTransactionRunner
import fyi.morsel.data.SavedPlaceRepository
import fyi.morsel.data.notifications.InMemoryMealReminderStore
import fyi.morsel.data.notifications.MealReminderSlot
import fyi.morsel.data.signals.FakeSignalEventDao
import fyi.morsel.data.signals.InMemorySignalsPreferencesStore
import fyi.morsel.data.signals.SignalEntrySource
import fyi.morsel.data.signals.SignalEventDraft
import fyi.morsel.data.signals.SignalEventRepository
import fyi.morsel.data.signals.SignalsPreferences
import fyi.morsel.ui.MainDispatcherRule
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SignalsViewModelTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val utc = ZoneOffset.UTC
    private val today = LocalDate.of(2026, 11, 22)
    private val now = today.atTime(18, 0).atZone(utc).toInstant()

    @Test
    fun windowSwitching_updatesSnapshotAndPersistsSelectedWindow() = runTest {
        val clock = MutableClock(now, utc)
        val entryDao = FakeEntryDao()
        val txRunner = RecordingTransactionRunner()
        val entryRepo = EntryRepository(entryDao, txRunner, clock)
        val signalDao = FakeSignalEventDao()
        val signalRepo = SignalEventRepository(
            signalEventDao = signalDao,
            transactionRunner = txRunner,
            clock = clock,
            zoneIdProvider = { utc },
            ioDispatcher = UnconfinedTestDispatcher(testScheduler)
        )
        val prefsStore = InMemorySignalsPreferencesStore(SignalsPreferences(selectedWindowDays = 30))

        // One entry inside 7-day window (2 days ago), one inside 30-day window (15 days ago),
        // one inside 90-day window (50 days ago).
        entryRepo.createEntry(
            consumedAt = today.minusDays(2).atTime(12, 0).atZone(utc).toInstant(),
            items = listOf(NewItemInput(ItemType.FOOD, description = "Soup"))
        )
        entryRepo.createEntry(
            consumedAt = today.minusDays(15).atTime(12, 0).atZone(utc).toInstant(),
            items = listOf(NewItemInput(ItemType.FOOD, description = "Salad"))
        )
        entryRepo.createEntry(
            consumedAt = today.minusDays(50).atTime(12, 0).atZone(utc).toInstant(),
            items = listOf(NewItemInput(ItemType.FOOD, description = "Pasta"))
        )

        val viewModel = SignalsViewModel(
            entryRepository = entryRepo,
            signalEventRepository = signalRepo,
            savedPlaceRepository = SavedPlaceRepository(FakeSavedPlaceDao(entryDao), txRunner, clock),
            mealReminderStore = InMemoryMealReminderStore(),
            signalsPreferencesStore = prefsStore,
            clock = clock,
            initialZoneId = utc,
            computationDispatcher = UnconfinedTestDispatcher(testScheduler)
        )
        val collector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            viewModel.uiState.collect {}
        }
        advanceUntilIdle()

        assertFalse(viewModel.uiState.value.isLoading)
        assertTrue(viewModel.uiState.value.hasAnyEntriesEver)
        assertEquals(30, viewModel.uiState.value.preferences.selectedWindowDays)
        assertEquals(2, viewModel.uiState.value.snapshot!!.loggingRhythm!!.activeDays)

        viewModel.selectWindowDays(7)
        advanceUntilIdle()
        assertEquals(7, prefsStore.getPreferences().selectedWindowDays)
        assertEquals(7, viewModel.uiState.value.snapshot!!.windowDays)
        assertEquals(1, viewModel.uiState.value.snapshot!!.loggingRhythm!!.activeDays)

        viewModel.selectWindowDays(90)
        advanceUntilIdle()
        assertEquals(90, prefsStore.getPreferences().selectedWindowDays)
        assertEquals(90, viewModel.uiState.value.snapshot!!.windowDays)
        assertEquals(3, viewModel.uiState.value.snapshot!!.loggingRhythm!!.activeDays)

        collector.cancel()
    }

    @Test
    fun settingsActionsAndClearRecordedActions_updateStateReactivelyWithoutAffectingEntries() = runTest {
        val clock = MutableClock(now, utc)
        val entryDao = FakeEntryDao()
        val txRunner = RecordingTransactionRunner()
        val entryRepo = EntryRepository(entryDao, txRunner, clock)
        val signalDao = FakeSignalEventDao()
        val signalRepo = SignalEventRepository(
            signalEventDao = signalDao,
            transactionRunner = txRunner,
            clock = clock,
            zoneIdProvider = { utc },
            ioDispatcher = UnconfinedTestDispatcher(testScheduler)
        )
        val prefsStore = InMemorySignalsPreferencesStore(
            SignalsPreferences(actionCollectionEnabled = true, selectedWindowDays = 30, lateNightHour = 21)
        )

        // 3 days with food at 8:00 AM and 20:30 (late at 20:00, not late at 21:00).
        for (offset in 0L..2L) {
            val day = today.minusDays(offset)
            entryRepo.createEntry(
                slot = EntrySlot.BREAKFAST,
                consumedAt = day.atTime(8, 0).atZone(utc).toInstant(),
                items = listOf(NewItemInput(ItemType.FOOD, description = "Eggs"))
            )
            entryRepo.createEntry(
                slot = EntrySlot.DINNER,
                consumedAt = day.atTime(20, 30).atZone(utc).toInstant(),
                items = listOf(NewItemInput(ItemType.FOOD, description = "Tacos"))
            )
        }
        // Seed action events so LoggingHabits capture mix & reminders populate.
        repeat(3) { index ->
            signalRepo.recordEvent(
                SignalEventDraft.entrySaved(
                    primaryItemType = ItemType.FOOD,
                    entrySource = SignalEntrySource.CAMERA_FIRST,
                    slot = EntrySlot.DINNER,
                    logDelayMs = 120_000L,
                    itemCount = 1,
                    hasLocation = false,
                    occurredAt = now.minusSeconds(60L * (index + 1))
                )
            )
        }
        signalRepo.recordEvent(
            SignalEventDraft.reminderTapped(MealReminderSlot.DINNER, occurredAt = now.minusSeconds(30))
        )

        val viewModel = SignalsViewModel(
            entryRepository = entryRepo,
            signalEventRepository = signalRepo,
            savedPlaceRepository = SavedPlaceRepository(FakeSavedPlaceDao(entryDao), txRunner, clock),
            mealReminderStore = InMemoryMealReminderStore(),
            signalsPreferencesStore = prefsStore,
            clock = clock,
            initialZoneId = utc,
            computationDispatcher = UnconfinedTestDispatcher(testScheduler)
        )
        val collector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            viewModel.uiState.collect {}
        }
        advanceUntilIdle()

        val initialSnapshot = viewModel.uiState.value.snapshot!!
        assertTrue(initialSnapshot.actionCollectionEnabled)
        assertTrue(initialSnapshot.hasActionEventsInWindow)
        assertEquals(0, initialSnapshot.dailyEatingWindow!!.lateNightFoodDays)
        assertNotNull(initialSnapshot.loggingHabits!!.captureFlowMix)
        assertNotNull(initialSnapshot.loggingHabits.reminderResponsiveness)

        // Adjusting late-night threshold to 20:00 immediately counts all 3 evenings as late nights.
        viewModel.setLateNightHour(20)
        advanceUntilIdle()
        assertEquals(20, prefsStore.getPreferences().lateNightHour)
        assertEquals(3, viewModel.uiState.value.snapshot!!.dailyEatingWindow!!.lateNightFoodDays)

        // Pausing action collection updates preferences & snapshot reactively.
        viewModel.setActionCollectionEnabled(false)
        advanceUntilIdle()
        assertFalse(prefsStore.getPreferences().actionCollectionEnabled)
        assertFalse(viewModel.uiState.value.snapshot!!.actionCollectionEnabled)

        // Clearing recorded actions deletes signal_events while preserving all logged entries.
        viewModel.clearRecordedActions()
        advanceUntilIdle()
        assertFalse(viewModel.uiState.value.isClearingActions)
        assertFalse(viewModel.uiState.value.snapshot!!.hasActionEventsInWindow)
        assertNull(viewModel.uiState.value.snapshot!!.loggingHabits!!.captureFlowMix)
        assertNull(viewModel.uiState.value.snapshot!!.loggingHabits!!.reminderResponsiveness)
        assertEquals(6, viewModel.uiState.value.snapshot!!.loggingRhythm!!.totalEntries)
        assertTrue(signalRepo.getEventsBetween(Instant.EPOCH, now.plusSeconds(60)).isEmpty())

        collector.cancel()
    }
}
