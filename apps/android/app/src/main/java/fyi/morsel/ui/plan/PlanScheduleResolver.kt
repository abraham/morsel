package fyi.morsel.ui.plan

import fyi.morsel.data.EntrySlot
import fyi.morsel.data.PlannedEntryScheduleCalculator
import fyi.morsel.data.PlannedItemInput
import fyi.morsel.data.PlannedScheduleSpec
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime

internal data class ResolvedPlanSchedule(
    val mode: PlanScheduleMode,
    val startDate: LocalDate,
    val dayCount: Int,
    val selectedWeekdays: Set<DayOfWeek>,
    val weekCount: Int
)

internal object PlanScheduleResolver {
    fun resolveDates(
        isEditMode: Boolean,
        mode: PlanScheduleMode,
        startDate: LocalDate,
        dayCount: Int,
        selectedWeekdays: Set<DayOfWeek>,
        weekCount: Int
    ): List<LocalDate> {
        if (isEditMode) return listOf(startDate)
        return when (mode) {
            PlanScheduleMode.SINGLE_DAY -> listOf(startDate)

            PlanScheduleMode.SPAN -> PlannedEntryScheduleCalculator.resolveDates(
                PlannedScheduleSpec.Span(startDate = startDate, dayCount = dayCount)
            )

            PlanScheduleMode.WEEKDAYS -> {
                if (selectedWeekdays.isEmpty()) {
                    emptyList()
                } else {
                    PlannedEntryScheduleCalculator.resolveDates(
                        PlannedScheduleSpec.Weekdays(
                            startDate = startDate,
                            daysOfWeek = selectedWeekdays,
                            weekCount = weekCount
                        )
                    )
                }
            }
        }
    }

    fun applyParsedSchedule(
        schedule: PlannedScheduleSpec?,
        currentMode: PlanScheduleMode,
        currentStartDate: LocalDate,
        currentDayCount: Int,
        currentWeekdays: Set<DayOfWeek>,
        currentWeekCount: Int
    ): ResolvedPlanSchedule = when (schedule) {
        is PlannedScheduleSpec.SingleDay -> ResolvedPlanSchedule(
            mode = PlanScheduleMode.SINGLE_DAY,
            startDate = schedule.date,
            dayCount = 1,
            selectedWeekdays = currentWeekdays,
            weekCount = currentWeekCount
        )

        is PlannedScheduleSpec.Span -> ResolvedPlanSchedule(
            mode = PlanScheduleMode.SPAN,
            startDate = schedule.startDate,
            dayCount = schedule.dayCount,
            selectedWeekdays = currentWeekdays,
            weekCount = currentWeekCount
        )

        is PlannedScheduleSpec.Weekdays -> ResolvedPlanSchedule(
            mode = PlanScheduleMode.WEEKDAYS,
            startDate = schedule.startDate,
            dayCount = currentDayCount,
            selectedWeekdays = schedule.daysOfWeek,
            weekCount = schedule.weekCount
        )

        null -> ResolvedPlanSchedule(
            mode = currentMode,
            startDate = currentStartDate,
            dayCount = currentDayCount,
            selectedWeekdays = currentWeekdays,
            weekCount = currentWeekCount
        )
    }

    fun clampDayCount(dayCount: Int): Int = dayCount.coerceIn(1, PlannedEntryScheduleCalculator.MAX_BATCH_DATES)

    fun clampWeekCount(weekCount: Int): Int = weekCount.coerceIn(1, PlannedEntryScheduleCalculator.MAX_WEEK_COUNT)

    fun defaultStartDateForNextDays(slot: EntrySlot, slotTime: LocalTime, now: LocalDateTime): LocalDate =
        PlannedEntryScheduleCalculator.defaultStartDateForNextDays(
            slot = slot,
            slotTime = slotTime,
            now = now
        )

    fun hasUnsavedChanges(state: PlanMealUiState, baseline: PlanMealEditBaseline?): Boolean {
        if (!state.isEditMode || baseline == null) {
            return state.items.any { it.description.isNotBlank() } || state.quickInputText.isNotBlank()
        }
        val currentItems = state.items.map { PlannedItemInput(it.itemType, it.description.trim()) }
        return state.startDate != baseline.plannedDate ||
            state.slot != baseline.slot ||
            state.customTime != baseline.plannedTime ||
            currentItems != baseline.items
    }
}
