package fyi.morsel.ui.log

import androidx.compose.foundation.lazy.LazyListState
import fyi.morsel.ui.common.DayHeaderLabel
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.YearMonth
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LogCalendarViewportTest {
    private val today = LocalDate.of(2026, 11, 21)

    @Test
    fun resolveDateAtIndex_returnsDaySectionDateOrNullWhenOutOfBounds() {
        val yesterday = today.minusDays(1)
        val uiState = LogUiState(
            today = today,
            zoomLevel = CalendarZoomLevel.DAY,
            daySections = listOf(
                daySection(today, isToday = true),
                daySection(yesterday, isToday = false)
            )
        )

        assertEquals(today, resolveDateAtIndex(uiState, 0))
        assertEquals(yesterday, resolveDateAtIndex(uiState, 1))
        assertNull(resolveDateAtIndex(uiState, -1))
        assertNull(resolveDateAtIndex(uiState, 2))
    }

    @Test
    fun resolveDateAtIndex_inWeekZoom_prefersFirstDayAndFallsBackToWeekStart() {
        val week1Start = LocalDate.of(2026, 11, 15)
        val week1FirstEntryDay = LocalDate.of(2026, 11, 18)
        val week2Start = LocalDate.of(2026, 11, 8)
        val uiState = LogUiState(
            today = today,
            zoomLevel = CalendarZoomLevel.WEEK,
            weekSections = listOf(
                CalendarWeekSection(
                    weekStart = week1Start,
                    weekEnd = week1Start.plusDays(6),
                    isCurrentWeek = true,
                    days = listOf(
                        CalendarWeekDay(
                            date = week1FirstEntryDay,
                            isToday = false,
                            entries = emptyList()
                        )
                    )
                ),
                CalendarWeekSection(
                    weekStart = week2Start,
                    weekEnd = week2Start.plusDays(6),
                    isCurrentWeek = false,
                    days = emptyList()
                )
            )
        )

        assertEquals(week1FirstEntryDay, resolveDateAtIndex(uiState, 0))
        assertEquals(week2Start, resolveDateAtIndex(uiState, 1))
        assertNull(resolveDateAtIndex(uiState, 2))
    }

    @Test
    fun resolveDateAtIndex_inMonthZoom_returnsTodayForCurrentMonthAndFirstDayOtherwise() {
        val currentMonth = YearMonth.of(2026, 11)
        val previousMonth = YearMonth.of(2026, 10)
        val uiState = LogUiState(
            today = today,
            zoomLevel = CalendarZoomLevel.MONTH,
            monthSections = listOf(
                CalendarMonthSection(
                    yearMonth = currentMonth,
                    firstDayOfWeek = DayOfWeek.SUNDAY,
                    leadingEmptyCells = 0,
                    days = emptyList()
                ),
                CalendarMonthSection(
                    yearMonth = previousMonth,
                    firstDayOfWeek = DayOfWeek.SUNDAY,
                    leadingEmptyCells = 4,
                    days = emptyList()
                )
            )
        )

        assertEquals(today, resolveDateAtIndex(uiState, 0))
        assertEquals(LocalDate.of(2026, 10, 1), resolveDateAtIndex(uiState, 1))
        assertNull(resolveDateAtIndex(uiState, 2))
    }

    @Test
    fun resolveFocalAnchor_whenLayoutInfoHasNoVisibleItems_fallsBackToFirstVisibleDateOrToday() {
        val targetDate = LocalDate.of(2026, 11, 19)
        val populatedState = LogUiState(
            today = today,
            zoomLevel = CalendarZoomLevel.DAY,
            daySections = listOf(daySection(targetDate, isToday = false))
        )
        val emptyState = LogUiState(today = today, zoomLevel = CalendarZoomLevel.DAY)
        val listState = LazyListState()

        assertEquals(
            PinchFocalAnchor(date = targetDate, viewportFraction = 0f),
            resolveFocalAnchor(populatedState, listState, centroidY = 240f)
        )
        assertEquals(
            PinchFocalAnchor(date = today, viewportFraction = 0f),
            resolveFocalAnchor(emptyState, listState, centroidY = 240f)
        )
    }

    private fun daySection(date: LocalDate, isToday: Boolean) = CalendarDaySection(
        date = date,
        header = if (isToday) DayHeaderLabel.Today else DayHeaderLabel.Yesterday,
        isToday = isToday,
        showMonthHeader = false,
        yearMonth = YearMonth.from(date),
        entries = emptyList()
    )
}
