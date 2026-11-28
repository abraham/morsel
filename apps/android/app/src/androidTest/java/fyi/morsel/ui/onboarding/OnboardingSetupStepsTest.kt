package fyi.morsel.ui.onboarding

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import fyi.morsel.data.notifications.MealReminderSchedule
import fyi.morsel.data.notifications.MealReminderSlot
import fyi.morsel.ui.theme.MorselTheme
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class OnboardingSetupStepsTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Before
    fun setUp() {
        composeRule.enableAccessibilityChecks()
    }

    @Test
    fun mealRemindersStep_togglesSlotEditsTimeAndShowsPermissionDeniedNote() {
        var permissionDenied by mutableStateOf(false)
        var toggledSlot: Pair<MealReminderSlot, Boolean>? = null
        var editedSlot: MealReminderSlot? = null

        composeRule.setContent {
            MorselTheme(dynamicColor = false) {
                Surface {
                    Column(
                        modifier = Modifier
                            .verticalScroll(rememberScrollState())
                            .padding(24.dp)
                    ) {
                        MealRemindersStep(
                            schedule = MealReminderSchedule.default(),
                            permissionDenied = permissionDenied,
                            is24Hour = true,
                            locale = Locale.US,
                            onToggleSlot = { slot, enabled -> toggledSlot = slot to enabled },
                            onEditTime = { editedSlot = it }
                        )
                    }
                }
            }
        }

        composeRule.onNodeWithContentDescription("Breakfast").performScrollTo().performClick()
        assertEquals(MealReminderSlot.BREAKFAST to true, toggledSlot)

        composeRule.onNodeWithContentDescription("Breakfast reminder time", substring = true)
            .performScrollTo()
            .performClick()
        assertEquals(MealReminderSlot.BREAKFAST, editedSlot)

        composeRule.onNodeWithText("Notification permission is off — you can turn it on anytime in Settings.")
            .assertDoesNotExist()
        composeRule.runOnIdle { permissionDenied = true }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Notification permission is off — you can turn it on anytime in Settings.")
            .performScrollTo()
            .assertIsDisplayed()
    }

    @Test
    fun readyToBeginStep_adaptsToCameraReplayAndAiSupport() {
        var isReplay by mutableStateOf(false)
        var canCapturePhotos by mutableStateOf(false)
        var loggedFirstMeal = false
        var plannedMeals = false

        composeRule.setContent {
            MorselTheme(dynamicColor = false) {
                Surface {
                    Column(
                        modifier = Modifier
                            .verticalScroll(rememberScrollState())
                            .padding(24.dp)
                    ) {
                        ReadyToBeginStep(
                            isReplay = isReplay,
                            canCapturePhotos = canCapturePhotos,
                            supportsOnDeviceAi = true,
                            onLogFirstMeal = { loggedFirstMeal = true },
                            onPlanMeals = { plannedMeals = true }
                        )
                    }
                }
            }
        }

        composeRule.onNodeWithText("Type a quick note about what you ate").assertIsDisplayed()
        composeRule.onNodeWithText("Log your first meal").performClick()
        assertTrue(loggedFirstMeal)

        composeRule.onNodeWithText("Plan meals ahead").performClick()
        assertTrue(plannedMeals)

        composeRule.runOnIdle { canCapturePhotos = true }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Snap a photo or type a quick note").assertIsDisplayed()

        composeRule.runOnIdle { isReplay = true }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Adjust meal balance, reminders, or optional on-device AI anytime in Settings.")
            .assertIsDisplayed()
        composeRule.onNodeWithText("Log your first meal").assertDoesNotExist()
        composeRule.onNodeWithText("Plan meals ahead").assertDoesNotExist()
    }
}
