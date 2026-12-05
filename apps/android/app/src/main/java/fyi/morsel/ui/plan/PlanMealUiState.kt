package fyi.morsel.ui.plan

import fyi.morsel.data.EntrySlot
import fyi.morsel.data.ItemType
import fyi.morsel.data.ParseConfidence
import fyi.morsel.data.ParsedMealPlanDraft
import fyi.morsel.data.PlannedEntry
import fyi.morsel.data.PlannedEntryRepository
import fyi.morsel.data.PlannedItemInput
import fyi.morsel.data.RecentMealSuggestion
import fyi.morsel.data.autocomplete.FoodAutocompleteSuggestion
import fyi.morsel.data.balance.SlotBalanceSummary
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime

enum class PlanScheduleMode {
    SPAN,
    WEEKDAYS,
    SINGLE_DAY
}

enum class PlanMealActionError {
    SaveFailed,
    DeleteFailed
}

data class PlanMealItemUiState(
    val localId: Long,
    val itemType: ItemType = ItemType.FOOD,
    val description: String = ""
) {
    val isOverLimit: Boolean
        get() = description.trim().length > PlannedEntryRepository.MAX_DESCRIPTION_LENGTH
}

data class PlanMealUiState(
    val isEditMode: Boolean = false,
    val isLoading: Boolean = false,
    val loadError: Boolean = false,
    val isSaving: Boolean = false,
    val today: LocalDate = LocalDate.EPOCH,
    val quickInputText: String = "",
    val parsedQuickInput: ParsedMealPlanDraft? = null,
    val quickInputApplied: Boolean = false,
    val canParseWithGemma: Boolean = false,
    val isParsingWithGemma: Boolean = false,
    val gemmaParseError: Boolean = false,
    val items: List<PlanMealItemUiState> = listOf(PlanMealItemUiState(localId = 1L)),
    val activeItemIndex: Int = 0,
    val autocompleteItemIndex: Int? = null,
    val autocompleteSuggestions: List<FoodAutocompleteSuggestion> = emptyList(),
    val liveBalanceSummary: SlotBalanceSummary? = null,
    val recentSuggestions: List<RecentMealSuggestion> = emptyList(),
    val slot: EntrySlot = EntrySlot.BREAKFAST,
    val defaultSlotTime: LocalTime = EntrySlot.BREAKFAST.defaultTime,
    val customTime: LocalTime? = null,
    val scheduleMode: PlanScheduleMode = PlanScheduleMode.SPAN,
    val startDate: LocalDate = LocalDate.EPOCH,
    val dayCount: Int = 1,
    val selectedWeekdays: Set<DayOfWeek> = DEFAULT_WEEKDAYS,
    val weekCount: Int = 1,
    val resolvedDates: List<LocalDate> = emptyList(),
    val hasUnsavedChanges: Boolean = false,
    val actionError: PlanMealActionError? = null
) {
    val isSingleItem: Boolean
        get() = items.size == 1

    val effectiveTime: LocalTime
        get() = customTime ?: defaultSlotTime

    val canSave: Boolean
        get() = !isLoading &&
            !loadError &&
            !isSaving &&
            items.isNotEmpty() &&
            items.all { it.description.trim().isNotEmpty() && !it.isOverLimit } &&
            resolvedDates.isNotEmpty()

    val saveCount: Int
        get() = resolvedDates.size

    val showParseWithGemmaChip: Boolean
        get() = !isEditMode &&
            canParseWithGemma &&
            !isParsingWithGemma &&
            quickInputText.isNotBlank() &&
            !quickInputApplied &&
            (parsedQuickInput == null || parsedQuickInput.confidence != ParseConfidence.HIGH)

    companion object {
        val DEFAULT_WEEKDAYS: Set<DayOfWeek> = setOf(
            DayOfWeek.MONDAY,
            DayOfWeek.TUESDAY,
            DayOfWeek.WEDNESDAY,
            DayOfWeek.THURSDAY,
            DayOfWeek.FRIDAY
        )
    }
}

sealed interface PlanMealEvent {
    data class BatchCreated(val batchId: String, val count: Int) : PlanMealEvent
    data object Updated : PlanMealEvent
    data class Deleted(val entry: PlannedEntry) : PlanMealEvent
    data object NotFound : PlanMealEvent
}

internal data class PlanMealEditBaseline(
    val plannedDate: LocalDate,
    val slot: EntrySlot,
    val plannedTime: LocalTime?,
    val items: List<PlannedItemInput>
)
