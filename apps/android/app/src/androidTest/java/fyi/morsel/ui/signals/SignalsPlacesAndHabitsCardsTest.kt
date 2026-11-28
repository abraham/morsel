package fyi.morsel.ui.signals

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import fyi.morsel.R
import fyi.morsel.data.PlaceKey
import fyi.morsel.data.Preparation
import fyi.morsel.data.signals.AiAssistSummary
import fyi.morsel.data.signals.CaptureFlowMix
import fyi.morsel.data.signals.EditUndoSummary
import fyi.morsel.data.signals.LogTimelinessSummary
import fyi.morsel.data.signals.LoggingHabitsSignal
import fyi.morsel.data.signals.PlaceHabitSummary
import fyi.morsel.data.signals.PlacesHabitsSignal
import fyi.morsel.data.signals.PreparationShare
import fyi.morsel.data.signals.PrimaryPlaceSplit
import fyi.morsel.data.signals.ReminderResponsivenessSummary
import fyi.morsel.ui.theme.MorselTheme
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SignalsPlacesAndHabitsCardsTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Before
    fun setUp() {
        composeRule.enableAccessibilityChecks()
    }

    @Test
    fun placesHabitsCard_rendersTopPlacesHomeSplitAndPreparationMix() {
        composeRule.setContent {
            MorselTheme(dynamicColor = false) {
                PlacesHabitsCard(
                    signal = PlacesHabitsSignal(
                        totalEntries = 10,
                        taggedEntryCount = 8,
                        taggedPercent = 80,
                        topPlaces = listOf(
                            PlaceHabitSummary(
                                placeKey = PlaceKey.Labeled("home", null, null),
                                displayLabel = "Home",
                                count = 6,
                                shareOfTaggedPercent = 75
                            )
                        ),
                        primaryPlaceSplit = PrimaryPlaceSplit(
                            label = "Home",
                            isHome = true,
                            primaryCount = 6,
                            otherCount = 2,
                            primaryPercent = 75,
                            otherPercent = 25
                        ),
                        preparationMix = listOf(
                            PreparationShare(Preparation.HOMEMADE, count = 7, sharePercent = 70),
                            PreparationShare(Preparation.TAKEOUT, count = 3, sharePercent = 30)
                        )
                    ),
                    onInfoClick = {}
                )
            }
        }

        val activity = composeRule.activity
        composeRule.onNodeWithText(activity.getString(R.string.signals_places_headline, 80)).assertIsDisplayed()
        composeRule.onNodeWithText(activity.getString(R.string.signals_places_row_rank, 1, "Home")).assertIsDisplayed()
        composeRule.onNodeWithText(activity.getString(R.string.signals_places_split_home, 75, 25)).assertIsDisplayed()
    }

    @Test
    fun loggingHabitsCard_showsPausedResumeActionAndPopulatedMetrics() {
        var settingsClicks = 0
        composeRule.setContent {
            MorselTheme(dynamicColor = false) {
                Column {
                    LoggingHabitsCard(
                        signal = null,
                        actionCollectionEnabled = false,
                        hasActionEventsInWindow = false,
                        locale = Locale.US,
                        onOpenSignalSettings = { settingsClicks += 1 },
                        onInfoClick = {}
                    )
                    LoggingHabitsCard(
                        signal = LoggingHabitsSignal(
                            timeliness = LogTimelinessSummary(
                                sampleCount = 12,
                                medianLogDelayMinutes = 10,
                                inTheMomentPercent = 75,
                                retroactivePercent = 25,
                                fromActionEvents = true
                            ),
                            captureFlowMix = CaptureFlowMix(
                                totalCount = 12,
                                cameraFirstPercent = 50,
                                textFirstPercent = 40,
                                notificationDeepLinkPercent = 10
                            ),
                            editUndo = EditUndoSummary(editedCount = 3, deletedCount = 1, deleteUndoneCount = 1),
                            reminderResponsiveness = ReminderResponsivenessSummary(
                                remindersFired = 6,
                                remindersTapped = 4,
                                loggedFromReminder = 3,
                                remindersAutoSuppressed = 2
                            ),
                            aiAssist = AiAssistSummary(
                                prefillsGenerated = 5,
                                acceptedUnchangedCount = 3,
                                editedCount = 1,
                                clearedCount = 1,
                                cancelledCount = 0,
                                keptPercent = 80,
                                medianLatencyMs = 1_200L,
                                typeSuggestionsAccepted = 2,
                                typeSuggestionsDismissed = 1
                            ),
                            hasEnabledReminders = true
                        ),
                        actionCollectionEnabled = true,
                        hasActionEventsInWindow = true,
                        locale = Locale.US,
                        onOpenSignalSettings = {},
                        onInfoClick = {}
                    )
                }
            }
        }

        val activity = composeRule.activity
        composeRule.onNodeWithText(activity.getString(R.string.signals_habits_resume_action)).performClick()
        assertEquals(1, settingsClicks)

        composeRule.onNodeWithText(activity.getString(R.string.signals_habits_capture_mix, 50, 40, 10))
            .assertIsDisplayed()
        composeRule.onNodeWithText(activity.getString(R.string.signals_habits_edit_undo, 3, 1, 1)).assertIsDisplayed()
        composeRule.onNodeWithText(activity.getString(R.string.signals_habits_ai_breakdown, 3, 1, 1, 0))
            .assertIsDisplayed()
    }
}
