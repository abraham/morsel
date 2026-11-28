package fyi.morsel.ui.goals

import fyi.morsel.data.EntrySlot
import fyi.morsel.data.ParseConfidence
import fyi.morsel.data.Preparation
import fyi.morsel.data.balance.PlateCategory
import fyi.morsel.data.goals.Goal
import fyi.morsel.data.goals.GoalCategory
import fyi.morsel.data.goals.GoalInput
import fyi.morsel.data.goals.GoalOperator
import fyi.morsel.data.goals.GoalPeriod
import fyi.morsel.data.goals.GoalRepository
import fyi.morsel.data.goals.GoalTargetUnit
import fyi.morsel.data.goals.GoalTitleGenerator
import fyi.morsel.data.goals.PlateBalanceGoalRuleType
import fyi.morsel.data.goals.PlateBalanceGoalSpec
import java.time.LocalDate
import java.time.temporal.ChronoUnit

internal object GoalRuleDefaults {
    fun initialCreateState(today: LocalDate): GoalEditorUiState {
        val defaultTitle = GoalTitleGenerator.generate(
            category = GoalCategory.PREPARATION,
            operator = GoalOperator.AT_MOST,
            targetCount = 2,
            targetUnit = GoalTargetUnit.ENTRIES,
            period = GoalPeriod.WEEKLY,
            preparations = setOf(Preparation.DINING_OUT, Preparation.TAKEOUT)
        )
        return GoalEditorUiState(
            isEditMode = false,
            isLoading = false,
            startDate = today,
            title = defaultTitle
        )
    }

    fun fromLoadedGoal(goal: Goal, aiReady: Boolean, pinnedCount: Int): GoalEditorUiState {
        val durationPreset = resolveDurationPreset(goal.startDate, goal.endDate)
        val parsedPlateSpec = if (goal.category == GoalCategory.PLATE_BALANCE) {
            PlateBalanceGoalSpec.parse(goal.keyword)
        } else {
            null
        }
        return GoalEditorUiState(
            isEditMode = true,
            isLoading = false,
            canParseWithAi = aiReady,
            category = goal.category,
            operator = goal.operator,
            targetCount = goal.targetCount,
            targetUnit = goal.targetUnit,
            period = goal.period,
            preparations = goal.preparations.ifEmpty { setOf(Preparation.DINING_OUT) },
            slot = goal.slot ?: EntrySlot.BREAKFAST,
            maxDriftMinutes = goal.maxDriftMinutes,
            eatingWindowRuleType = if (goal.maxWindowMinutes != null && goal.cutoffMinute == null) {
                EatingWindowRuleType.MAX_SPAN
            } else {
                EatingWindowRuleType.BEFORE_CUTOFF
            },
            cutoffMinute = goal.cutoffMinute ?: (21 * 60),
            maxWindowMinutes = goal.maxWindowMinutes ?: (10 * 60),
            keyword = if (goal.category == GoalCategory.KEYWORD_FREQUENCY) goal.keyword.orEmpty() else "",
            itemTypeFilter = goal.itemTypeFilter,
            requireFlag = goal.requireFlag,
            plateBalanceRuleType = parsedPlateSpec?.ruleType ?: PlateBalanceGoalRuleType.BALANCED_MEALS,
            plateBalanceCategory = parsedPlateSpec?.category ?: PlateCategory.VEGETABLES,
            plateBalanceSlot = if (goal.category == GoalCategory.PLATE_BALANCE) goal.slot else null,
            durationPreset = durationPreset,
            startDate = goal.startDate,
            endDate = goal.endDate,
            title = goal.title,
            titleManuallyEdited = true,
            motivationNote = goal.motivationNote.orEmpty(),
            status = goal.status,
            pinnedToHome = goal.pinnedToHome,
            canPinMore = goal.pinnedToHome || pinnedCount < GoalRepository.MAX_PINNED_GOALS,
            hasUnsavedChanges = false
        )
    }

    fun applyCategoryChange(state: GoalEditorUiState, category: GoalCategory): GoalEditorUiState {
        val allowedUnits = if (category == GoalCategory.PLATE_BALANCE) {
            state.plateBalanceRuleType.allowedUnits()
        } else {
            category.allowedUnits()
        }
        val nextUnit = if (state.targetUnit in allowedUnits) state.targetUnit else allowedUnits.first()
        val nextOperator = when (category) {
            GoalCategory.PREPARATION -> if (Preparation.HOMEMADE in state.preparations) {
                GoalOperator.AT_LEAST
            } else {
                GoalOperator.AT_MOST
            }

            GoalCategory.MEAL_SLOT_CONSISTENCY,
            GoalCategory.EATING_WINDOW,
            GoalCategory.LOGGING_HABIT,
            GoalCategory.PLAN_ADHERENCE -> GoalOperator.AT_LEAST

            GoalCategory.KEYWORD_FREQUENCY -> state.operator

            GoalCategory.PLATE_BALANCE -> state.plateBalanceRuleType.defaultOperator()
        }
        val nextCount = when (category) {
            GoalCategory.PREPARATION -> 2

            GoalCategory.MEAL_SLOT_CONSISTENCY,
            GoalCategory.EATING_WINDOW -> if (state.period == GoalPeriod.WEEKLY) 5 else 1

            GoalCategory.KEYWORD_FREQUENCY -> 1

            GoalCategory.LOGGING_HABIT,
            GoalCategory.PLAN_ADHERENCE -> 5

            GoalCategory.PLATE_BALANCE -> defaultPlateBalanceCount(state.plateBalanceRuleType, state.period)
        }
        return state.copy(
            category = category,
            operator = nextOperator,
            targetUnit = nextUnit,
            targetCount = nextCount
        )
    }

    fun applyPlateBalanceRuleTypeChange(
        state: GoalEditorUiState,
        ruleType: PlateBalanceGoalRuleType
    ): GoalEditorUiState {
        val allowedUnits = ruleType.allowedUnits()
        val nextUnit = if (state.targetUnit in allowedUnits) state.targetUnit else allowedUnits.first()
        val nextCategory = when (ruleType) {
            PlateBalanceGoalRuleType.INCLUDE_CATEGORY ->
                if (state.plateBalanceCategory.isModeration) {
                    PlateCategory.VEGETABLES
                } else {
                    state.plateBalanceCategory
                }

            PlateBalanceGoalRuleType.LIMIT_CATEGORY ->
                if (!state.plateBalanceCategory.isModeration) {
                    PlateCategory.SUGARY_DRINK
                } else {
                    state.plateBalanceCategory
                }

            else -> state.plateBalanceCategory
        }
        return state.copy(
            plateBalanceRuleType = ruleType,
            plateBalanceCategory = nextCategory,
            operator = ruleType.defaultOperator(),
            targetUnit = nextUnit,
            targetCount = defaultPlateBalanceCount(ruleType, state.period)
        )
    }

    fun applyParsedInput(state: GoalEditorUiState, input: GoalInput, confidence: ParseConfidence): GoalEditorUiState {
        val preset = resolveDurationPreset(input.startDate, input.endDate)
        return state.copy(
            quickInputConfidence = confidence,
            aiParseError = false,
            category = input.category,
            operator = input.operator,
            targetCount = input.targetCount,
            targetUnit = input.targetUnit,
            period = input.period,
            preparations = if (input.preparations.isNotEmpty()) input.preparations else state.preparations,
            slot = input.slot ?: state.slot,
            eatingWindowRuleType = if (input.maxWindowMinutes != null && input.cutoffMinute == null) {
                EatingWindowRuleType.MAX_SPAN
            } else {
                EatingWindowRuleType.BEFORE_CUTOFF
            },
            cutoffMinute = input.cutoffMinute ?: state.cutoffMinute,
            maxWindowMinutes = input.maxWindowMinutes ?: state.maxWindowMinutes,
            keyword = input.keyword ?: state.keyword,
            itemTypeFilter = input.itemTypeFilter,
            requireFlag = input.requireFlag,
            durationPreset = preset,
            startDate = input.startDate,
            endDate = input.endDate,
            title = input.title,
            titleManuallyEdited = false
        )
    }

    fun endDateForPreset(startDate: LocalDate, preset: GoalDurationPreset, currentEndDate: LocalDate?): LocalDate? =
        when (preset) {
            GoalDurationPreset.ONGOING -> null
            GoalDurationPreset.FOUR_WEEKS -> startDate.plusWeeks(4).minusDays(1)
            GoalDurationPreset.NINETY_DAYS -> startDate.plusDays(89)
            GoalDurationPreset.CUSTOM -> currentEndDate ?: startDate.plusWeeks(4).minusDays(1)
        }

    fun resolveDurationPreset(startDate: LocalDate, endDate: LocalDate?): GoalDurationPreset {
        if (endDate == null) return GoalDurationPreset.ONGOING
        val spanDays = ChronoUnit.DAYS.between(startDate, endDate) + 1
        return when (spanDays) {
            28L -> GoalDurationPreset.FOUR_WEEKS
            90L -> GoalDurationPreset.NINETY_DAYS
            else -> GoalDurationPreset.CUSTOM
        }
    }

    fun autoTitleFor(state: GoalEditorUiState): String = GoalTitleGenerator.generate(
        category = state.category,
        operator = state.operator,
        targetCount = state.targetCount,
        targetUnit = state.targetUnit,
        period = state.period,
        preparations = state.preparations,
        slot = if (state.category == GoalCategory.PLATE_BALANCE) state.plateBalanceSlot else state.slot,
        cutoffMinute = if (state.eatingWindowRuleType == EatingWindowRuleType.BEFORE_CUTOFF) {
            state.cutoffMinute
        } else {
            null
        },
        maxWindowMinutes = if (state.eatingWindowRuleType == EatingWindowRuleType.MAX_SPAN) {
            state.maxWindowMinutes
        } else {
            null
        },
        keyword = if (state.category == GoalCategory.PLATE_BALANCE) {
            PlateBalanceGoalSpec(state.plateBalanceRuleType, state.plateBalanceCategory).encode()
        } else {
            state.keyword
        },
        requireFlag = state.requireFlag
    )

    fun toGoalInput(state: GoalEditorUiState): GoalInput = GoalInput(
        title = state.title.trim(),
        motivationNote = state.motivationNote.trim().takeIf { it.isNotEmpty() },
        category = state.category,
        operator = state.operator,
        targetCount = state.targetCount,
        targetUnit = state.targetUnit,
        period = state.period,
        preparations = if (state.category == GoalCategory.PREPARATION) state.preparations else emptySet(),
        slot = when (state.category) {
            GoalCategory.MEAL_SLOT_CONSISTENCY -> state.slot

            GoalCategory.PLATE_BALANCE ->
                if (state.plateBalanceRuleType.requiresCategory()) state.plateBalanceSlot else null

            else -> null
        },
        maxDriftMinutes = if (state.category == GoalCategory.MEAL_SLOT_CONSISTENCY) state.maxDriftMinutes else null,
        cutoffMinute = if (state.category == GoalCategory.EATING_WINDOW &&
            state.eatingWindowRuleType == EatingWindowRuleType.BEFORE_CUTOFF
        ) {
            state.cutoffMinute
        } else {
            null
        },
        maxWindowMinutes = if (state.category == GoalCategory.EATING_WINDOW &&
            state.eatingWindowRuleType == EatingWindowRuleType.MAX_SPAN
        ) {
            state.maxWindowMinutes
        } else {
            null
        },
        keyword = when (state.category) {
            GoalCategory.KEYWORD_FREQUENCY -> state.keyword.trim()

            GoalCategory.PLATE_BALANCE ->
                PlateBalanceGoalSpec(state.plateBalanceRuleType, state.plateBalanceCategory).encode()

            else -> null
        },
        itemTypeFilter = if (state.category == GoalCategory.PREPARATION ||
            state.category == GoalCategory.KEYWORD_FREQUENCY
        ) {
            state.itemTypeFilter
        } else {
            null
        },
        requireFlag = if (state.category == GoalCategory.LOGGING_HABIT ||
            state.category == GoalCategory.PLAN_ADHERENCE
        ) {
            state.requireFlag
        } else {
            false
        },
        startDate = state.startDate,
        endDate = state.endDate,
        status = state.status,
        pinnedToHome = state.pinnedToHome
    )

    private fun defaultPlateBalanceCount(ruleType: PlateBalanceGoalRuleType, period: GoalPeriod): Int =
        when (ruleType) {
            PlateBalanceGoalRuleType.BALANCED_MEALS -> if (period == GoalPeriod.DAILY) 2 else 10
            PlateBalanceGoalRuleType.BALANCED_DAYS -> if (period == GoalPeriod.DAILY) 1 else 5
            PlateBalanceGoalRuleType.INCLUDE_CATEGORY -> if (period == GoalPeriod.DAILY) 1 else 5
            PlateBalanceGoalRuleType.LIMIT_CATEGORY -> 1
        }
}
