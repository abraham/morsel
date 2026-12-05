package fyi.morsel.ui.goals

import fyi.morsel.data.EntrySlot
import fyi.morsel.data.ItemType
import fyi.morsel.data.ParseConfidence
import fyi.morsel.data.Preparation
import fyi.morsel.data.autocomplete.FoodAutocompleteSuggestion
import fyi.morsel.data.balance.PlateCategory
import fyi.morsel.data.goals.Goal
import fyi.morsel.data.goals.GoalBaseline
import fyi.morsel.data.goals.GoalCategory
import fyi.morsel.data.goals.GoalOperator
import fyi.morsel.data.goals.GoalPeriod
import fyi.morsel.data.goals.GoalRepository
import fyi.morsel.data.goals.GoalStatus
import fyi.morsel.data.goals.GoalTargetUnit
import fyi.morsel.data.goals.PlateBalanceGoalRuleType
import java.time.LocalDate

enum class EatingWindowRuleType {
    BEFORE_CUTOFF,
    MAX_SPAN
}

enum class GoalDurationPreset {
    ONGOING,
    FOUR_WEEKS,
    NINETY_DAYS,
    CUSTOM
}

sealed interface GoalEditorEvent {
    data object Saved : GoalEditorEvent
    data object NotFound : GoalEditorEvent
    data class Deleted(val goal: Goal) : GoalEditorEvent
}

enum class GoalEditorActionError {
    SaveFailed,
    DeleteFailed
}

/**
 * In-memory SMART goal editor state. Never written to `SavedStateHandle`.
 */
data class GoalEditorUiState(
    val isEditMode: Boolean = false,
    val isLoading: Boolean = false,
    val loadError: Boolean = false,
    val isSaving: Boolean = false,
    val quickInput: String = "",
    val quickInputConfidence: ParseConfidence? = null,
    val canParseWithAi: Boolean = false,
    val isParsingWithAi: Boolean = false,
    val aiParseError: Boolean = false,
    val category: GoalCategory = GoalCategory.PREPARATION,
    val operator: GoalOperator = GoalOperator.AT_MOST,
    val targetCount: Int = 2,
    val targetUnit: GoalTargetUnit = GoalTargetUnit.ENTRIES,
    val period: GoalPeriod = GoalPeriod.WEEKLY,
    val preparations: Set<Preparation> = setOf(Preparation.DINING_OUT, Preparation.TAKEOUT),
    val slot: EntrySlot = EntrySlot.BREAKFAST,
    val maxDriftMinutes: Int? = null,
    val eatingWindowRuleType: EatingWindowRuleType = EatingWindowRuleType.BEFORE_CUTOFF,
    val cutoffMinute: Int = 21 * 60,
    val maxWindowMinutes: Int = 10 * 60,
    val keyword: String = "",
    val keywordSuggestions: List<FoodAutocompleteSuggestion> = emptyList(),
    val itemTypeFilter: ItemType? = null,
    val requireFlag: Boolean = false,
    val plateBalanceRuleType: PlateBalanceGoalRuleType = PlateBalanceGoalRuleType.BALANCED_MEALS,
    val plateBalanceCategory: PlateCategory = PlateCategory.VEGETABLES,
    val plateBalanceSlot: EntrySlot? = null,
    val durationPreset: GoalDurationPreset = GoalDurationPreset.ONGOING,
    val startDate: LocalDate = LocalDate.EPOCH,
    val endDate: LocalDate? = null,
    val title: String = "",
    val titleManuallyEdited: Boolean = false,
    val motivationNote: String = "",
    val status: GoalStatus = GoalStatus.ACTIVE,
    val pinnedToHome: Boolean = false,
    val canPinMore: Boolean = true,
    val baseline: GoalBaseline? = null,
    val actionError: GoalEditorActionError? = null,
    val hasUnsavedChanges: Boolean = false
) {
    val canSave: Boolean
        get() {
            if (isLoading || loadError || isSaving) return false
            val trimmedTitle = title.trim()
            if (trimmedTitle.isEmpty() || trimmedTitle.length > GoalRepository.MAX_TITLE_LENGTH) return false
            if (motivationNote.trim().length > GoalRepository.MAX_MOTIVATION_LENGTH) return false
            if (targetCount !in GoalRepository.MIN_TARGET_COUNT..GoalRepository.MAX_TARGET_COUNT) return false
            if (targetUnit !in category.allowedUnits()) return false
            if (endDate != null && endDate.isBefore(startDate)) return false
            return when (category) {
                GoalCategory.PREPARATION -> preparations.isNotEmpty()

                GoalCategory.MEAL_SLOT_CONSISTENCY -> true

                GoalCategory.EATING_WINDOW -> true

                GoalCategory.KEYWORD_FREQUENCY ->
                    keyword.trim().length in GoalRepository.MIN_KEYWORD_LENGTH..GoalRepository.MAX_KEYWORD_LENGTH

                GoalCategory.LOGGING_HABIT,
                GoalCategory.PLAN_ADHERENCE -> true

                GoalCategory.PLATE_BALANCE -> targetUnit in plateBalanceRuleType.allowedUnits()
            }
        }

    val effectiveAllowedUnits: List<GoalTargetUnit>
        get() = if (category == GoalCategory.PLATE_BALANCE) {
            plateBalanceRuleType.allowedUnits()
        } else {
            category.allowedUnits()
        }
}
