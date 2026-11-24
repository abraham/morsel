package fyi.morsel.data

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MealPlanTextParserTest {
    private val sundayMorning = LocalDateTime.of(2026, 11, 22, 8, 30)
    private val sundayLateNight = LocalDateTime.of(2026, 11, 22, 23, 30)

    @Test
    fun parse_breakfastNext7Days_extractsDescriptionSlotAnd7ConsecutiveDates() {
        val parsed = MealPlanTextParser.parse(
            input = "granola, frozen blueberries, and greek yogurt for breakfast next 7 days",
            now = sundayMorning
        )

        assertEquals(ParseConfidence.HIGH, parsed.confidence)
        assertEquals(EntrySlot.BREAKFAST, parsed.slot)
        assertNull(parsed.plannedTime)
        assertEquals(
            listOf(PlannedEntryItemDraft(ItemType.FOOD, "Granola, frozen blueberries, and greek yogurt")),
            parsed.items
        )
        assertEquals(
            PlannedScheduleSpec.Span(startDate = LocalDate.of(2026, 11, 22), dayCount = 7),
            parsed.schedule
        )
    }

    @Test
    fun parse_goingToBePhrase_stripsConnectorFillerCleanly() {
        val parsed = MealPlanTextParser.parse(
            input = "granola, frozen blueberries, and greek yogurt are going to be breakfast for the next 7 days",
            now = sundayMorning
        )

        assertEquals(ParseConfidence.HIGH, parsed.confidence)
        assertEquals(EntrySlot.BREAKFAST, parsed.slot)
        assertEquals("Granola, frozen blueberries, and greek yogurt", parsed.items.single().description)
        assertEquals(
            PlannedScheduleSpec.Span(startDate = LocalDate.of(2026, 11, 22), dayCount = 7),
            parsed.schedule
        )
    }

    @Test
    fun parse_next7DaysAfterSlotPassed_startsTomorrow() {
        val parsed = MealPlanTextParser.parse(
            input = "oatmeal for breakfast next 7 days",
            now = sundayLateNight
        )

        assertEquals(
            PlannedScheduleSpec.Span(startDate = LocalDate.of(2026, 11, 23), dayCount = 7),
            parsed.schedule
        )
    }

    @Test
    fun parse_weekdayRangeAndExplicitListsAndMultiWeekDuration() {
        val monFri = MealPlanTextParser.parse("chicken salad for lunch Mon-Fri", sundayMorning)
        assertEquals(ParseConfidence.HIGH, monFri.confidence)
        assertEquals("Chicken salad", monFri.items.single().description)
        assertEquals(EntrySlot.LUNCH, monFri.slot)
        assertEquals(
            PlannedScheduleSpec.Weekdays(
                startDate = LocalDate.of(2026, 11, 22),
                daysOfWeek = setOf(
                    DayOfWeek.MONDAY,
                    DayOfWeek.TUESDAY,
                    DayOfWeek.WEDNESDAY,
                    DayOfWeek.THURSDAY,
                    DayOfWeek.FRIDAY
                ),
                weekCount = 1
            ),
            monFri.schedule
        )

        val twoWeeks = MealPlanTextParser.parse("turkey wrap for lunch weekdays for 2 weeks", sundayMorning)
        assertEquals(
            PlannedScheduleSpec.Weekdays(
                startDate = LocalDate.of(2026, 11, 22),
                daysOfWeek = setOf(
                    DayOfWeek.MONDAY,
                    DayOfWeek.TUESDAY,
                    DayOfWeek.WEDNESDAY,
                    DayOfWeek.THURSDAY,
                    DayOfWeek.FRIDAY
                ),
                weekCount = 2
            ),
            twoWeeks.schedule
        )

        val dayList = MealPlanTextParser.parse("protein smoothie for morning snack Mon, Wed, Fri", sundayMorning)
        assertEquals(EntrySlot.MORNING_SNACK, dayList.slot)
        assertEquals("Protein smoothie", dayList.items.single().description)
        assertEquals(
            PlannedScheduleSpec.Weekdays(
                startDate = LocalDate.of(2026, 11, 22),
                daysOfWeek = setOf(DayOfWeek.MONDAY, DayOfWeek.WEDNESDAY, DayOfWeek.FRIDAY),
                weekCount = 1
            ),
            dayList.schedule
        )
    }

    @Test
    fun parse_singleDatesExplicitTimesAndAllFiveSlots() {
        val tomorrowAtTime = MealPlanTextParser.parse("oatmeal tomorrow breakfast at 7:30am", sundayMorning)
        assertEquals(ParseConfidence.HIGH, tomorrowAtTime.confidence)
        assertEquals("Oatmeal", tomorrowAtTime.items.single().description)
        assertEquals(EntrySlot.BREAKFAST, tomorrowAtTime.slot)
        assertEquals(LocalTime.of(7, 30), tomorrowAtTime.plannedTime)
        assertEquals(PlannedScheduleSpec.SingleDay(LocalDate.of(2026, 11, 23)), tomorrowAtTime.schedule)

        val fridayDinner = MealPlanTextParser.parse("pasta for dinner Friday at 18:30", sundayMorning)
        assertEquals(ParseConfidence.HIGH, fridayDinner.confidence)
        assertEquals("Pasta", fridayDinner.items.single().description)
        assertEquals(EntrySlot.DINNER, fridayDinner.slot)
        assertEquals(LocalTime.of(18, 30), fridayDinner.plannedTime)
        assertEquals(PlannedScheduleSpec.SingleDay(LocalDate.of(2026, 11, 27)), fridayDinner.schedule)

        val afternoonSnack = MealPlanTextParser.parse("apple and almonds for afternoon snack today", sundayMorning)
        assertEquals(EntrySlot.AFTERNOON_SNACK, afternoonSnack.slot)
        assertEquals("Apple and almonds", afternoonSnack.items.single().description)
        assertEquals(PlannedScheduleSpec.SingleDay(LocalDate.of(2026, 11, 22)), afternoonSnack.schedule)

        val supperAlias = MealPlanTextParser.parse("ramen for supper tomorrow", sundayMorning)
        assertEquals(EntrySlot.DINNER, supperAlias.slot)
        assertEquals("Ramen", supperAlias.items.single().description)
        assertEquals(ItemType.FOOD, supperAlias.items.single().type)
    }

    @Test
    fun parse_infersDrinkItemTypeOnlyForDrinkOnlyDescriptions() {
        val coffee = MealPlanTextParser.parse("black coffee every weekday at 8am", sundayMorning)
        assertEquals(ParseConfidence.PARTIAL, coffee.confidence)
        assertEquals("Black coffee", coffee.items.single().description)
        assertEquals(ItemType.DRINK, coffee.items.single().type)
        assertEquals(LocalTime.of(8, 0), coffee.plannedTime)

        val sparkling = MealPlanTextParser.parse("sparkling water for afternoon snack today", sundayMorning)
        assertEquals(ItemType.DRINK, sparkling.items.single().type)

        val mixed = MealPlanTextParser.parse("oatmeal and black coffee for breakfast tomorrow", sundayMorning)
        assertEquals(ItemType.FOOD, mixed.items.single().type)
    }

    @Test
    fun parse_capsBatchAt30DaysAndReturnsLowOnAmbiguousInput() {
        val capped = MealPlanTextParser.parse("toast for breakfast next 90 days", sundayMorning)
        assertEquals(
            PlannedScheduleSpec.Span(startDate = LocalDate.of(2026, 11, 22), dayCount = 30),
            capped.schedule
        )

        val ambiguous = MealPlanTextParser.parse("maybe something healthy soon", sundayMorning)
        assertEquals(ParseConfidence.LOW, ambiguous.confidence)
        assertNull(ambiguous.slot)
        assertNull(ambiguous.schedule)
        assertNull(ambiguous.plannedTime)

        val blank = MealPlanTextParser.parse("   ", sundayMorning)
        assertEquals(ParseConfidence.LOW, blank.confidence)
        assertTrue(blank.items.isEmpty())
    }
}
