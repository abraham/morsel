package fyi.morsel.ui.theme

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import fyi.morsel.data.EntryLocation
import fyi.morsel.data.EntrySlot
import fyi.morsel.data.ItemType
import fyi.morsel.data.LocationSource
import fyi.morsel.data.LogEntry
import fyi.morsel.data.LogItem
import fyi.morsel.data.PlannedEntry
import fyi.morsel.data.PlannedEntryItem
import fyi.morsel.data.PlannedEntryStatus
import fyi.morsel.data.Preparation
import fyi.morsel.data.goals.Goal
import fyi.morsel.data.goals.GoalCategory
import fyi.morsel.data.goals.GoalEvaluation
import fyi.morsel.data.goals.GoalOperator
import fyi.morsel.data.goals.GoalPeriod
import fyi.morsel.data.goals.GoalPeriodEvaluation
import fyi.morsel.data.goals.GoalPeriodStatus
import fyi.morsel.data.goals.GoalTargetUnit
import fyi.morsel.ui.editor.EditorCallbacks
import fyi.morsel.ui.editor.EditorItemUiState
import fyi.morsel.ui.editor.EditorScreen
import fyi.morsel.ui.editor.EditorUiState
import fyi.morsel.ui.goals.GoalsCallbacks
import fyi.morsel.ui.goals.GoalsScreen
import fyi.morsel.ui.goals.GoalsUiState
import fyi.morsel.ui.log.PlannedDayEntryCard
import fyi.morsel.ui.log.SwipeableDayEntryCard
import fyi.morsel.ui.settings.SettingsAiStatus
import fyi.morsel.ui.settings.SettingsScreen
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneOffset
import java.util.Locale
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
            category = GoalCategory.PREPARATION,
            operator = GoalOperator.AT_MOST,
            targetCount = 2,
            targetUnit = GoalTargetUnit.ENTRIES,
            period = GoalPeriod.WEEKLY,
            preparations = setOf(Preparation.DINING_OUT, Preparation.TAKEOUT),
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
                        onOpenGoals = {},
                        onOpenSignals = {},
                        onOpenFoodSuggestions = {},
                        onOpenMealBalance = {},
                        onOpenMealNotifications = {},
                        onOpenAiSettings = {},
                        onNavigateBack = {}
                    )
                }
            }
        }

        composeRule.onNodeWithText("Goals").assertIsDisplayed().performClick()
    }

    @Test
    fun dayEntryCards_darkThemeAt200PercentFontScale_passesAtf() {
        val now = Instant.parse("2026-11-22T14:15:00Z")
        val entry = LogEntry(
            id = 1L,
            uuid = "entry-1",
            slot = EntrySlot.BREAKFAST,
            consumedAt = now,
            location = EntryLocation(label = "Home", source = LocationSource.MANUAL),
            createdAt = now,
            updatedAt = now,
            items = listOf(
                LogItem(
                    id = 10L,
                    uuid = "item-10",
                    entryId = 1L,
                    position = 0,
                    type = ItemType.FOOD,
                    preparation = Preparation.HOMEMADE,
                    description = "Granola with berries",
                    createdAt = now,
                    updatedAt = now,
                    photos = emptyList()
                ),
                LogItem(
                    id = 11L,
                    uuid = "item-11",
                    entryId = 1L,
                    position = 1,
                    type = ItemType.DRINK,
                    preparation = Preparation.TAKEOUT,
                    description = "Iced matcha latte",
                    createdAt = now,
                    updatedAt = now,
                    photos = emptyList()
                )
            )
        )
        val plan = PlannedEntry(
            id = 2L,
            uuid = "plan-2",
            plannedDate = LocalDate.of(2026, 11, 22),
            slot = EntrySlot.LUNCH,
            plannedTime = LocalTime.of(12, 30),
            status = PlannedEntryStatus.PLANNED,
            createdAt = now,
            updatedAt = now,
            items = listOf(
                PlannedEntryItem(
                    id = 20L,
                    plannedEntryId = 2L,
                    position = 0,
                    type = ItemType.FOOD,
                    description = "Chicken grain bowl"
                )
            )
        )

        composeRule.setContent {
            val base = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(base.density, fontScale = 2.0f)) {
                MorselTheme(darkTheme = true, dynamicColor = false) {
                    Surface {
                        Column(
                            modifier = Modifier
                                .verticalScroll(rememberScrollState())
                                .padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            SwipeableDayEntryCard(
                                entry = entry,
                                isToday = true,
                                zoneId = ZoneOffset.UTC,
                                imageLoader = null,
                                swipeEnabled = false,
                                onClick = {},
                                onAddItem = {},
                                onDelete = {}
                            )
                            PlannedDayEntryCard(
                                plan = plan,
                                isFuture = false,
                                is24Hour = false,
                                locale = Locale.US,
                                swipeEnabled = false,
                                onLogNow = {},
                                onLogWithPhoto = {},
                                onOpenActions = {},
                                onEdit = {},
                                onSkip = {},
                                onDelete = {}
                            )
                        }
                    }
                }
            }
        }

        composeRule.onNodeWithText("Granola with berries").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Add item").performScrollTo().assertIsDisplayed().performClick()
        composeRule.onNodeWithText("Skip").performScrollTo().assertIsDisplayed().performClick()
    }

    @Test
    fun editorScreen_lightThemeAt200PercentFontScale_passesAtf() {
        val now = Instant.parse("2026-11-22T18:30:00Z")

        composeRule.setContent {
            val base = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(base.density, fontScale = 2.0f)) {
                MorselTheme(darkTheme = false, dynamicColor = false) {
                    EditorScreen(
                        uiState = EditorUiState(
                            isEditMode = true,
                            isLoading = false,
                            slot = EntrySlot.DINNER,
                            items = listOf(
                                EditorItemUiState(
                                    localId = 0,
                                    existingItemId = 1L,
                                    itemType = ItemType.FOOD,
                                    preparation = Preparation.HOMEMADE,
                                    description = "Tonkotsu ramen"
                                )
                            ),
                            consumedAt = now,
                            location = EntryLocation(
                                label = "Home",
                                address = "123 Maple St",
                                source = LocationSource.MANUAL
                            ),
                            createdAt = now,
                            updatedAt = now.plusSeconds(120)
                        ),
                        clock = Clock.fixed(now, ZoneOffset.UTC),
                        zoneId = ZoneOffset.UTC,
                        imageLoader = null,
                        canAddFromCamera = true,
                        callbacks = EditorCallbacks()
                    )
                }
            }
        }

        composeRule.onNodeWithText("Tonkotsu ramen").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Change eaten time:", substring = true)
            .performScrollTo()
            .assertIsDisplayed()
        composeRule.onNodeWithText("Home").performScrollTo().assertIsDisplayed()
    }
}
