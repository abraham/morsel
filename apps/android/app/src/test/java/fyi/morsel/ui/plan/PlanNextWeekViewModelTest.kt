package fyi.morsel.ui.plan

import fyi.morsel.data.EntryRepository
import fyi.morsel.data.EntrySlot
import fyi.morsel.data.FakeEntryDao
import fyi.morsel.data.FakePlannedEntryDao
import fyi.morsel.data.ItemType
import fyi.morsel.data.MutableClock
import fyi.morsel.data.NewItemInput
import fyi.morsel.data.PlannedEntryRepository
import fyi.morsel.data.PlannedItemInput
import fyi.morsel.data.RecordingTransactionRunner
import fyi.morsel.data.WeekSlotSeedSource
import fyi.morsel.data.balance.MealBalanceEngine
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneOffset
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PlanNextWeekViewModelTest {
    private val testDispatcher = StandardTestDispatcher()
    private val utc = ZoneOffset.UTC
    private val now = Instant.parse("2026-11-26T12:00:00Z") // Thu Nov 26, 2026
    private lateinit var clock: MutableClock
    private lateinit var entryRepository: EntryRepository
    private lateinit var plannedRepository: PlannedEntryRepository

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        clock = MutableClock(now, utc)
        val entryDao = FakeEntryDao()
        val plannedDao = FakePlannedEntryDao(entryDao)
        val txRunner = RecordingTransactionRunner()
        entryRepository = EntryRepository(entryDao, txRunner, clock, plannedEntryDao = plannedDao)
        plannedRepository = PlannedEntryRepository(plannedDao, entryRepository, txRunner, clock)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun seedsFromPreviousWeekSupportsRepeatSwapClearUndoBaseSwitchAndAtomicSave() = runTest(testDispatcher) {
        // Locale.UK uses Monday as firstDayOfWeek -> next week is Mon Nov 30 .. Sun Dec 6.
        val prevMon = LocalDate.of(2026, 11, 23)
        val prevTue = LocalDate.of(2026, 11, 24)
        entryRepository.createEntry(
            slot = EntrySlot.BREAKFAST,
            consumedAt = prevMon.atTime(8, 0).atZone(utc).toInstant(),
            items = listOf(NewItemInput(ItemType.FOOD, description = "Oatmeal and berries")),
            zoneId = utc
        )
        entryRepository.createEntry(
            slot = EntrySlot.DINNER,
            consumedAt = prevTue.atTime(18, 30).atZone(utc).toInstant(),
            items = listOf(NewItemInput(ItemType.FOOD, description = "Salmon, brown rice, and broccoli")),
            zoneId = utc
        )

        val viewModel = PlanNextWeekViewModel(
            initialTargetWeekStartIso = null,
            entryRepository = entryRepository,
            plannedEntryRepository = plannedRepository,
            mealBalanceEngine = MealBalanceEngine(computationDispatcher = testDispatcher),
            clock = clock,
            zoneId = utc,
            locale = Locale.UK,
            computationDispatcher = testDispatcher
        )

        advanceUntilIdle()

        val mon = LocalDate.of(2026, 11, 30)
        val tue = LocalDate.of(2026, 12, 1)
        val wed = LocalDate.of(2026, 12, 2)
        val thu = LocalDate.of(2026, 12, 3)

        val initial = viewModel.uiState.value
        assertFalse(initial.isLoading)
        assertEquals(mon, initial.targetWeekStart)
        assertTrue(initial.hasUnsavedChanges)
        assertEquals(2, initial.plannedSlotCount)
        assertEquals(
            "Oatmeal and berries",
            initial.draft.days[0].slots[EntrySlot.BREAKFAST]!!.items.single().description
        )
        // Live Meal Balance computed for seeded salmon dinner.
        assertNotNull(initial.slotBalances[WeekSlotKey(tue, EntrySlot.DINNER)])
        assertNotNull(initial.dayBalances[tue])

        // Edit Monday breakfast and repeat onto Tue + Wed.
        viewModel.onSaveSlotEdits(
            date = mon,
            slot = EntrySlot.BREAKFAST,
            items = listOf(PlannedItemInput(ItemType.FOOD, "Overnight oats")),
            plannedTime = LocalTime.of(7, 45),
            repeatDates = setOf(tue, wed)
        )
        advanceUntilIdle()
        assertEquals(
            "Overnight oats",
            viewModel.uiState.value.draft.days[0].slots[EntrySlot.BREAKFAST]!!.items.single().description
        )
        assertEquals(
            "Overnight oats",
            viewModel.uiState.value.draft.days[1].slots[EntrySlot.BREAKFAST]!!.items.single().description
        )
        assertEquals(
            "Overnight oats",
            viewModel.uiState.value.draft.days[2].slots[EntrySlot.BREAKFAST]!!.items.single().description
        )
        assertEquals(
            WeekSlotSeedSource.USER_EDITED,
            viewModel.uiState.value.draft.days[2].slots[EntrySlot.BREAKFAST]!!.source
        )

        // Swap Tuesday Dinner onto Thursday Dinner (empty).
        viewModel.onStartSwap(tue, EntrySlot.DINNER)
        assertEquals(WeekSlotKey(tue, EntrySlot.DINNER), viewModel.uiState.value.swapOrigin)
        assertTrue(viewModel.onCompleteSwap(thu, EntrySlot.DINNER))
        assertNull(viewModel.uiState.value.swapOrigin)
        assertTrue(viewModel.uiState.value.draft.days[1].slots[EntrySlot.DINNER]!!.isEmpty)
        assertEquals(
            "Salmon, brown rice, and broccoli",
            viewModel.uiState.value.draft.days[3].slots[EntrySlot.DINNER]!!.items.single().description
        )

        // Clear Wednesday breakfast and undo it.
        viewModel.onClearSlot(wed, EntrySlot.BREAKFAST)
        assertTrue(viewModel.uiState.value.draft.days[2].slots[EntrySlot.BREAKFAST]!!.isEmpty)
        assertNotNull(viewModel.uiState.value.pendingClearUndo)
        viewModel.onUndoSlotClear()
        assertEquals(
            "Overnight oats",
            viewModel.uiState.value.draft.days[2].slots[EntrySlot.BREAKFAST]!!.items.single().description
        )

        // Switching base to blank clears editable slots, and switching back to last week restores the seed.
        viewModel.onSelectBaseSource(null)
        assertEquals(0, viewModel.uiState.value.plannedSlotCount)
        viewModel.onSelectBaseSource(1)
        assertEquals(2, viewModel.uiState.value.plannedSlotCount)

        // Re-apply edits, repeat, swap, and save atomically.
        viewModel.onSaveSlotEdits(
            date = mon,
            slot = EntrySlot.BREAKFAST,
            items = listOf(PlannedItemInput(ItemType.FOOD, "Overnight oats")),
            plannedTime = LocalTime.of(7, 45),
            repeatDates = setOf(tue, wed)
        )
        viewModel.onStartSwap(tue, EntrySlot.DINNER)
        assertTrue(viewModel.onCompleteSwap(thu, EntrySlot.DINNER))

        // Save atomically persists all 4 planned slots in the target week.
        viewModel.save()
        advanceUntilIdle()

        val event = viewModel.events.first() as PlanNextWeekEvent.Saved
        assertEquals(4, event.result.savedCount)
        assertEquals(
            "Overnight oats",
            plannedRepository.getNextPlannedForDateAndSlot(mon, EntrySlot.BREAKFAST)!!.items.single().description
        )
        assertEquals(
            "Salmon, brown rice, and broccoli",
            plannedRepository.getNextPlannedForDateAndSlot(thu, EntrySlot.DINNER)!!.items.single().description
        )
        assertNull(plannedRepository.getNextPlannedForDateAndSlot(tue, EntrySlot.DINNER))
    }

    private fun TestScope.loadedViewModel(): PlanNextWeekViewModel {
        val viewModel = PlanNextWeekViewModel(
            initialTargetWeekStartIso = null,
            entryRepository = entryRepository,
            plannedEntryRepository = plannedRepository,
            clock = clock,
            zoneId = utc,
            locale = Locale.UK,
            computationDispatcher = testDispatcher
        )
        advanceUntilIdle()
        return viewModel
    }

    @Test
    fun startDateChange_plansSevenDaysFromThatDateAndSavesOnlyThose() = runTest(testDispatcher) {
        // Today is Thu Nov 26, so a Saturday start takes its meals from Sat Nov 21 onwards.
        val sat = LocalDate.of(2026, 11, 28)
        for ((date, meal) in listOf(sat.minusWeeks(1) to "Pancakes", sat.minusDays(5) to "Oatmeal")) {
            entryRepository.createEntry(
                slot = EntrySlot.BREAKFAST,
                consumedAt = date.atTime(8, 0).atZone(utc).toInstant(),
                items = listOf(NewItemInput(ItemType.FOOD, description = meal)),
                zoneId = utc
            )
        }
        plannedRepository.createPlannedEntries(
            dates = listOf(sat.minusDays(1), sat.plusDays(7)),
            slot = EntrySlot.DINNER,
            items = listOf(PlannedItemInput(ItemType.FOOD, "Pizza"))
        )
        val viewModel = loadedViewModel()

        viewModel.onStartDateChange(sat)

        val state = viewModel.uiState.value
        assertEquals(sat, state.targetWeekStart)
        assertEquals((0L..6L).map(sat::plusDays), state.draft.days.map { it.date })
        assertEquals(
            listOf(sat to "Pancakes", sat.plusDays(2) to "Oatmeal", sat.plusDays(6) to "Pizza"),
            state.draft.editablePopulatedSlots.map { it.date to it.items.single().description }
        )

        viewModel.save()
        advanceUntilIdle()
        assertNotNull(plannedRepository.getNextPlannedForDateAndSlot(sat, EntrySlot.BREAKFAST))
        // Plans on the days right before and after the 7 planned ones stay.
        assertNotNull(plannedRepository.getNextPlannedForDateAndSlot(sat.minusDays(1), EntrySlot.DINNER))
        assertNotNull(plannedRepository.getNextPlannedForDateAndSlot(sat.plusDays(7), EntrySlot.DINNER))
    }

    @Test
    fun steppingWeeks_keepsChosenWeekdayWithinTheAllowedRange() = runTest(testDispatcher) {
        val sat = LocalDate.of(2026, 11, 28)
        val viewModel = loadedViewModel()
        viewModel.onStartDateChange(sat)

        // Nov 21 – 27 still includes today, and only today and tomorrow can be planned.
        viewModel.onStepTargetWeek(-1)
        val earliest = viewModel.uiState.value
        assertEquals(sat.minusWeeks(1), earliest.targetWeekStart)
        assertEquals(
            listOf(LocalDate.of(2026, 11, 26), LocalDate.of(2026, 11, 27)),
            earliest.draft.days.filter { it.isEditable }.map { it.date }
        )
        assertFalse(earliest.canStepBack)
        viewModel.onStepTargetWeek(-1)
        assertEquals(sat.minusWeeks(1), viewModel.uiState.value.targetWeekStart)

        // The latest possible start is Mon Dec 21, so Sat Dec 19 is the last Saturday.
        repeat(6) { viewModel.onStepTargetWeek(1) }
        assertEquals(LocalDate.of(2026, 12, 19), viewModel.uiState.value.targetWeekStart)
        assertFalse(viewModel.uiState.value.canStepForward)

        viewModel.onStartDateChange(LocalDate.of(2026, 11, 1))
        assertEquals(LocalDate.of(2026, 11, 26), viewModel.uiState.value.targetWeekStart)
        viewModel.onStartDateChange(LocalDate.of(2027, 2, 1))
        assertEquals(viewModel.uiState.value.latestStartDate, viewModel.uiState.value.targetWeekStart)
    }
}
