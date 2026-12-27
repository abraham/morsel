package fyi.morsel.ui.log

import fyi.morsel.data.EntryRepository
import fyi.morsel.data.EntrySlot
import fyi.morsel.data.FakeEntryDao
import fyi.morsel.data.ItemType
import fyi.morsel.data.MutableClock
import fyi.morsel.data.NewItemInput
import fyi.morsel.data.RecordingTransactionRunner
import fyi.morsel.data.goals.FakeGoalDao
import fyi.morsel.data.goals.GoalCategory
import fyi.morsel.data.goals.GoalInput
import fyi.morsel.data.goals.GoalOperator
import fyi.morsel.data.goals.GoalPeriod
import fyi.morsel.data.goals.GoalRepository
import fyi.morsel.data.goals.GoalTargetUnit
import fyi.morsel.data.signals.RecordingSignalEventCollector
import fyi.morsel.data.signals.SignalEventType
import fyi.morsel.ui.MainDispatcherRule
import fyi.morsel.ui.common.DayHeaderLabel
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.util.Locale
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class LogViewModelTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val chicagoZone = ZoneId.of("America/Chicago")
    private lateinit var clock: MutableClock
    private lateinit var repository: EntryRepository
    private lateinit var viewModel: LogViewModel

    @Before
    fun setUp() {
        // 2026-11-21 14:00 Chicago (CST, UTC-6) == 2026-11-21T20:00:00Z
        clock = MutableClock(Instant.parse("2026-11-21T20:00:00Z"), chicagoZone)
        repository = EntryRepository(FakeEntryDao(), RecordingTransactionRunner(), clock)
        viewModel = LogViewModel(
            entryRepository = repository,
            clock = clock,
            zoneId = chicagoZone,
            locale = Locale.US,
            computationDispatcher = mainDispatcherRule.dispatcher
        )
    }

    @Test
    fun coldStart_alwaysStartsInDayViewAnchoredOnToday() = runTest {
        val collector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            viewModel.uiState.collect {}
        }

        val state = viewModel.uiState.value
        assertEquals(CalendarZoomLevel.DAY, state.zoomLevel)
        assertEquals(LocalDate.of(2026, 11, 21), state.today)

        viewModel.onZoomLevelChange(CalendarZoomLevel.WEEK)
        assertEquals(LocalDate.of(2026, 11, 21), viewModel.uiState.value.scrollCommand?.targetDate)

        collector.cancel()
    }

    @Test
    fun uiState_groupsEntriesByLocalDayWithExpectedHeaders() = runTest {
        val collector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            viewModel.uiState.collect {}
        }

        // 2026-11-21 10:00 local (Today)
        repository.createEntry(
            consumedAt = Instant.parse("2026-11-21T16:00:00Z"),
            items = listOf(NewItemInput(description = "Oatmeal"))
        )
        // 2026-11-20 22:30 local == 2026-11-21T04:30:00Z (Yesterday in Chicago even though UTC is Nov 21!)
        repository.createEntry(
            consumedAt = Instant.parse("2026-11-21T04:30:00Z"),
            items = listOf(NewItemInput(description = "Late snack"))
        )
        // 2026-11-17 12:00 local (Same year)
        repository.createEntry(
            consumedAt = Instant.parse("2026-11-17T18:00:00Z"),
            items = listOf(NewItemInput(description = "Ramen"))
        )
        // 2025-12-31 12:00 local (Previous year)
        repository.createEntry(
            consumedAt = Instant.parse("2025-12-31T18:00:00Z"),
            items = listOf(NewItemInput(description = "New Year Eve soup"))
        )

        val state = viewModel.uiState.value
        assertEquals(4, state.daySections.size)
        assertEquals(DayHeaderLabel.Today, state.daySections[0].header)
        assertEquals(listOf("Oatmeal"), state.daySections[0].entries.flatMap { it.items }.map { it.description })

        assertEquals(DayHeaderLabel.Yesterday, state.daySections[1].header)
        assertEquals(listOf("Late snack"), state.daySections[1].entries.flatMap { it.items }.map { it.description })

        assertEquals(DayHeaderLabel.Date(LocalDate.of(2026, 11, 17), includeYear = false), state.daySections[2].header)
        assertEquals(DayHeaderLabel.Date(LocalDate.of(2025, 12, 31), includeYear = true), state.daySections[3].header)
        assertTrue(state.daySections[3].showMonthHeader)
        assertEquals(12, state.monthSections.size)
        assertEquals(YearMonth.of(2026, 11), state.monthSections.first().yearMonth)
        assertEquals(YearMonth.of(2025, 12), state.monthSections.last().yearMonth)

        collector.cancel()
    }

    @Test
    fun onTimeChanged_refreshesDayHeadersAfterMidnightAndTimeZoneChanges() = runTest {
        val collector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            viewModel.uiState.collect {}
        }
        // 2026-11-21 10:00 Chicago
        repository.createEntry(
            consumedAt = Instant.parse("2026-11-21T16:00:00Z"),
            items = listOf(NewItemInput(description = "Oatmeal"))
        )
        assertEquals(DayHeaderLabel.Today, viewModel.uiState.value.daySections.single().header)

        // 2026-11-21T20:00Z is already 05:00 on Nov 22 in Tokyo; today updates to Nov 22 while the Chicago entry
        // stays anchored on its stored localDate (Nov 21, now Yesterday) instead of jumping days.
        viewModel.onTimeChanged(ZoneId.of("Asia/Tokyo"))
        val sectionsInTokyo = viewModel.uiState.value.daySections
        assertEquals(2, sectionsInTokyo.size)
        assertEquals(LocalDate.of(2026, 11, 22), sectionsInTokyo[0].date)
        assertEquals(DayHeaderLabel.Today, sectionsInTokyo[0].header)
        assertTrue(sectionsInTokyo[0].entries.isEmpty())
        assertEquals(LocalDate.of(2026, 11, 21), sectionsInTokyo[1].date)
        assertEquals(DayHeaderLabel.Yesterday, sectionsInTokyo[1].header)
        assertEquals(listOf("Oatmeal"), sectionsInTokyo[1].entries.flatMap { it.items }.map { it.description })

        // Back in Chicago, staying open past midnight refreshes headers once told the date rolled over.
        viewModel.onTimeChanged(chicagoZone)
        assertEquals(DayHeaderLabel.Today, viewModel.uiState.value.daySections.single().header)
        clock.advance(Duration.ofHours(12))
        assertEquals(DayHeaderLabel.Today, viewModel.uiState.value.daySections.single().header)
        viewModel.onTimeChanged(chicagoZone)
        val sectionsAfterMidnight = viewModel.uiState.value.daySections
        // Today (Nov 22) appears as an empty anchor above Yesterday (Nov 21).
        assertEquals(2, sectionsAfterMidnight.size)
        assertTrue(sectionsAfterMidnight[0].isToday)
        assertTrue(sectionsAfterMidnight[0].entries.isEmpty())
        assertEquals(DayHeaderLabel.Yesterday, sectionsAfterMidnight[1].header)

        collector.cancel()
    }

    @Test
    fun deleteAndUndo_removesAndRestoresEntry() = runTest {
        val collector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            viewModel.uiState.collect {}
        }

        val entryId = repository.createEntry(items = listOf(NewItemInput(description = "Sourdough toast")))
        assertEquals(1, viewModel.uiState.value.daySections.size)

        viewModel.deleteEntry(entryId)
        assertTrue(viewModel.uiState.value.daySections.isEmpty())
        assertNotNull(viewModel.uiState.value.pendingUndo)

        viewModel.undoDelete()
        assertEquals(1, viewModel.uiState.value.daySections.size)
        assertEquals(
            "Sourdough toast",
            viewModel.uiState.value.daySections.first().entries.first().items.first().description
        )
        assertNull(viewModel.uiState.value.pendingUndo)

        collector.cancel()
    }

    @Test
    fun dismissUndo_ignoresStaleEventIdAndFinalizesDeletedPhotosOnlyAfterWindow() = runTest {
        val finalizedEntries = ArrayList<Long>()
        val vm = LogViewModel(
            entryRepository = repository,
            clock = clock,
            zoneId = chicagoZone,
            locale = Locale.US,
            computationDispatcher = mainDispatcherRule.dispatcher,
            onFinalizeDelete = { entry -> finalizedEntries.add(entry.id) }
        )
        val collector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            vm.uiState.collect {}
        }

        val firstId = repository.createEntry(
            items = listOf(NewItemInput(description = "First", photoFileNames = listOf("a.enc")))
        )
        val secondId = repository.createEntry(
            items = listOf(NewItemInput(description = "Second", photoFileNames = listOf("b.enc")))
        )

        vm.deleteEntry(firstId)
        val firstEventId = vm.uiState.value.pendingUndo!!.eventId
        assertTrue(finalizedEntries.isEmpty())

        // Superseding the first undo finalizes the first entry's photo deletion.
        vm.deleteEntry(secondId)
        val secondEventId = vm.uiState.value.pendingUndo!!.eventId
        assertEquals(listOf(firstId), finalizedEntries)

        // Dismissing the stale event ID does not clear or finalize the second entry.
        vm.dismissUndo(firstEventId)
        assertEquals(secondEventId, vm.uiState.value.pendingUndo?.eventId)
        assertEquals(listOf(firstId), finalizedEntries)

        // Dismissing the active event finalizes the second entry.
        vm.dismissUndo(secondEventId)
        assertNull(vm.uiState.value.pendingUndo)
        assertEquals(listOf(firstId, secondId), finalizedEntries)

        collector.cancel()
    }

    @Test
    fun typeFilter_filtersMixedEntriesAcrossDayWeekAndMonthAndStaysVisibleWhileActive() = runTest {
        val collector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            viewModel.uiState.collect {}
        }

        repository.createEntry(
            slot = EntrySlot.BREAKFAST,
            items = listOf(NewItemInput(type = ItemType.FOOD, description = "Toast"))
        )
        assertFalse(viewModel.uiState.value.showTypeFilter)
        assertTrue(viewModel.uiState.value.hasAnyItems)

        val mixedId = repository.createEntry(
            slot = EntrySlot.LUNCH,
            items = listOf(
                NewItemInput(type = ItemType.FOOD, description = "Salad"),
                NewItemInput(type = ItemType.DRINK, description = "Water")
            )
        )
        assertTrue(viewModel.uiState.value.showTypeFilter)

        viewModel.onFilterChange(ItemType.DRINK)
        val drinkState = viewModel.uiState.value
        assertEquals(ItemType.DRINK, drinkState.selectedFilter)
        assertEquals(
            listOf("Water"),
            drinkState.daySections.single().entries.flatMap { it.items }.map { it.description }
        )
        assertEquals(
            listOf("Water"),
            drinkState.weekSections.single().days.single().entries.flatMap { it.items }.map { it.description }
        )
        val todaySummary = drinkState.monthSections.single().days.first { it.isToday }
        assertEquals(0, todaySummary.foodCount)
        assertEquals(1, todaySummary.drinkCount)

        // Deleting the entry containing the last drink while filtered to Drinks keeps the filter bar visible.
        viewModel.deleteEntry(mixedId)
        assertTrue(viewModel.uiState.value.daySections.isEmpty())
        assertTrue(viewModel.uiState.value.weekSections.isEmpty())
        assertTrue(viewModel.uiState.value.monthSections.isEmpty())
        assertTrue(viewModel.uiState.value.hasAnyItems)
        assertTrue(viewModel.uiState.value.showTypeFilter)

        viewModel.onFilterChange(null)
        assertFalse(viewModel.uiState.value.showTypeFilter)
        assertEquals(
            listOf("Toast"),
            viewModel.uiState.value.daySections.single().entries.flatMap { it.items }.map { it.description }
        )

        collector.cancel()
    }

    @Test
    fun zoomAndJumpToToday_emitAnchoredScrollCommandsAndZoomInOnSecondTodayTap() = runTest {
        val collector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            viewModel.uiState.collect {}
        }
        val olderDate = LocalDate.of(2026, 10, 12)
        repository.createEntry(
            consumedAt = Instant.parse("2026-10-12T18:00:00Z"),
            items = listOf(NewItemInput(description = "Soup"))
        )

        viewModel.onZoomLevelChange(CalendarZoomLevel.MONTH, focalDate = olderDate, focalFraction = 0.25f)
        val monthState = viewModel.uiState.value
        assertEquals(CalendarZoomLevel.MONTH, monthState.zoomLevel)
        assertEquals(CalendarZoomLevel.MONTH, monthState.scrollCommand?.level)
        assertEquals(olderDate, monthState.scrollCommand?.targetDate)
        assertEquals(0.25f, monthState.scrollCommand?.focalFraction)

        // First Today tap while Today is off-screen stays in Month view and scrolls to Today.
        viewModel.onJumpToToday(isTodayVisible = false)
        assertEquals(CalendarZoomLevel.MONTH, viewModel.uiState.value.zoomLevel)
        assertEquals(LocalDate.of(2026, 11, 21), viewModel.uiState.value.scrollCommand?.targetDate)

        // Tapping Today again when Today's month is already visible zooms into Day view on Today.
        viewModel.onJumpToToday(isTodayVisible = true)
        assertEquals(CalendarZoomLevel.DAY, viewModel.uiState.value.zoomLevel)
        assertEquals(LocalDate.of(2026, 11, 21), viewModel.uiState.value.scrollCommand?.targetDate)

        // Opening a specific date switches directly to Day view anchored on that date.
        viewModel.onZoomLevelChange(CalendarZoomLevel.WEEK)
        viewModel.onOpenDateInDayView(olderDate)
        assertEquals(CalendarZoomLevel.DAY, viewModel.uiState.value.zoomLevel)
        assertEquals(olderDate, viewModel.uiState.value.scrollCommand?.targetDate)

        collector.cancel()
    }

    @Test
    fun scrollingAndZooming_doNotReprojectLogButZoomAnchorsOnScrolledDate() = runTest {
        var projections = 0
        // Every projection reads the clock to resolve "now".
        val countingClock = object : Clock() {
            override fun getZone(): ZoneId = clock.zone
            override fun withZone(zone: ZoneId): Clock = clock.withZone(zone)
            override fun instant(): Instant = clock.instant().also { projections += 1 }
        }
        val vm = LogViewModel(
            entryRepository = repository,
            clock = countingClock,
            zoneId = chicagoZone,
            locale = Locale.US,
            computationDispatcher = mainDispatcherRule.dispatcher
        )
        val collector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            vm.uiState.collect {}
        }
        val olderDate = LocalDate.of(2026, 10, 12)
        repository.createEntry(
            consumedAt = Instant.parse("2026-10-12T18:00:00Z"),
            items = listOf(NewItemInput(description = "Soup"))
        )

        assertTrue(projections > 0)
        projections = 0
        vm.onAnchorDateChange(LocalDate.of(2026, 10, 13))
        vm.onAnchorDateChange(olderDate)
        vm.onZoomLevelChange(CalendarZoomLevel.WEEK)
        assertEquals(0, projections)
        assertEquals(CalendarZoomLevel.WEEK, vm.uiState.value.zoomLevel)
        assertEquals(olderDate, vm.uiState.value.scrollCommand?.targetDate)

        collector.cancel()
    }

    @Test
    fun deleteAndUndo_recordEntryDeletedAndEntryDeleteUndoneSignals() = runTest {
        val signals = RecordingSignalEventCollector()
        val vm = LogViewModel(
            entryRepository = repository,
            clock = clock,
            zoneId = chicagoZone,
            locale = Locale.US,
            computationDispatcher = UnconfinedTestDispatcher(testScheduler),
            signalEventCollector = signals
        )
        val entryId = repository.createEntry(
            slot = EntrySlot.LUNCH,
            items = listOf(
                NewItemInput(type = ItemType.FOOD, description = "Soup"),
                NewItemInput(type = ItemType.DRINK, description = "Tea")
            )
        )

        vm.deleteEntry(entryId)
        vm.undoDelete()

        assertEquals(
            listOf(SignalEventType.ENTRY_DELETED, SignalEventType.ENTRY_DELETE_UNDONE),
            signals.recorded.map { it.eventType }
        )
        assertEquals(ItemType.FOOD, signals.recorded[0].itemType)
        assertEquals(EntrySlot.LUNCH, signals.recorded[0].slot)
        assertEquals(2, signals.recorded[0].countValue)
        assertEquals(2, signals.recorded[1].countValue)
    }

    @Test
    fun externalGoalDelete_exposesPendingGoalUndoAndRestoresOnUndo() = runTest {
        val txRunner = RecordingTransactionRunner()
        val goalRepo = GoalRepository(FakeGoalDao(), txRunner, clock)
        val vm = LogViewModel(
            entryRepository = repository,
            goalRepository = goalRepo,
            clock = clock,
            zoneId = chicagoZone,
            locale = Locale.US,
            computationDispatcher = UnconfinedTestDispatcher(testScheduler)
        )
        val collector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            vm.uiState.collect {}
        }

        val goalId = goalRepo.createGoal(
            GoalInput(
                title = "Eat breakfast 5 days/week",
                category = GoalCategory.MEAL_SLOT_CONSISTENCY,
                operator = GoalOperator.AT_LEAST,
                targetCount = 5,
                targetUnit = GoalTargetUnit.DAYS,
                period = GoalPeriod.WEEKLY,
                slot = EntrySlot.BREAKFAST,
                startDate = LocalDate.of(2026, 11, 21),
                pinnedToHome = true
            )
        )
        assertEquals(1, vm.uiState.value.pinnedGoals.size)

        val deleted = goalRepo.deleteGoal(goalId)!!
        vm.onGoalDeletedExternally(deleted)

        val pending = vm.uiState.value.pendingGoalUndo
        assertNotNull(pending)
        assertEquals(deleted.id, pending!!.goal.id)
        assertTrue(vm.uiState.value.pinnedGoals.isEmpty())

        // Dismissing a stale event ID keeps the active goal undo intact.
        vm.dismissGoalUndo(pending.eventId + 99)
        assertNotNull(vm.uiState.value.pendingGoalUndo)

        // Undo restores the deleted pinned goal back to LogUiState.
        vm.undoGoalDelete()
        assertNull(vm.uiState.value.pendingGoalUndo)
        assertEquals(1, vm.uiState.value.pinnedGoals.size)
        assertEquals(deleted.title, vm.uiState.value.pinnedGoals.single().goal.title)

        // Dismissing the matching event ID clears pendingGoalUndo without restoring.
        val restoredId = vm.uiState.value.pinnedGoals.single().goal.id
        val deletedAgain = goalRepo.deleteGoal(restoredId)!!
        vm.onGoalDeletedExternally(deletedAgain)
        val secondPending = vm.uiState.value.pendingGoalUndo!!
        vm.dismissGoalUndo(secondPending.eventId)
        assertNull(vm.uiState.value.pendingGoalUndo)
        assertTrue(vm.uiState.value.pinnedGoals.isEmpty())

        collector.cancel()
    }
}
