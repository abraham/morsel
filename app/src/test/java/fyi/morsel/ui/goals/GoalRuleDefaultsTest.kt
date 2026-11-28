package fyi.morsel.ui.goals

import fyi.morsel.data.EntrySlot
import fyi.morsel.data.ItemType
import fyi.morsel.data.Preparation
import fyi.morsel.data.balance.PlateCategory
import fyi.morsel.data.goals.Goal
import fyi.morsel.data.goals.GoalCategory
import fyi.morsel.data.goals.GoalOperator
import fyi.morsel.data.goals.GoalPeriod
import fyi.morsel.data.goals.GoalRepository
import fyi.morsel.data.goals.GoalStatus
import fyi.morsel.data.goals.GoalTargetUnit
import fyi.morsel.data.goals.PlateBalanceGoalRuleType
import fyi.morsel.data.goals.PlateBalanceGoalSpec
import java.time.Instant
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GoalRuleDefaultsTest {
    private val today = LocalDate.of(2026, 11, 28)

    @Test
    fun applyCategoryAndPlateBalanceRuleTypeChange_selectConsistentDefaults() {
        val base = GoalRuleDefaults.initialCreateState(today)
        assertFalse(base.title.isBlank())

        val homemadePrep = GoalRuleDefaults.applyCategoryChange(
            base.copy(preparations = setOf(Preparation.HOMEMADE)),
            GoalCategory.PREPARATION
        )
        assertEquals(GoalOperator.AT_LEAST, homemadePrep.operator)

        val plateState = GoalRuleDefaults.applyCategoryChange(base, GoalCategory.PLATE_BALANCE)
        assertEquals(GoalCategory.PLATE_BALANCE, plateState.category)
        assertEquals(GoalOperator.AT_LEAST, plateState.operator)
        assertEquals(10, plateState.targetCount)

        val limitModeration = GoalRuleDefaults.applyPlateBalanceRuleTypeChange(
            plateState.copy(plateBalanceCategory = PlateCategory.VEGETABLES),
            PlateBalanceGoalRuleType.LIMIT_CATEGORY
        )
        assertEquals(PlateCategory.SUGARY_DRINK, limitModeration.plateBalanceCategory)
        assertEquals(GoalOperator.AT_MOST, limitModeration.operator)
        assertEquals(1, limitModeration.targetCount)

        val backToInclude = GoalRuleDefaults.applyPlateBalanceRuleTypeChange(
            limitModeration.copy(period = GoalPeriod.DAILY),
            PlateBalanceGoalRuleType.INCLUDE_CATEGORY
        )
        assertEquals(PlateCategory.VEGETABLES, backToInclude.plateBalanceCategory)
        assertEquals(GoalOperator.AT_LEAST, backToInclude.operator)
        assertEquals(1, backToInclude.targetCount)
    }

    @Test
    fun durationPresets_roundTripBetweenPresetAndEndDate() {
        val fourWeeksEnd = GoalRuleDefaults.endDateForPreset(today, GoalDurationPreset.FOUR_WEEKS, null)
        assertEquals(GoalDurationPreset.FOUR_WEEKS, GoalRuleDefaults.resolveDurationPreset(today, fourWeeksEnd))

        val ninetyDaysEnd = GoalRuleDefaults.endDateForPreset(today, GoalDurationPreset.NINETY_DAYS, null)
        assertEquals(GoalDurationPreset.NINETY_DAYS, GoalRuleDefaults.resolveDurationPreset(today, ninetyDaysEnd))

        assertNull(GoalRuleDefaults.endDateForPreset(today, GoalDurationPreset.ONGOING, fourWeeksEnd))
        assertEquals(GoalDurationPreset.ONGOING, GoalRuleDefaults.resolveDurationPreset(today, null))

        val customEnd = today.plusDays(14)
        assertEquals(GoalDurationPreset.CUSTOM, GoalRuleDefaults.resolveDurationPreset(today, customEnd))
        assertEquals(customEnd, GoalRuleDefaults.endDateForPreset(today, GoalDurationPreset.CUSTOM, customEnd))
    }

    @Test
    fun fromLoadedGoalAndToGoalInput_preserveCategorySpecificFieldsOnly() {
        val encodedSpec = PlateBalanceGoalSpec(
            ruleType = PlateBalanceGoalRuleType.INCLUDE_CATEGORY,
            category = PlateCategory.WHOLE_GRAINS
        ).encode()
        val loadedGoal = Goal(
            id = 5L,
            uuid = "22222222-3333-4444-8555-666666666666",
            title = "Whole grains at breakfast",
            motivationNote = "Steady energy",
            category = GoalCategory.PLATE_BALANCE,
            operator = GoalOperator.AT_LEAST,
            targetCount = 5,
            targetUnit = GoalTargetUnit.ENTRIES,
            period = GoalPeriod.WEEKLY,
            preparations = emptySet(),
            slot = EntrySlot.BREAKFAST,
            maxDriftMinutes = null,
            cutoffMinute = null,
            maxWindowMinutes = null,
            keyword = encodedSpec,
            itemTypeFilter = null,
            requireFlag = false,
            startDate = today,
            endDate = today.plusDays(27),
            status = GoalStatus.ACTIVE,
            pinnedToHome = true,
            createdAt = Instant.EPOCH,
            updatedAt = Instant.EPOCH
        )

        val state = GoalRuleDefaults.fromLoadedGoal(
            goal = loadedGoal,
            aiReady = true,
            pinnedCount = GoalRepository.MAX_PINNED_GOALS
        )
        assertTrue(state.isEditMode)
        assertTrue(state.canPinMore)
        assertEquals(PlateBalanceGoalRuleType.INCLUDE_CATEGORY, state.plateBalanceRuleType)
        assertEquals(PlateCategory.WHOLE_GRAINS, state.plateBalanceCategory)
        assertEquals(EntrySlot.BREAKFAST, state.plateBalanceSlot)
        assertEquals("", state.keyword)
        assertEquals(GoalDurationPreset.FOUR_WEEKS, state.durationPreset)

        val input = GoalRuleDefaults.toGoalInput(state)
        assertEquals(encodedSpec, input.keyword)
        assertEquals(EntrySlot.BREAKFAST, input.slot)
        assertTrue(input.preparations.isEmpty())
        assertNull(input.cutoffMinute)
        assertNull(input.maxWindowMinutes)

        val balancedMealsInput = GoalRuleDefaults.toGoalInput(
            state.copy(plateBalanceRuleType = PlateBalanceGoalRuleType.BALANCED_MEALS)
        )
        assertNull(balancedMealsInput.slot)

        val eatingWindowInput = GoalRuleDefaults.toGoalInput(
            state.copy(
                category = GoalCategory.EATING_WINDOW,
                eatingWindowRuleType = EatingWindowRuleType.MAX_SPAN,
                cutoffMinute = 20 * 60,
                maxWindowMinutes = 10 * 60
            )
        )
        assertNull(eatingWindowInput.cutoffMinute)
        assertEquals(10 * 60, eatingWindowInput.maxWindowMinutes)
    }

    @Test
    fun goalEditorUiStateCanSave_rejectsInvalidDatesAndEmptyCategoryRequirements() {
        val base = GoalRuleDefaults.initialCreateState(today)
        assertTrue(base.canSave)
        assertFalse(base.copy(preparations = emptySet()).canSave)
        assertFalse(base.copy(endDate = today.minusDays(1)).canSave)
        assertFalse(
            base.copy(
                category = GoalCategory.KEYWORD_FREQUENCY,
                targetUnit = GoalTargetUnit.ITEMS,
                keyword = " ",
                itemTypeFilter = ItemType.FOOD
            ).canSave
        )
    }
}
