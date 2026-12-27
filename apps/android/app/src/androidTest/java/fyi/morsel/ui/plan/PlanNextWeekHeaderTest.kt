package fyi.morsel.ui.plan

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import fyi.morsel.data.EntrySlot
import fyi.morsel.data.ItemType
import fyi.morsel.data.PlannedItemInput
import fyi.morsel.data.WeekDayDraft
import fyi.morsel.data.WeekSlotDraft
import fyi.morsel.ui.theme.MorselTheme
import java.time.LocalDate
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PlanNextWeekHeaderTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val weekStart = LocalDate.of(2026, 11, 30)

    @Before
    fun setUp() {
        composeRule.enableAccessibilityChecks()
    }

    @Test
    fun weekControlsHeader_stepsWeeksSelectsBaseAndExposesResetWhenEdited() {
        var sourceWeeksBack by mutableStateOf<Int?>(1)
        var hasManualEdits by mutableStateOf(false)
        var steppedDelta: Int? = null
        var startDateClicked = false
        var resetCalled = false

        composeRule.setContent {
            MorselTheme(dynamicColor = false) {
                Surface(modifier = Modifier.padding(8.dp)) {
                    WeekControlsHeader(
                        targetWeekStart = weekStart,
                        targetWeekEnd = weekStart.plusDays(6),
                        todayYear = 2026,
                        sourceWeeksBack = sourceWeeksBack,
                        canStepBack = false,
                        canStepForward = true,
                        hasManualEdits = hasManualEdits,
                        locale = Locale.US,
                        onStepWeek = { steppedDelta = it },
                        onPickStartDate = { startDateClicked = true },
                        onSelectBase = { sourceWeeksBack = it },
                        onResetEdits = { resetCalled = true }
                    )
                }
            }
        }

        composeRule.onNodeWithContentDescription("Previous week").assertIsNotEnabled()
        composeRule.onNodeWithContentDescription("Next week").assertIsDisplayed().performClick()
        assertEquals(1, steppedDelta)
        composeRule.onNodeWithContentDescription("Nov 30 – Dec 6. Change start date").assertIsDisplayed().performClick()
        assertTrue(startDateClicked)

        composeRule.onNodeWithText("Base: Last week").assertIsDisplayed().performClick()
        composeRule.onNodeWithText("Reset edits").assertDoesNotExist()
        composeRule.onNodeWithText("Start blank").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertNull(sourceWeeksBack)

        composeRule.runOnIdle { hasManualEdits = true }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Base: Start blank").assertIsDisplayed().performClick()
        composeRule.onNodeWithText("Reset edits").assertIsDisplayed().performClick()
        assertTrue(resetCalled)
    }

    @Test
    fun stickyDayJumpStripAndSwapBanner_dispatchDaySelectionAndCancel() {
        val days = (0L..2L).map { offset ->
            val date = weekStart.plusDays(offset)
            val slots = if (offset == 1L) {
                mapOf(
                    EntrySlot.BREAKFAST to WeekSlotDraft(
                        date = date,
                        slot = EntrySlot.BREAKFAST,
                        items = listOf(PlannedItemInput(ItemType.FOOD, "Oatmeal"))
                    )
                )
            } else {
                emptyMap()
            }
            WeekDayDraft(date = date, isEditable = true, slots = slots)
        }
        var selectedDayIndex by mutableStateOf(0)
        var swapCancelled = false

        composeRule.setContent {
            MorselTheme(dynamicColor = false) {
                Surface {
                    Column(
                        modifier = Modifier.padding(vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        StickyDayJumpStrip(
                            days = days,
                            selectedDayIndex = selectedDayIndex,
                            locale = Locale.US,
                            onSelectDay = { selectedDayIndex = it }
                        )
                        SwapModeBanner(
                            sourceLabel = "Monday Breakfast",
                            onCancel = { swapCancelled = true },
                            modifier = Modifier.padding(horizontal = 16.dp)
                        )
                    }
                }
            }
        }

        composeRule.onNodeWithContentDescription("Tuesday, December 1", substring = true)
            .assertIsDisplayed()
            .performClick()
        assertEquals(1, selectedDayIndex)

        composeRule.onNodeWithText("Tap another slot to swap with Monday Breakfast").assertIsDisplayed()
        composeRule.onNodeWithText("Cancel").assertIsDisplayed().performClick()
        assertTrue(swapCancelled)
    }
}
