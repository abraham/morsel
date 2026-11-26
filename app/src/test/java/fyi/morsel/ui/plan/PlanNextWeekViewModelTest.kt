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
}
