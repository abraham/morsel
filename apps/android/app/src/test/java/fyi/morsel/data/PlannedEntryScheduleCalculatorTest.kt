package fyi.morsel.data

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlannedEntryScheduleCalculatorTest {
    @Test
    fun resolveDates_singleDayReturnsExactDate() {
        val date = LocalDate.of(2026, 11, 22)
        assertEquals(
            listOf(date),
            PlannedEntryScheduleCalculator.resolveDates(PlannedScheduleSpec.SingleDay(date))
        )
    }

    @Test
    fun resolveDates_spanCrossesMonthAndYearBoundaries() {
        val dates = PlannedEntryScheduleCalculator.resolveDates(
            PlannedScheduleSpec.Span(startDate = LocalDate.of(2026, 12, 29), dayCount = 5)
        )
        assertEquals(
            listOf(
                LocalDate.of(2026, 12, 29),
                LocalDate.of(2026, 12, 30),
                LocalDate.of(2026, 12, 31),
                LocalDate.of(2027, 1, 1),
                LocalDate.of(2027, 1, 2)
            ),
            dates
        )
    }

    @Test(expected = IllegalArgumentException::class)
    fun resolveDates_spanRejectsZeroDays() {
        PlannedEntryScheduleCalculator.resolveDates(
            PlannedScheduleSpec.Span(startDate = LocalDate.of(2026, 11, 22), dayCount = 0)
        )
    }

    @Test(expected = IllegalArgumentException::class)
    fun resolveDates_spanRejectsMoreThanMaxBatchDates() {
        PlannedEntryScheduleCalculator.resolveDates(
            PlannedScheduleSpec.Span(
                startDate = LocalDate.of(2026, 11, 22),
                dayCount = PlannedEntryScheduleCalculator.MAX_BATCH_DATES + 1
            )
        )
    }

    @Test
    fun resolveDates_weekdaysSelectsMatchingDaysAcrossTwoWeeks() {
        // 2026-11-22 is a Sunday.
        val dates = PlannedEntryScheduleCalculator.resolveDates(
            PlannedScheduleSpec.Weekdays(
                startDate = LocalDate.of(2026, 11, 22),
                daysOfWeek = setOf(DayOfWeek.MONDAY, DayOfWeek.WEDNESDAY, DayOfWeek.FRIDAY),
                weekCount = 2
            )
        )
        assertEquals(
            listOf(
                LocalDate.of(2026, 11, 23),
                LocalDate.of(2026, 11, 25),
                LocalDate.of(2026, 11, 27),
                LocalDate.of(2026, 11, 30),
                LocalDate.of(2026, 12, 2),
                LocalDate.of(2026, 12, 4)
            ),
            dates
        )
    }

    @Test
    fun resolveDates_weekdaysAllSevenDaysForFourWeeksProduces28DatesWithinCap() {
        val dates = PlannedEntryScheduleCalculator.resolveDates(
            PlannedScheduleSpec.Weekdays(
                startDate = LocalDate.of(2026, 11, 22),
                daysOfWeek = DayOfWeek.entries.toSet(),
                weekCount = 4
            )
        )
        assertEquals(28, dates.size)
        assertEquals(LocalDate.of(2026, 11, 22), dates.first())
        assertEquals(LocalDate.of(2026, 12, 19), dates.last())
    }

    @Test(expected = IllegalArgumentException::class)
    fun resolveDates_weekdaysRejectsEmptyDaySet() {
        PlannedEntryScheduleCalculator.resolveDates(
            PlannedScheduleSpec.Weekdays(
                startDate = LocalDate.of(2026, 11, 22),
                daysOfWeek = emptySet(),
                weekCount = 1
            )
        )
    }

    @Test(expected = IllegalArgumentException::class)
    fun resolveDates_weekdaysRejectsWeekCountOverMax() {
        PlannedEntryScheduleCalculator.resolveDates(
            PlannedScheduleSpec.Weekdays(
                startDate = LocalDate.of(2026, 11, 22),
                daysOfWeek = setOf(DayOfWeek.MONDAY),
                weekCount = 5
            )
        )
    }

    @Test
    fun defaultStartDateForNextDays_startsTodayBeforeOrWithinOneHourOfSlotAndTomorrowAfter() {
        val today = LocalDate.of(2026, 11, 22)
        val tomorrow = LocalDate.of(2026, 11, 23)

        // Default breakfast is 08:00; 1-hour grace cutoff is 09:00.
        assertEquals(
            today,
            PlannedEntryScheduleCalculator.defaultStartDateForNextDays(
                slot = EntrySlot.BREAKFAST,
                slotTime = null,
                now = LocalDateTime.of(today, LocalTime.of(7, 30))
            )
        )
        assertEquals(
            today,
            PlannedEntryScheduleCalculator.defaultStartDateForNextDays(
                slot = EntrySlot.BREAKFAST,
                slotTime = null,
                now = LocalDateTime.of(today, LocalTime.of(9, 0))
            )
        )
        assertEquals(
            tomorrow,
            PlannedEntryScheduleCalculator.defaultStartDateForNextDays(
                slot = EntrySlot.BREAKFAST,
                slotTime = null,
                now = LocalDateTime.of(today, LocalTime.of(9, 1))
            )
        )
        // Custom reminder time overrides slot default.
        assertEquals(
            today,
            PlannedEntryScheduleCalculator.defaultStartDateForNextDays(
                slot = EntrySlot.BREAKFAST,
                slotTime = LocalTime.of(9, 30),
                now = LocalDateTime.of(today, LocalTime.of(10, 15))
            )
        )
    }

    @Test
    fun matchesPlannedItems_comparesTypesAndCaseInsensitiveTrimmedDescriptions() {
        val planned = listOf(
            PlannedEntryItem(
                id = 1,
                plannedEntryId = 10,
                position = 0,
                type = ItemType.FOOD,
                description = "Granola, frozen blueberries, and greek yogurt"
            ),
            PlannedEntryItem(
                id = 2,
                plannedEntryId = 10,
                position = 1,
                type = ItemType.DRINK,
                description = "Black coffee"
            )
        )

        assertTrue(
            PlannedEntryScheduleCalculator.matchesPlannedItems(
                planned,
                listOf(
                    NewItemInput(ItemType.FOOD, description = "  granola, frozen blueberries, and Greek yogurt "),
                    NewItemInput(ItemType.DRINK, description = "BLACK COFFEE")
                )
            )
        )
        assertFalse(
            PlannedEntryScheduleCalculator.matchesPlannedItems(
                planned,
                listOf(
                    NewItemInput(ItemType.FOOD, description = "Granola, frozen blueberries, and greek yogurt"),
                    NewItemInput(ItemType.DRINK, description = "Oat latte")
                )
            )
        )
        assertFalse(
            PlannedEntryScheduleCalculator.matchesPlannedItems(
                planned,
                listOf(
                    NewItemInput(ItemType.FOOD, description = "Granola, frozen blueberries, and greek yogurt")
                )
            )
        )
        assertFalse(
            PlannedEntryScheduleCalculator.matchesPlannedItems(
                planned,
                listOf(
                    NewItemInput(ItemType.FOOD, description = "Granola, frozen blueberries, and greek yogurt"),
                    NewItemInput(ItemType.FOOD, description = "Black coffee")
                )
            )
        )
    }
}
