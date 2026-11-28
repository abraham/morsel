package fyi.morsel.ui.settings

import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import fyi.morsel.data.balance.PersonalPhraseOverride
import fyi.morsel.data.balance.PlateCategory
import fyi.morsel.ui.theme.MorselTheme
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SettingsScreenTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Before
    fun setUp() {
        composeRule.enableAccessibilityChecks()
    }

    @Test
    fun settingsScreen_groupsRowsWithoutTopLevelTogglesAndNavigatesToSubPages() {
        var openedFoodSuggestions = false
        var openedMealBalance = false

        composeRule.setContent {
            MorselTheme(dynamicColor = false) {
                SettingsScreen(
                    enabledReminderCount = 2,
                    notificationsBlocked = false,
                    aiStatus = SettingsAiStatus.ReadyAuto,
                    activeGoalCount = 1,
                    savedPlaceCount = 2,
                    bundledFoodSuggestionsEnabled = true,
                    mealBalanceHighlightsEnabled = true,
                    personalPlateRuleCount = 1,
                    onOpenGoals = {},
                    onOpenSignals = {},
                    onOpenLocations = {},
                    onOpenFoodSuggestions = { openedFoodSuggestions = true },
                    onOpenMealBalance = { openedMealBalance = true },
                    onOpenMealNotifications = {},
                    onOpenAiSettings = {},
                    onOpenDeviceSync = {},
                    onOpenWelcomeGuide = {},
                    onNavigateBack = {}
                )
            }
        }

        // Top-level settings should not host inline toggles.
        composeRule.onAllNodes(isToggleable()).assertCountEquals(0)

        composeRule.onNodeWithText("Habits & reminders").assertIsDisplayed()
        composeRule.onNodeWithText("Logging & balance").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Food suggestions").performScrollTo().assertIsDisplayed().performClick()
        assertTrue(openedFoodSuggestions)

        composeRule.onNodeWithText("Meal balance").performScrollTo().assertIsDisplayed().performClick()
        assertTrue(openedMealBalance)

        composeRule.onNodeWithText("AI & sync").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("More info").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Privacy policy").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Terms of service").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun foodSuggestionsSettingsScreen_togglesBundledCatalogPreference() {
        var enabled by mutableStateOf(true)

        composeRule.setContent {
            MorselTheme(dynamicColor = false) {
                FoodSuggestionsSettingsScreen(
                    bundledFoodSuggestionsEnabled = enabled,
                    onBundledFoodSuggestionsChange = { enabled = it },
                    onNavigateBack = {}
                )
            }
        }

        val toggle = composeRule.onNodeWithContentDescription("Built-in food suggestions")
        toggle.assertIsOn().performClick()
        composeRule.waitForIdle()
        toggle.assertIsOff()
        composeRule.onNodeWithText("Only suggest items from your own log history").assertIsDisplayed()
    }

    @Test
    fun mealBalanceSettingsScreen_togglesHighlightsAndDeletesPersonalRule() {
        var highlightsEnabled by mutableStateOf(true)
        var rules by mutableStateOf(
            listOf(
                PersonalPhraseOverride(
                    normalizedPhrase = "sourdough toast",
                    displayPhrase = "Sourdough toast",
                    categories = listOf(PlateCategory.WHOLE_GRAINS),
                    updatedAt = Instant.EPOCH
                )
            )
        )

        composeRule.setContent {
            MorselTheme(dynamicColor = false) {
                MealBalanceSettingsScreen(
                    mealBalanceHighlightsEnabled = highlightsEnabled,
                    onMealBalanceHighlightsChange = { highlightsEnabled = it },
                    personalPlateRules = rules,
                    onDeletePersonalPlateRule = { removed -> rules = rules.filterNot { it == removed } },
                    onNavigateBack = {}
                )
            }
        }

        val toggle = composeRule.onNodeWithContentDescription("Show meal balance highlights")
        toggle.assertIsOn().performClick()
        composeRule.waitForIdle()
        toggle.assertIsOff()

        composeRule.onNodeWithText("Sourdough toast").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Delete rule for Sourdough toast").performScrollTo().performClick()
        composeRule.waitForIdle()

        assertEquals(0, rules.size)
        composeRule.onNodeWithText(
            "No personal plate rules saved yet. Tap any meal’s balance indicator to adjust a food category and remember it for future meals."
        ).performScrollTo().assertIsDisplayed()
    }
}
