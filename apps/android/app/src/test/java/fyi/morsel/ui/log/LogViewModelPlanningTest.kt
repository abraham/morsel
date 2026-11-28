package fyi.morsel.ui.log

import fyi.morsel.data.EntryRepository
import fyi.morsel.data.EntrySlot
import fyi.morsel.data.FakeEntryDao
import fyi.morsel.data.FakePlannedEntryDao
import fyi.morsel.data.ItemType
import fyi.morsel.data.MutableClock
import fyi.morsel.data.NewItemInput
import fyi.morsel.data.PlannedEntryRepository
import fyi.morsel.data.PlannedEntryStatus
import fyi.morsel.data.PlannedItemInput
import fyi.morsel.data.RecordingTransactionRunner
import fyi.morsel.ui.MainDispatcherRule
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneOffset
import java.util.Locale
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class LogViewModelPlanningTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private lateinit var clock: MutableClock
    private lateinit var entryDao: FakeEntryDao
    private lateinit var plannedDao: FakePlannedEntryDao
    private lateinit var txRunner: RecordingTransactionRunner
    private lateinit var entryRepository: EntryRepository
    private lateinit var plannedRepository: PlannedEntryRepository
    private lateinit var viewModel: LogViewModel

    private val today = LocalDate.of(2026, 11, 22)

    @Before
    fun setUp() {
        clock = MutableClock(Instant.parse("2026-11-22T12:00:00Z"), ZoneOffset.UTC)
        lateinit var plannedDaoRef: FakePlannedEntryDao
        entryDao = FakeEntryDao(onEntryDeleted = { plannedDaoRef.onLoggedEntryDeleted(it) })
        plannedDao = FakePlannedEntryDao(entryDao).also { plannedDaoRef = it }
        txRunner = RecordingTransactionRunner()
        entryRepository = EntryRepository(entryDao, txRunner, clock)
        plannedRepository = PlannedEntryRepository(plannedDao, entryRepository, txRunner, clock)
        viewModel = LogViewModel(
            entryRepository = entryRepository,
            plannedEntryRepository = plannedRepository,
            clock = clock,
            zoneId = ZoneOffset.UTC,
            locale = Locale.US,
            computationDispatcher = mainDispatcherRule.dispatcher
        )
    }

    private fun TestScope.collectUiState() =
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.uiState.collect() }

    @Test
    fun futurePlannedEntries_projectAboveTodayAcrossDayWeekAndMonthWhileAnchorStaysToday() = runTest {
        collectUiState()
        val nextMonthDate = LocalDate.of(2026, 12, 2)
        val tomorrow = today.plusDays(1)
        val yesterday = today.minusDays(1)
        val twoDaysAgo = today.minusDays(2)

        plannedRepository.createPlannedEntries(
            dates = listOf(twoDaysAgo, yesterday, today, tomorrow, nextMonthDate),
            slot = EntrySlot.BREAKFAST,
            items = listOf(PlannedItemInput(ItemType.FOOD, "Granola and yogurt"))
        )
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertEquals(today, state.anchorDate)
        assertTrue(state.hasAnyItems)

        // Two-days-ago unresolved plan is hidden; future dates appear above today; yesterday remains for catch-up.
        assertEquals(listOf(nextMonthDate, tomorrow, today, yesterday), state.daySections.map { it.date })
        assertTrue(state.daySections[0].isFuture)
        assertTrue(state.daySections[1].isFuture)
        assertFalse(state.daySections[2].isFuture)
        assertTrue(state.daySections[2].isToday)
        assertFalse(state.daySections[3].isFuture)

        // Week view includes future weeks above current week.
        assertTrue(state.weekSections.first().weekStart.isAfter(today))
        assertTrue(state.weekSections.any { it.isCurrentWeek })

        // Month view includes December above November with planned counts.
        assertEquals(listOf(YearMonth.of(2026, 12), YearMonth.of(2026, 11)), state.monthSections.map { it.yearMonth })
        val dec2 = state.monthSections.first().days.first { it.date == nextMonthDate }
        assertEquals(1, dec2.plannedCount)
        assertTrue(dec2.isFuture)
    }

    @Test
    fun oneTapLog_createsLogEntryAndRemovesPlannedCard_andUndoRevertsBothAtomically() = runTest {
        collectUiState()
        val planId = plannedRepository.createPlannedEntries(
            dates = listOf(today),
            slot = EntrySlot.BREAKFAST,
            items = listOf(
                PlannedItemInput(ItemType.FOOD, "Granola and yogurt"),
                PlannedItemInput(ItemType.DRINK, "Black coffee")
            )
        ).plannedEntryIds.single()
        advanceUntilIdle()

        assertEquals(1, viewModel.uiState.value.daySections.single().plannedEntries.size)
        assertTrue(viewModel.uiState.value.daySections.single().entries.isEmpty())

        viewModel.logPlannedEntry(planId)
        advanceUntilIdle()

        val afterLog = viewModel.uiState.value
        val todaySection = afterLog.daySections.single()
        assertTrue(todaySection.plannedEntries.isEmpty())
        assertEquals(1, todaySection.entries.size)
        assertEquals(
            listOf("Granola and yogurt", "Black coffee"),
            todaySection.entries.single().items.map { it.description }
        )
        assertTrue(afterLog.pendingPlanUndo is PendingPlanUndo.LoggedPlannedEntry)

        // Undo reverts both the LogEntry and PlannedEntry atomically.
        viewModel.undoPlanAction()
        advanceUntilIdle()

        val afterUndo = viewModel.uiState.value
        assertNull(afterUndo.pendingPlanUndo)
        assertEquals(1, afterUndo.daySections.single().plannedEntries.size)
        assertTrue(afterUndo.daySections.single().entries.isEmpty())
        assertEquals(PlannedEntryStatus.PLANNED, plannedRepository.getPlannedEntry(planId)!!.status)
    }

    @Test
    fun skipAndDeletePlannedEntry_withUndo_restorePlannedCleanly() = runTest {
        collectUiState()
        val planId = plannedRepository.createPlannedEntries(
            dates = listOf(today),
            slot = EntrySlot.LUNCH,
            items = listOf(PlannedItemInput(ItemType.FOOD, "Chicken bowl"))
        ).plannedEntryIds.single()
        advanceUntilIdle()

        viewModel.skipPlannedEntry(planId)
        advanceUntilIdle()
        assertTrue(viewModel.uiState.value.daySections.isEmpty())
        assertTrue(viewModel.uiState.value.pendingPlanUndo is PendingPlanUndo.SkippedPlannedEntry)

        viewModel.undoPlanAction()
        advanceUntilIdle()
        assertEquals(1, viewModel.uiState.value.daySections.single().plannedEntries.size)

        viewModel.deletePlannedEntry(planId)
        advanceUntilIdle()
        assertNull(plannedRepository.getPlannedEntry(planId))
        assertTrue(viewModel.uiState.value.pendingPlanUndo is PendingPlanUndo.DeletedPlannedEntry)

        viewModel.undoPlanAction()
        advanceUntilIdle()
        assertEquals(1, viewModel.uiState.value.daySections.single().plannedEntries.size)
    }

    @Test
    fun typeFilter_filtersPlannedEntriesToMatchingItemTypes() = runTest {
        collectUiState()
        entryRepository.createEntry(
            slot = EntrySlot.DINNER,
            consumedAt = clock.instant(),
            items = listOf(NewItemInput(ItemType.FOOD, description = "Ramen"))
        )
        plannedRepository.createPlannedEntries(
            dates = listOf(today.plusDays(1)),
            slot = EntrySlot.BREAKFAST,
            items = listOf(
                PlannedItemInput(ItemType.FOOD, "Granola"),
                PlannedItemInput(ItemType.DRINK, "Black coffee")
            )
        )
        advanceUntilIdle()

        assertTrue(viewModel.uiState.value.showTypeFilter)

        viewModel.onFilterChange(ItemType.DRINK)
        advanceUntilIdle()

        val drinkDay = viewModel.uiState.value.daySections.first { it.date == today.plusDays(1) }
        assertEquals(1, drinkDay.plannedEntries.size)
        assertEquals(listOf("Black coffee"), drinkDay.plannedEntries.single().items.map { it.description })
    }
}
