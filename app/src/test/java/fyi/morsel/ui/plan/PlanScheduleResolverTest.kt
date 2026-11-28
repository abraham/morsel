package fyi.morsel.ui.plan

import fyi.morsel.data.EntrySlot
import fyi.morsel.data.ItemType
import fyi.morsel.data.ParseConfidence
import fyi.morsel.data.ParsedMealPlanDraft
import fyi.morsel.data.PlannedEntryRepository
import fyi.morsel.data.PlannedEntryScheduleCalculator
import fyi.morsel.data.PlannedItemInput
import fyi.morsel.data.PlannedScheduleSpec
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlanScheduleResolverTest {
    private val monday = LocalDate.of(2026, 11, 23)

    @Test
    fun resolveDates_handlesEditModeSpanWeekdaysAndEmptyWeekdays() {
        assertEquals(
            listOf(monday),
            PlanScheduleResolver.resolveDates(
                isEditMode = true,
                mode = PlanScheduleMode.SPAN,
                startDate = monday,
                dayCount = 5,
                selectedWeekdays = PlanMealUiState.DEFAULT_WEEKDAYS,
                weekCount = 2
            )
        )

        assertEquals(
            listOf(monday, monday.plusDays(1), monday.plusDays(2)),
            PlanScheduleResolver.resolveDates(
                isEditMode = false,
                mode = PlanScheduleMode.SPAN,
                startDate = monday,
                dayCount = 3,
                selectedWeekdays = emptySet(),
                weekCount = 1
            )
        )

        assertEquals(
            emptyList<LocalDate>(),
            PlanScheduleResolver.resolveDates(
                isEditMode = false,
                mode = PlanScheduleMode.WEEKDAYS,
                startDate = monday,
                dayCount = 1,
                selectedWeekdays = emptySet(),
                weekCount = 1
            )
        )

        val weekdays = PlanScheduleResolver.resolveDates(
            isEditMode = false,
            mode = PlanScheduleMode.WEEKDAYS,
            startDate = monday,
            dayCount = 1,
            selectedWeekdays = setOf(DayOfWeek.MONDAY, DayOfWeek.WEDNESDAY),
            weekCount = 2
        )
        assertEquals(
            listOf(monday, monday.plusDays(2), monday.plusDays(7), monday.plusDays(9)),
            weekdays
        )
    }

    @Test
    fun applyParsedSchedule_mapsEachSpecAndPreservesCurrentOnNull() {
        val currentWeekdays = setOf(DayOfWeek.TUESDAY)

        val unchanged = PlanScheduleResolver.applyParsedSchedule(
            schedule = null,
            currentMode = PlanScheduleMode.SPAN,
            currentStartDate = monday,
            currentDayCount = 4,
            currentWeekdays = currentWeekdays,
            currentWeekCount = 2
        )
        assertEquals(
            ResolvedPlanSchedule(PlanScheduleMode.SPAN, monday, 4, currentWeekdays, 2),
            unchanged
        )

        val single = PlanScheduleResolver.applyParsedSchedule(
            schedule = PlannedScheduleSpec.SingleDay(monday.plusDays(1)),
            currentMode = PlanScheduleMode.SPAN,
            currentStartDate = monday,
            currentDayCount = 4,
            currentWeekdays = currentWeekdays,
            currentWeekCount = 2
        )
        assertEquals(PlanScheduleMode.SINGLE_DAY, single.mode)
        assertEquals(monday.plusDays(1), single.startDate)
        assertEquals(1, single.dayCount)

        val span = PlanScheduleResolver.applyParsedSchedule(
            schedule = PlannedScheduleSpec.Span(monday.plusDays(2), dayCount = 5),
            currentMode = PlanScheduleMode.SINGLE_DAY,
            currentStartDate = monday,
            currentDayCount = 1,
            currentWeekdays = currentWeekdays,
            currentWeekCount = 1
        )
        assertEquals(PlanScheduleMode.SPAN, span.mode)
        assertEquals(monday.plusDays(2), span.startDate)
        assertEquals(5, span.dayCount)

        val weekdays = PlanScheduleResolver.applyParsedSchedule(
            schedule = PlannedScheduleSpec.Weekdays(
                startDate = monday,
                daysOfWeek = setOf(DayOfWeek.FRIDAY),
                weekCount = 3
            ),
            currentMode = PlanScheduleMode.SPAN,
            currentStartDate = monday,
            currentDayCount = 2,
            currentWeekdays = currentWeekdays,
            currentWeekCount = 1
        )
        assertEquals(PlanScheduleMode.WEEKDAYS, weekdays.mode)
        assertEquals(setOf(DayOfWeek.FRIDAY), weekdays.selectedWeekdays)
        assertEquals(3, weekdays.weekCount)
    }

    @Test
    fun clampBoundsAndHasUnsavedChanges_workForCreateAndEditModes() {
        assertEquals(1, PlanScheduleResolver.clampDayCount(0))
        assertEquals(PlannedEntryScheduleCalculator.MAX_BATCH_DATES, PlanScheduleResolver.clampDayCount(999))
        assertEquals(1, PlanScheduleResolver.clampWeekCount(0))
        assertEquals(PlannedEntryScheduleCalculator.MAX_WEEK_COUNT, PlanScheduleResolver.clampWeekCount(99))

        val emptyCreate = PlanMealUiState(isEditMode = false)
        assertFalse(PlanScheduleResolver.hasUnsavedChanges(emptyCreate, baseline = null))
        assertTrue(PlanScheduleResolver.hasUnsavedChanges(emptyCreate.copy(quickInputText = "oats"), baseline = null))

        val baseline = PlanMealEditBaseline(
            plannedDate = monday,
            slot = EntrySlot.LUNCH,
            plannedTime = LocalTime.of(12, 30),
            items = listOf(PlannedItemInput(ItemType.FOOD, "Salad"))
        )
        val matchingEdit = PlanMealUiState(
            isEditMode = true,
            startDate = monday,
            slot = EntrySlot.LUNCH,
            customTime = LocalTime.of(12, 30),
            items = listOf(PlanMealItemUiState(localId = 1L, itemType = ItemType.FOOD, description = "  Salad  "))
        )
        assertFalse(PlanScheduleResolver.hasUnsavedChanges(matchingEdit, baseline))
        assertTrue(PlanScheduleResolver.hasUnsavedChanges(matchingEdit.copy(slot = EntrySlot.DINNER), baseline))
    }

    @Test
    fun planMealUiState_validatesCanSaveAndGemmaChipVisibility() {
        val valid = PlanMealUiState(
            items = listOf(PlanMealItemUiState(localId = 1L, description = "Oatmeal")),
            resolvedDates = listOf(monday),
            canParseWithGemma = true,
            quickInputText = "something vague"
        )
        assertTrue(valid.canSave)
        assertTrue(valid.showParseWithGemmaChip)

        val overLimit = valid.copy(
            items = listOf(
                PlanMealItemUiState(
                    localId = 1L,
                    description = "a".repeat(PlannedEntryRepository.MAX_DESCRIPTION_LENGTH + 1)
                )
            )
        )
        assertFalse(overLimit.canSave)

        val highConfidence = valid.copy(
            parsedQuickInput = ParsedMealPlanDraft(
                items = emptyList(),
                slot = EntrySlot.BREAKFAST,
                plannedTime = null,
                schedule = null,
                confidence = ParseConfidence.HIGH
            )
        )
        assertFalse(highConfidence.showParseWithGemmaChip)
    }
}
