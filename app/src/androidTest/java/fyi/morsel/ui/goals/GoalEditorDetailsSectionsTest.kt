package fyi.morsel.ui.goals

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import fyi.morsel.data.goals.GoalBaseline
import fyi.morsel.data.goals.GoalCategory
import fyi.morsel.data.goals.GoalOperator
import fyi.morsel.data.goals.GoalPeriod
import fyi.morsel.data.goals.GoalRepository
import fyi.morsel.data.goals.GoalStatus
import fyi.morsel.data.goals.GoalTargetUnit
import fyi.morsel.ui.theme.MorselTheme
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class GoalEditorDetailsSectionsTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val startDate = LocalDate.of(2026, 11, 22)

    @Before
    fun setUp() {
        composeRule.enableAccessibilityChecks()
    }

    @Test
    fun measurableTargetSection_handlesOperatorStepperBoundsUnitsAndBaseline() {
        var uiState by mutableStateOf(
            GoalEditorUiState(
                startDate = startDate,
                category = GoalCategory.PREPARATION,
                operator = GoalOperator.AT_MOST,
                targetCount = GoalRepository.MIN_TARGET_COUNT,
                targetUnit = GoalTargetUnit.ENTRIES,
                period = GoalPeriod.WEEKLY,
                baseline = GoalBaseline(averagePerPeriod = 3.5f, activeDaysSampled = 20)
            )
        )

        composeRule.setContent {
            MorselTheme(dynamicColor = false) {
                Surface(modifier = Modifier.padding(16.dp)) {
                    MeasurableTargetSection(
                        uiState = uiState,
                        callbacks = GoalEditorCallbacks(
                            onOperatorChange = { uiState = uiState.copy(operator = it) },
                            onTargetCountChange = { uiState = uiState.copy(targetCount = it) },
                            onTargetUnitChange = { uiState = uiState.copy(targetUnit = it) }
                        )
                    )
                }
            }
        }

        composeRule.onNodeWithText("Your last 4 weeks: avg 3.5 meals/week").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Decrease target").assertIsNotEnabled()
        composeRule.onNodeWithContentDescription("Increase target").assertIsEnabled().performClick()
        composeRule.waitForIdle()
        assertEquals(GoalRepository.MIN_TARGET_COUNT + 1, uiState.targetCount)

        composeRule.onNodeWithText("At least").performClick()
        assertEquals(GoalOperator.AT_LEAST, uiState.operator)

        composeRule.onNodeWithText("Days").performClick()
        assertEquals(GoalTargetUnit.DAYS, uiState.targetUnit)
    }

    @Test
    fun timeBoundAndRelevantSections_handleCustomEndDateAndPinLimit() {
        var uiState by mutableStateOf(
            GoalEditorUiState(
                startDate = startDate,
                period = GoalPeriod.WEEKLY,
                durationPreset = GoalDurationPreset.CUSTOM,
                endDate = LocalDate.of(2026, 12, 20),
                title = "Cook at home",
                pinnedToHome = false,
                canPinMore = false,
                status = GoalStatus.ACTIVE
            )
        )
        var reopenedPicker = false
        var selectedPeriod: GoalPeriod? = null

        composeRule.setContent {
            MorselTheme(dynamicColor = false) {
                Surface {
                    Column(
                        modifier = Modifier
                            .verticalScroll(rememberScrollState())
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(16.dp)
                    ) {
                        TimeBoundSection(
                            uiState = uiState,
                            onPeriodChange = {
                                selectedPeriod = it
                                uiState = uiState.copy(period = it)
                            },
                            onDurationPresetChange = { uiState = uiState.copy(durationPreset = it) },
                            onOpenEndDatePicker = { reopenedPicker = true }
                        )
                        RelevantDetailsSection(
                            uiState = uiState,
                            onTitleChange = { uiState = uiState.copy(title = it) },
                            onMotivationNoteChange = { uiState = uiState.copy(motivationNote = it) },
                            onPinnedChange = { uiState = uiState.copy(pinnedToHome = it) }
                        )
                    }
                }
            }
        }

        composeRule.onNodeWithText("Daily").performScrollTo().performClick()
        assertEquals(GoalPeriod.DAILY, selectedPeriod)

        composeRule.onNodeWithText("Ends ", substring = true).performScrollTo().performClick()
        assertTrue(reopenedPicker)

        composeRule.onNodeWithText("Unpin another goal to pin this one (max 3)")
            .performScrollTo()
            .assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Pin progress chip to Log")
            .performScrollTo()
            .assertIsNotEnabled()
    }

    @Test
    fun editLifecycleSection_adaptsLabelsToStatusAndDispatchesActions() {
        var status by mutableStateOf(GoalStatus.ACTIVE)
        var toggled = false
        var archived = false
        var deleted = false

        composeRule.setContent {
            MorselTheme(dynamicColor = false) {
                Surface(modifier = Modifier.padding(16.dp)) {
                    EditLifecycleSection(
                        status = status,
                        isSaving = false,
                        onTogglePauseResume = {
                            toggled = true
                            status = if (status == GoalStatus.PAUSED) GoalStatus.ACTIVE else GoalStatus.PAUSED
                        },
                        onArchive = {
                            archived = true
                            status = GoalStatus.ARCHIVED
                        },
                        onDelete = { deleted = true }
                    )
                }
            }
        }

        composeRule.onNodeWithText("Pause goal").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertTrue(toggled)
        composeRule.onNodeWithText("Resume goal").assertIsDisplayed()

        composeRule.onNodeWithText("Archive goal").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertTrue(archived)
        composeRule.onNodeWithText("Archive goal").assertDoesNotExist()

        composeRule.onNodeWithText("Delete goal").assertIsDisplayed().performClick()
        assertTrue(deleted)
    }
}
