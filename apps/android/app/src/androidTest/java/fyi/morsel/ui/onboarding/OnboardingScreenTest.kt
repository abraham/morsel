package fyi.morsel.ui.onboarding

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import fyi.morsel.data.EntrySlot
import fyi.morsel.data.ItemType
import fyi.morsel.data.balance.MealBalanceCalculator
import fyi.morsel.data.balance.MealBalanceParser
import fyi.morsel.ui.theme.MorselTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class OnboardingScreenTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Before
    fun enableAccessibilityChecks() {
        composeRule.enableAccessibilityChecks()
    }

    @Test
    fun fourStepWalkthrough_togglesBalanceOpensAboutSheetAndFinishesCleanly() {
        val sample = OnboardingUiState.DEFAULT_SAMPLE_MEAL_DESCRIPTION
        val parsed = MealBalanceParser().parseItem(sample, ItemType.FOOD)
        val summary = MealBalanceCalculator.evaluateSlot(EntrySlot.LUNCH, listOf(parsed))
        var uiState by mutableStateOf(
            OnboardingUiState(
                isReplay = false,
                mealBalanceHighlightsEnabled = true,
                sampleMealDescription = sample,
                sampleSlotSummary = summary,
                supportsOnDeviceAi = true,
                canCapturePhotos = true
            )
        )
        var finishedToLog = 0

        composeRule.setContent {
            MorselTheme(dynamicColor = false) {
                OnboardingScreen(
                    uiState = uiState,
                    callbacks = OnboardingCallbacks(
                        onToggleMealBalanceHighlights = { enabled ->
                            uiState = uiState.copy(mealBalanceHighlightsEnabled = enabled)
                        },
                        onFinishToLog = { finishedToLog += 1 }
                    )
                )
            }
        }

        // Step 1: Welcome & privacy.
        composeRule.onNodeWithText("A calm, private food journal").assertIsDisplayed()
        composeRule.onNodeWithText("Next").performClick()

        // Step 2: Interactive Meal Balance preview + Healthy Eating Plate about sheet.
        composeRule.onNodeWithText("Balance your plate, gently").assertIsDisplayed()
        composeRule.onNodeWithText("Show meal balance highlights").performScrollTo().performClick()
        assertFalse(uiState.mealBalanceHighlightsEnabled)
        composeRule.onNodeWithText("Show meal balance highlights").performScrollTo().performClick()
        assertTrue(uiState.mealBalanceHighlightsEnabled)

        composeRule.onNodeWithText("About the Healthy Eating Plate").performScrollTo().performClick()
        composeRule.onNodeWithText("Healthy Eating Plate").assertIsDisplayed()
        composeRule.onNodeWithText("Got it").performScrollTo().performClick()

        composeRule.onNodeWithText("Next").performClick()

        // Step 3: Gentle meal reminders.
        composeRule.onNodeWithText("Gentle meal reminders").assertIsDisplayed()
        composeRule.onNodeWithText("Breakfast").assertIsDisplayed()
        composeRule.onNodeWithText("Next").performClick()

        // Step 4: Ready to begin + AI availability note.
        composeRule.onNodeWithText("You’re ready to begin").assertIsDisplayed()
        composeRule.onNodeWithText("Log your first meal").assertIsDisplayed()
        composeRule.onNodeWithText("Plan meals ahead").assertIsDisplayed()
        composeRule.onNodeWithText("on-device AI", substring = true).performScrollTo().assertIsDisplayed()

        // Back navigates cleanly to Step 3 and forward again.
        composeRule.onNodeWithText("Back").performClick()
        composeRule.onNodeWithText("Gentle meal reminders").assertIsDisplayed()
        composeRule.onNodeWithText("Next").performClick()

        composeRule.onNodeWithText("Go to my log").performClick()
        assertEquals(1, finishedToLog)
    }

    @Test
    fun skipFromFirstStep_invokesSkipCallbackImmediately() {
        var skipCount = 0
        composeRule.setContent {
            MorselTheme(dynamicColor = false) {
                OnboardingScreen(
                    uiState = OnboardingUiState(isReplay = false),
                    callbacks = OnboardingCallbacks(onSkip = { skipCount += 1 })
                )
            }
        }

        composeRule.onNodeWithText("Skip").performClick()
        assertEquals(1, skipCount)
    }

    @Test
    fun replayMode_showsCloseAndDoneAndHidesQuickStartCardsAndUnsupportedAiNote() {
        var doneCount = 0
        composeRule.setContent {
            MorselTheme(dynamicColor = false) {
                OnboardingScreen(
                    uiState = OnboardingUiState(isReplay = true, supportsOnDeviceAi = false),
                    callbacks = OnboardingCallbacks(onFinishToLog = { doneCount += 1 }),
                    initialPage = 3
                )
            }
        }

        composeRule.onNodeWithContentDescription("Close").assertIsDisplayed()
        composeRule.onNodeWithText("Log your first meal").assertDoesNotExist()
        composeRule.onNodeWithText("on-device AI", substring = true).assertDoesNotExist()
        composeRule.onNodeWithText("Done").performClick()
        assertEquals(1, doneCount)
    }

    @Test
    fun settingsWelcomeGuideRow_triggersReplayCallbackWithAccessibilityChecks() {
        var openedGuide = 0
        composeRule.setContent {
            MorselTheme(dynamicColor = false) {
                fyi.morsel.ui.settings.SettingsScreen(
                    enabledReminderCount = 0,
                    notificationsBlocked = false,
                    aiStatus = fyi.morsel.ui.settings.SettingsAiStatus.Unavailable,
                    onOpenMealNotifications = {},
                    onOpenAiSettings = {},
                    onOpenWelcomeGuide = { openedGuide += 1 },
                    onNavigateBack = {}
                )
            }
        }

        composeRule.onNodeWithText("Welcome guide").performScrollTo().performClick()
        assertEquals(1, openedGuide)

        composeRule.onNodeWithText("Privacy policy").performScrollTo().performClick()
        composeRule.onNodeWithText("Open on morsel.fyi").assertIsDisplayed()
        composeRule.onNodeWithText("Close").performClick()

        composeRule.onNodeWithText("Terms of service").performScrollTo().performClick()
        composeRule.onNodeWithText("Open on morsel.fyi").assertIsDisplayed()
        composeRule.onNodeWithText("Close").performClick()
    }

    @Test
    fun onboardingStepOne_opensBundledPrivacyPolicyAndTermsSheets() {
        composeRule.setContent {
            MorselTheme(dynamicColor = false) {
                OnboardingScreen(
                    uiState = OnboardingUiState(isReplay = false),
                    callbacks = OnboardingCallbacks()
                )
            }
        }

        composeRule.onNodeWithText("Privacy policy").performScrollTo().performClick()
        composeRule.onNodeWithText("Open on morsel.fyi").assertIsDisplayed()
        composeRule.onNodeWithText("Close").performClick()

        composeRule.onNodeWithText("Terms of service").performScrollTo().performClick()
        composeRule.onNodeWithText("Open on morsel.fyi").assertIsDisplayed()
        composeRule.onNodeWithText("Close").performClick()
    }
}
