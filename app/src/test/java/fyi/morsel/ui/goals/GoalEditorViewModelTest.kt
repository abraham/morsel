package fyi.morsel.ui.goals

import fyi.morsel.data.EntryRepository
import fyi.morsel.data.FakeEntryDao
import fyi.morsel.data.ItemType
import fyi.morsel.data.MutableClock
import fyi.morsel.data.NewItemInput
import fyi.morsel.data.ParseConfidence
import fyi.morsel.data.Preparation
import fyi.morsel.data.RecordingTransactionRunner
import fyi.morsel.data.ai.GoalAiParseResult
import fyi.morsel.data.ai.GoalAiParser
import fyi.morsel.data.goals.FakeGoalDao
import fyi.morsel.data.goals.GoalCategory
import fyi.morsel.data.goals.GoalInput
import fyi.morsel.data.goals.GoalOperator
import fyi.morsel.data.goals.GoalPeriod
import fyi.morsel.data.goals.GoalRepository
import fyi.morsel.data.goals.GoalTargetUnit
import fyi.morsel.data.goals.ParsedGoalDraft
import fyi.morsel.data.notifications.InMemoryMealReminderStore
import fyi.morsel.data.signals.GoalCreationSource
import fyi.morsel.data.signals.RecordingSignalEventCollector
import fyi.morsel.data.signals.SignalEventType
import fyi.morsel.ui.MainDispatcherRule
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class GoalEditorViewModelTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val today = LocalDate.of(2026, 11, 22)
    private val now = Instant.parse("2026-11-22T12:00:00Z")

    @Test
    fun quickInputBaselinePreviewAndOptionalAiParse_populateFormWithoutAutoSaving() = runTest {
        val clock = MutableClock(now, ZoneOffset.UTC)
        val txRunner = RecordingTransactionRunner()
        val entryRepo = EntryRepository(FakeEntryDao(), txRunner, clock)
        val goalRepo = GoalRepository(FakeGoalDao(), txRunner, clock)
        val signals = RecordingSignalEventCollector()

        // Seed 8 days of dining-out entries so 28-day baseline populates (8 / 4 = 2.0/week).
        for (offset in 0L..7L) {
            entryRepo.createEntry(
                consumedAt = today.minusDays(offset).atTime(18, 0).atZone(ZoneOffset.UTC).toInstant(),
                items = listOf(
                    NewItemInput(ItemType.FOOD, preparation = Preparation.DINING_OUT, description = "Dinner")
                )
            )
        }

        val fakeAi = object : GoalAiParser {
            override suspend fun isAvailable(): Boolean = true
            override suspend fun parse(input: String, today: LocalDate): GoalAiParseResult = GoalAiParseResult.Success(
                ParsedGoalDraft(
                    input = GoalInput(
                        title = "Coffee at most once per day",
                        category = GoalCategory.KEYWORD_FREQUENCY,
                        operator = GoalOperator.AT_MOST,
                        targetCount = 1,
                        targetUnit = GoalTargetUnit.ITEMS,
                        period = GoalPeriod.DAILY,
                        keyword = "coffee",
                        itemTypeFilter = ItemType.DRINK,
                        startDate = today
                    ),
                    confidence = ParseConfidence.HIGH
                )
            )
        }

        val viewModel = GoalEditorViewModel(
            goalId = null,
            goalRepository = goalRepo,
            entryRepository = entryRepo,
            mealReminderStore = InMemoryMealReminderStore(),
            goalAiParser = fakeAi,
            signalEventCollector = signals,
            clock = clock,
            zoneId = ZoneOffset.UTC,
            computationDispatcher = UnconfinedTestDispatcher(testScheduler)
        )
        advanceUntilIdle()

        assertTrue(viewModel.uiState.value.canParseWithAi)
        assertNotNull(viewModel.uiState.value.baseline)
        assertEquals(2.0f, viewModel.uiState.value.baseline!!.averagePerPeriod, 0.01f)

        // Tier 1 deterministic quick input populates form without auto-saving.
        viewModel.onQuickInputChange("eat out at most twice per week")
        viewModel.applyQuickInput()
        advanceUntilIdle()
        assertEquals(GoalCategory.PREPARATION, viewModel.uiState.value.category)
        assertEquals(2, viewModel.uiState.value.targetCount)
        assertTrue(goalRepo.observeAllGoals().first().isEmpty())

        // Meal timing drift tolerance setter clamps and persists.
        viewModel.onCategoryChange(GoalCategory.MEAL_SLOT_CONSISTENCY)
        viewModel.onMaxDriftMinutesChange(30)
        assertEquals(30, viewModel.uiState.value.maxDriftMinutes)

        // Tier 2 Gemma AI parse populates form for review without auto-saving.
        viewModel.onQuickInputChange("limit my daily caffeine coffee")
        viewModel.parseWithGemma()
        advanceUntilIdle()
        assertEquals(GoalCategory.KEYWORD_FREQUENCY, viewModel.uiState.value.category)
        assertEquals("coffee", viewModel.uiState.value.keyword)
        assertTrue(goalRepo.observeAllGoals().first().isEmpty())

        // Explicit Save persists and emits GOAL_CREATED with QUICK_INPUT_AI.
        viewModel.save()
        assertEquals(GoalEditorEvent.Saved, viewModel.events.first())
        assertEquals(1, goalRepo.observeAllGoals().first().size)
        val signal = signals.recorded.single()
        assertEquals(SignalEventType.GOAL_CREATED, signal.eventType)
        assertEquals(GoalCreationSource.QUICK_INPUT_AI, signal.goalCreationSource)
        assertEquals(1, signal.countValue)
    }

    @Test
    fun hasUnsavedChanges_tracksDirtyStateInCreateAndEditModesAndClearsOnRevertOrPause() = runTest {
        val clock = MutableClock(now, ZoneOffset.UTC)
        val txRunner = RecordingTransactionRunner()
        val entryRepo = EntryRepository(FakeEntryDao(), txRunner, clock)
        val goalRepo = GoalRepository(FakeGoalDao(), txRunner, clock)

        // Create mode starts clean.
        val createVm = GoalEditorViewModel(
            goalId = null,
            goalRepository = goalRepo,
            entryRepository = entryRepo,
            mealReminderStore = InMemoryMealReminderStore(),
            clock = clock,
            zoneId = ZoneOffset.UTC,
            computationDispatcher = UnconfinedTestDispatcher(testScheduler)
        )
        advanceUntilIdle()
        assertFalse(createVm.uiState.value.hasUnsavedChanges)

        // Typing quick input marks dirty; clearing it returns to clean.
        createVm.onQuickInputChange("coffee once a day")
        assertTrue(createVm.uiState.value.hasUnsavedChanges)
        createVm.onQuickInputChange("")
        assertFalse(createVm.uiState.value.hasUnsavedChanges)

        // Changing target count marks dirty; reverting returns to clean.
        createVm.onTargetCountChange(4)
        assertTrue(createVm.uiState.value.hasUnsavedChanges)
        createVm.onTargetCountChange(2)
        assertFalse(createVm.uiState.value.hasUnsavedChanges)

        // Edit mode starts clean once loaded, does not go dirty on immediate pause/resume, and tracks field edits.
        val goalId = goalRepo.createGoal(
            GoalInput(
                title = "Homemade dinners",
                category = GoalCategory.PREPARATION,
                operator = GoalOperator.AT_LEAST,
                targetCount = 4,
                targetUnit = GoalTargetUnit.ENTRIES,
                period = GoalPeriod.WEEKLY,
                preparations = setOf(Preparation.HOMEMADE),
                startDate = today,
                pinnedToHome = true
            )
        )
        val editVm = GoalEditorViewModel(
            goalId = goalId,
            goalRepository = goalRepo,
            entryRepository = entryRepo,
            mealReminderStore = InMemoryMealReminderStore(),
            clock = clock,
            zoneId = ZoneOffset.UTC,
            computationDispatcher = UnconfinedTestDispatcher(testScheduler)
        )
        advanceUntilIdle()
        assertFalse(editVm.uiState.value.hasUnsavedChanges)

        // Pausing persists immediately, so the form stays clean.
        editVm.togglePauseResume()
        advanceUntilIdle()
        assertFalse(editVm.uiState.value.hasUnsavedChanges)

        // Editing motivation note marks dirty; reverting restores clean state.
        editVm.onMotivationNoteChange("Cook more at home")
        assertTrue(editVm.uiState.value.hasUnsavedChanges)
        editVm.onMotivationNoteChange("")
        assertFalse(editVm.uiState.value.hasUnsavedChanges)
    }
}
