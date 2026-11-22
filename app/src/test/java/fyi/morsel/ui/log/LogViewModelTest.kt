package fyi.morsel.ui.log

import fyi.morsel.data.FakeItemDao
import fyi.morsel.data.ItemRepository
import fyi.morsel.data.ItemType
import fyi.morsel.data.MutableClock
import fyi.morsel.data.RecordingTransactionRunner
import fyi.morsel.ui.MainDispatcherRule
import fyi.morsel.ui.common.DayHeaderLabel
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
    private lateinit var repository: ItemRepository
    private lateinit var viewModel: LogViewModel

    @Before
    fun setUp() {
        // 2026-11-21 14:00 Chicago (CST, UTC-6) == 2026-11-21T20:00:00Z
        clock = MutableClock(Instant.parse("2026-11-21T20:00:00Z"))
        repository = ItemRepository(FakeItemDao(), RecordingTransactionRunner(), clock)
        viewModel = LogViewModel(
            itemRepository = repository,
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
        assertEquals(LocalDate.of(2026, 11, 21), state.anchorDate)

        collector.cancel()
    }

    @Test
    fun uiState_groupsItemsByLocalDayWithExpectedHeaders() = runTest {
        val collector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            viewModel.uiState.collect {}
        }

        // 2026-11-21 10:00 local (Today)
        repository.createItem(description = "Oatmeal", consumedAt = Instant.parse("2026-11-21T16:00:00Z"))
        // 2026-11-20 22:30 local == 2026-11-21T04:30:00Z (Yesterday in Chicago even though UTC is Nov 21!)
        repository.createItem(description = "Late snack", consumedAt = Instant.parse("2026-11-21T04:30:00Z"))
        // 2026-11-17 12:00 local (Same year)
        repository.createItem(description = "Ramen", consumedAt = Instant.parse("2026-11-17T18:00:00Z"))
        // 2025-12-31 12:00 local (Previous year)
        repository.createItem(description = "New Year Eve soup", consumedAt = Instant.parse("2025-12-31T18:00:00Z"))

        val state = viewModel.uiState.value
        assertEquals(4, state.daySections.size)
        assertEquals(DayHeaderLabel.Today, state.daySections[0].header)
        assertEquals(listOf("Oatmeal"), state.daySections[0].items.map { it.description })

        assertEquals(DayHeaderLabel.Yesterday, state.daySections[1].header)
        assertEquals(listOf("Late snack"), state.daySections[1].items.map { it.description })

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
        repository.createItem(description = "Oatmeal", consumedAt = Instant.parse("2026-11-21T16:00:00Z"))
        assertEquals(DayHeaderLabel.Today, viewModel.uiState.value.daySections.single().header)

        // The app stays open past midnight; headers only change once told the date rolled over.
        clock.advance(Duration.ofHours(12))
        assertEquals(DayHeaderLabel.Today, viewModel.uiState.value.daySections.single().header)
        viewModel.onTimeChanged(chicagoZone)
        val sectionsAfterMidnight = viewModel.uiState.value.daySections
        // Today (Nov 22) appears as an empty anchor above Yesterday (Nov 21).
        assertEquals(2, sectionsAfterMidnight.size)
        assertTrue(sectionsAfterMidnight[0].isToday)
        assertTrue(sectionsAfterMidnight[0].items.isEmpty())
        assertEquals(DayHeaderLabel.Yesterday, sectionsAfterMidnight[1].header)

        // 2026-11-22T08:00Z is 17:00 on Nov 22 in Tokyo, where the item (01:00 Nov 22) is today.
        viewModel.onTimeChanged(ZoneId.of("Asia/Tokyo"))
        val section = viewModel.uiState.value.daySections.single()
        assertEquals(LocalDate.of(2026, 11, 22), section.date)
        assertEquals(DayHeaderLabel.Today, section.header)

        collector.cancel()
    }

    @Test
    fun deleteAndUndo_removesAndRestoresItem() = runTest {
        val collector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            viewModel.uiState.collect {}
        }

        val itemId = repository.createItem(description = "Sourdough toast")
        assertEquals(1, viewModel.uiState.value.daySections.size)

        viewModel.deleteItem(itemId)
        assertTrue(viewModel.uiState.value.daySections.isEmpty())
        assertNotNull(viewModel.uiState.value.pendingUndo)

        viewModel.undoDelete()
        assertEquals(1, viewModel.uiState.value.daySections.size)
        assertEquals("Sourdough toast", viewModel.uiState.value.daySections.first().items.first().description)
        assertNull(viewModel.uiState.value.pendingUndo)

        collector.cancel()
    }

    @Test
    fun dismissUndo_ignoresStaleEventIdAndFinalizesDeletedPhotosOnlyAfterWindow() = runTest {
        val finalizedItems = ArrayList<Long>()
        val vm = LogViewModel(
            itemRepository = repository,
            clock = clock,
            zoneId = chicagoZone,
            locale = Locale.US,
            computationDispatcher = mainDispatcherRule.dispatcher,
            onFinalizeDelete = { item -> finalizedItems.add(item.id) }
        )
        val collector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            vm.uiState.collect {}
        }

        val firstId = repository.createItem(description = "First", photoFileNames = listOf("a.enc"))
        val secondId = repository.createItem(description = "Second", photoFileNames = listOf("b.enc"))

        vm.deleteItem(firstId)
        val firstEventId = vm.uiState.value.pendingUndo!!.eventId
        assertTrue(finalizedItems.isEmpty())

        // Superseding the first undo finalizes the first item's photo deletion.
        vm.deleteItem(secondId)
        val secondEventId = vm.uiState.value.pendingUndo!!.eventId
        assertEquals(listOf(firstId), finalizedItems)

        // Dismissing the stale event ID does not clear or finalize the second item.
        vm.dismissUndo(firstEventId)
        assertEquals(secondEventId, vm.uiState.value.pendingUndo?.eventId)
        assertEquals(listOf(firstId), finalizedItems)

        // Dismissing the active event finalizes the second item.
        vm.dismissUndo(secondEventId)
        assertNull(vm.uiState.value.pendingUndo)
        assertEquals(listOf(firstId, secondId), finalizedItems)

        collector.cancel()
    }

    @Test
    fun typeFilter_appliesAcrossDayWeekAndMonthAndStaysVisibleWhileActive() = runTest {
        val collector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            viewModel.uiState.collect {}
        }

        repository.createItem(type = ItemType.FOOD, description = "Toast")
        assertFalse(viewModel.uiState.value.showTypeFilter)
        assertTrue(viewModel.uiState.value.hasAnyItems)

        val drinkId = repository.createItem(type = ItemType.DRINK, description = "Water")
        assertTrue(viewModel.uiState.value.showTypeFilter)

        viewModel.onFilterChange(ItemType.DRINK)
        val drinkState = viewModel.uiState.value
        assertEquals(ItemType.DRINK, drinkState.selectedFilter)
        assertEquals(listOf("Water"), drinkState.daySections.single().items.map { it.description })
        assertEquals(listOf("Water"), drinkState.weekSections.single().days.single().items.map { it.description })
        val todaySummary = drinkState.monthSections.single().days.first { it.isToday }
        assertEquals(0, todaySummary.foodCount)
        assertEquals(1, todaySummary.drinkCount)

        // Deleting the last drink while filtered to Drinks keeps the filter bar visible so user can clear it.
        viewModel.deleteItem(drinkId)
        assertTrue(viewModel.uiState.value.daySections.isEmpty())
        assertTrue(viewModel.uiState.value.weekSections.isEmpty())
        assertTrue(viewModel.uiState.value.monthSections.isEmpty())
        assertTrue(viewModel.uiState.value.hasAnyItems)
        assertTrue(viewModel.uiState.value.showTypeFilter)

        viewModel.onFilterChange(null)
        assertFalse(viewModel.uiState.value.showTypeFilter)
        assertEquals(listOf("Toast"), viewModel.uiState.value.daySections.single().items.map { it.description })

        collector.cancel()
    }

    @Test
    fun zoomAndJumpToToday_emitAnchoredScrollCommandsAndZoomInOnSecondTodayTap() = runTest {
        val collector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            viewModel.uiState.collect {}
        }
        val olderDate = LocalDate.of(2026, 10, 12)
        repository.createItem(description = "Soup", consumedAt = Instant.parse("2026-10-12T18:00:00Z"))

        viewModel.onZoomLevelChange(CalendarZoomLevel.MONTH, focalDate = olderDate, focalFraction = 0.25f)
        val monthState = viewModel.uiState.value
        assertEquals(CalendarZoomLevel.MONTH, monthState.zoomLevel)
        assertEquals(olderDate, monthState.anchorDate)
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
        assertEquals(olderDate, viewModel.uiState.value.anchorDate)

        collector.cancel()
    }
}
