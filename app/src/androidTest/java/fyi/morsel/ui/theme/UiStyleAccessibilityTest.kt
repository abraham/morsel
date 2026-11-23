package fyi.morsel.ui.theme

import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.test.ext.junit.runners.AndroidJUnit4
import fyi.morsel.data.Origin
import fyi.morsel.data.goals.Goal
import fyi.morsel.data.goals.GoalCategory
import fyi.morsel.data.goals.GoalEvaluation
import fyi.morsel.data.goals.GoalOperator
import fyi.morsel.data.goals.GoalPeriod
import fyi.morsel.data.goals.GoalPeriodEvaluation
import fyi.morsel.data.goals.GoalPeriodStatus
import fyi.morsel.data.goals.GoalTargetUnit
import fyi.morsel.ui.goals.GoalsCallbacks
import fyi.morsel.ui.goals.GoalsScreen
import fyi.morsel.ui.goals.GoalsUiState
import fyi.morsel.ui.settings.SettingsAiStatus
import fyi.morsel.ui.settings.SettingsScreen
import java.time.Instant
import java.time.LocalDate
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Verifies Morsel's Warm Sage & Stone theme (`dynamicColor = false`) in Dark theme and at `200%`
 * font scale on compact screens under Google Accessibility Test Framework checks (`specs/ui-style.md` §9).
 */
@RunWith(AndroidJUnit4::class)
class UiStyleAccessibilityTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Before
    fun setUp() {
        composeRule.enableAccessibilityChecks()
    }

    @Test
    fun goalsScreen_darkThemeAt200PercentFontScale_passesAtf() {
        val today = LocalDate.of(2026, 11, 22)
        val now = Instant.parse("2026-11-22T12:00:00Z")
        val goal = Goal(
            id = 1L,
            uuid = "00000000-0000-4000-b000-000000000001",
            title = "Eat out at most twice per week",
            category = GoalCategory.ORIGIN,
            operator = GoalOperator.AT_MOST,
            targetCount = 2,
            targetUnit = GoalTargetUnit.ENTRIES,
            period = GoalPeriod.WEEKLY,
            origins = setOf(Origin.DINING_OUT, Origin.TAKEOUT),
            startDate = today,
            createdAt = now,
            updatedAt = now
        )
        val period = GoalPeriodEvaluation(
            periodStart = today,
            periodEnd = today.plusDays(6),
            actualCount = 1,
            targetCount = 2,
            remainingDays = 4,
            isCurrentPeriod = true,
            status = GoalPeriodStatus.ON_TRACK
        )

        composeRule.setContent {
            val base = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(base.density, fontScale = 2.0f)) {
                MorselTheme(darkTheme = true, dynamicColor = false) {
                    GoalsScreen(
                        uiState = GoalsUiState(
                            isLoading = false,
                            activeGoals = listOf(GoalEvaluation(goal, false, period, listOf(period)))
                        ),
                        callbacks = GoalsCallbacks()
                    )
                }
            }
        }

        composeRule.onNodeWithText("Eat out at most twice per week").assertIsDisplayed().performClick()
    }

    @Test
    fun settingsScreen_lightThemeAt200PercentFontScale_passesAtf() {
        composeRule.setContent {
            val base = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(base.density, fontScale = 2.0f)) {
                MorselTheme(darkTheme = false, dynamicColor = false) {
                    SettingsScreen(
                        enabledReminderCount = 2,
                        notificationsBlocked = false,
                        aiStatus = SettingsAiStatus.ReadyAuto,
                        activeGoalCount = 2,
                        bundledFoodSuggestionsEnabled = true,
                        onBundledFoodSuggestionsChange = {},
                        onOpenGoals = {},
                        onOpenSignals = {},
                        onOpenMealNotifications = {},
                        onOpenAiSettings = {},
                        onNavigateBack = {}
                    )
                }
            }
        }

        composeRule.onNodeWithText("Goals").assertIsDisplayed().performClick()
    }
}
