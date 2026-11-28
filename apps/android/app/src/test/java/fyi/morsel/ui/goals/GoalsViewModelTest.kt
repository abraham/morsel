package fyi.morsel.ui.goals

import fyi.morsel.data.EntryRepository
import fyi.morsel.data.FakeEntryDao
import fyi.morsel.data.MutableClock
import fyi.morsel.data.NewItemInput
import fyi.morsel.data.Preparation
import fyi.morsel.data.RecordingTransactionRunner
import fyi.morsel.data.goals.FakeGoalDao
import fyi.morsel.data.goals.GoalRepository
import fyi.morsel.data.goals.GoalStarterTemplates
import fyi.morsel.data.goals.GoalStatus
import fyi.morsel.data.notifications.InMemoryMealReminderStore
import fyi.morsel.data.signals.GoalCreationSource
import fyi.morsel.data.signals.GoalStatusChangeAction
import fyi.morsel.data.signals.RecordingSignalEventCollector
import fyi.morsel.data.signals.SignalEventType
import fyi.morsel.ui.MainDispatcherRule
import java.time.Instant
import java.time.ZoneOffset
import java.util.Locale
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class GoalsViewModelTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    @Test
    fun templateCreationPinCapPauseDeleteUndo_updateStateAndRecordSignals() = runTest {
        val clock = MutableClock(Instant.parse("2026-11-22T12:00:00Z"), ZoneOffset.UTC)
        val txRunner = RecordingTransactionRunner()
        val entryRepo = EntryRepository(FakeEntryDao(), txRunner, clock)
        val goalRepo = GoalRepository(FakeGoalDao(), txRunner, clock)
        val signals = RecordingSignalEventCollector()

        entryRepo.createEntry(
            items = listOf(NewItemInput(preparation = Preparation.DINING_OUT, description = "Ramen"))
        )

        val viewModel = GoalsViewModel(
            goalRepository = goalRepo,
            entryRepository = entryRepo,
            mealReminderStore = InMemoryMealReminderStore(),
            signalEventCollector = signals,
            clock = clock,
            initialZoneId = ZoneOffset.UTC,
            initialLocale = Locale.US,
            computationDispatcher = UnconfinedTestDispatcher(testScheduler)
        )
        val collector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            viewModel.uiState.collect {}
        }
        advanceUntilIdle()
        assertTrue(viewModel.uiState.value.isEmpty)

        // Create all starter templates.
        val templateCount = GoalStarterTemplates.ALL.size
        GoalStarterTemplates.ALL.forEach(viewModel::createFromTemplate)
        advanceUntilIdle()
        assertEquals(templateCount, viewModel.uiState.value.activeGoals.size)
        assertEquals(
            1,
            viewModel.uiState.value.activeGoals.first {
                Preparation.DINING_OUT in it.goal.preparations
            }.currentPeriod.actualCount
        )

        // Pin 3 goals succeeds; 4th triggers pinLimitReached.
        val ids = viewModel.uiState.value.activeGoals.map { it.goal.id }
        viewModel.togglePinned(ids[0], true)
        viewModel.togglePinned(ids[1], true)
        viewModel.togglePinned(ids[2], true)
        advanceUntilIdle()
        assertFalse(viewModel.uiState.value.pinLimitReached)

        viewModel.togglePinned(ids[3], true)
        advanceUntilIdle()
        assertTrue(viewModel.uiState.value.pinLimitReached)

        // Pause moves goal to pausedAndCompletedGoals and emits PAUSED signal.
        viewModel.setStatus(ids[0], GoalStatus.PAUSED)
        advanceUntilIdle()
        assertEquals(templateCount - 1, viewModel.uiState.value.activeGoals.size)
        assertEquals(1, viewModel.uiState.value.pausedAndCompletedGoals.size)

        // Delete & Undo restores cleanly.
        viewModel.deleteGoal(ids[1])
        advanceUntilIdle()
        assertEquals(templateCount - 2, viewModel.uiState.value.activeGoals.size)
        viewModel.undoDelete()
        advanceUntilIdle()
        assertEquals(templateCount - 1, viewModel.uiState.value.activeGoals.size)

        assertTrue(
            signals.recorded.any {
                it.eventType == SignalEventType.GOAL_CREATED && it.goalCreationSource == GoalCreationSource.TEMPLATE
            }
        )
        assertTrue(
            signals.recorded.any {
                it.eventType == SignalEventType.GOAL_STATUS_CHANGED &&
                    it.goalStatusChangeAction == GoalStatusChangeAction.PAUSED
            }
        )
        assertTrue(
            signals.recorded.any {
                it.eventType == SignalEventType.GOAL_STATUS_CHANGED &&
                    it.goalStatusChangeAction == GoalStatusChangeAction.DELETED
            }
        )

        collector.cancel()
    }
}
