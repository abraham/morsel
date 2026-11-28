package fyi.morsel.ui.log

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import fyi.morsel.data.ItemType
import fyi.morsel.data.Preparation
import fyi.morsel.data.goals.Goal
import fyi.morsel.data.goals.GoalCategory
import fyi.morsel.data.goals.GoalEvaluation
import fyi.morsel.data.goals.GoalOperator
import fyi.morsel.data.goals.GoalPeriod
import fyi.morsel.data.goals.GoalPeriodEvaluation
import fyi.morsel.data.goals.GoalPeriodStatus
import fyi.morsel.data.goals.GoalTargetUnit
import fyi.morsel.ui.theme.MorselTheme
import java.time.Instant
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LogChromeComponentsTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Before
    fun setUp() {
        composeRule.enableAccessibilityChecks()
    }

    @Test
    fun logFabMenu_expandsShowsActionsAndCollapsesOnSelection() {
        var expanded by mutableStateOf(false)
        var addedFood = false
        var addedDrink = false
        var plannedMeal = false
        var plannedNextWeek = false

        composeRule.setContent {
            MorselTheme(dynamicColor = false) {
                Box(modifier = Modifier.fillMaxSize()) {
                    LogFabMenu(
                        expanded = expanded,
                        onExpandedChange = { expanded = it },
                        onPlanNextWeek = { plannedNextWeek = true },
                        onPlanMeal = { plannedMeal = true },
                        onAddDrink = { addedDrink = true },
                        onAddFood = { addedFood = true },
                        modifier = Modifier.align(Alignment.BottomEnd)
                    )
                }
            }
        }

        composeRule.onNodeWithContentDescription("Log food or drink").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertTrue(expanded)

        composeRule.onNodeWithText("Plan next week").assertIsDisplayed()
        composeRule.onNodeWithText("Plan meal").assertIsDisplayed()
        composeRule.onNodeWithText("Log drink").assertIsDisplayed()
        composeRule.onNodeWithText("Log food").assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        assertTrue(addedFood)
        assertFalse(addedDrink)
        assertFalse(plannedMeal)
        assertFalse(plannedNextWeek)
        assertFalse(expanded)
    }

    @Test
    fun pinnedGoalsStrip_rendersChipAndDispatchesGoalId() {
        val today = LocalDate.of(2026, 11, 21)
        val now = Instant.parse("2026-11-21T12:00:00Z")
        val goal = Goal(
            id = 42L,
            uuid = "00000000-0000-4000-b000-000000000042",
            title = "Home dinners",
            category = GoalCategory.PREPARATION,
            operator = GoalOperator.AT_LEAST,
            targetCount = 5,
            targetUnit = GoalTargetUnit.ENTRIES,
            period = GoalPeriod.WEEKLY,
            preparations = setOf(Preparation.HOMEMADE),
            startDate = today,
            createdAt = now,
            updatedAt = now
        )
        val period = GoalPeriodEvaluation(
            periodStart = today,
            periodEnd = today.plusDays(6),
            actualCount = 3,
            targetCount = 5,
            remainingDays = 4,
            isCurrentPeriod = true,
            status = GoalPeriodStatus.ON_TRACK
        )
        var openedGoalId: Long? = null

        composeRule.setContent {
            MorselTheme(dynamicColor = false) {
                PinnedGoalsStrip(
                    pinnedGoals = listOf(GoalEvaluation(goal, false, period, listOf(period))),
                    onOpenGoal = { openedGoalId = it }
                )
            }
        }

        composeRule.onNodeWithContentDescription("Home dinners: 3 of 5, On track")
            .assertIsDisplayed()
            .performClick()
        assertEquals(42L, openedGoalId)
    }

    @Test
    fun zoomMenuButtonAndJumpToTodayButton_invokeCallbacks() {
        var currentLevel by mutableStateOf(CalendarZoomLevel.DAY)
        var jumpedToToday = false

        composeRule.setContent {
            MorselTheme(dynamicColor = false) {
                Row {
                    JumpToTodayButton(
                        dayOfMonth = 21,
                        onClick = { jumpedToToday = true }
                    )
                    ZoomLevelMenuButton(
                        currentLevel = currentLevel,
                        onSelectLevel = { currentLevel = it }
                    )
                }
            }
        }

        composeRule.onNodeWithContentDescription("Jump to today").assertIsDisplayed().performClick()
        assertTrue(jumpedToToday)

        composeRule.onNodeWithContentDescription("Calendar view: Day. Change view")
            .assertIsDisplayed()
            .performClick()
        composeRule.onNodeWithText("Week").assertIsDisplayed().performClick()
        assertEquals(CalendarZoomLevel.WEEK, currentLevel)
    }

    @Test
    fun itemTypeFilterBarAndEmptyStates_switchFiltersAndResetToAll() {
        var filter by mutableStateOf<ItemType?>(null)

        composeRule.setContent {
            MorselTheme(dynamicColor = false) {
                Column {
                    ItemTypeFilterBar(
                        selectedFilter = filter,
                        onFilterChange = { filter = it }
                    )
                    EmptyFilteredLogState(
                        filter = filter,
                        onShowAll = { filter = null }
                    )
                }
            }
        }

        composeRule.onNodeWithText("Drinks").assertIsDisplayed().performClick()
        assertEquals(ItemType.DRINK, filter)
        composeRule.onNodeWithText("No drinks logged").assertIsDisplayed()

        composeRule.onNodeWithText("Show all").assertIsDisplayed().performClick()
        assertNull(filter)
    }
}
