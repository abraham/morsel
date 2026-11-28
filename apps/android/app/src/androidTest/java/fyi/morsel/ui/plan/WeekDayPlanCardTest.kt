package fyi.morsel.ui.plan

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
import fyi.morsel.data.EntrySlot
import fyi.morsel.data.ItemType
import fyi.morsel.data.PlannedItemInput
import fyi.morsel.data.WeekDayDraft
import fyi.morsel.data.WeekSlotDraft
import fyi.morsel.data.WeekSlotSeedSource
import fyi.morsel.ui.theme.MorselTheme
import java.time.LocalDate
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class WeekDayPlanCardTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val today = LocalDate.of(2026, 11, 26)
    private val monday = LocalDate.of(2026, 11, 30)

    @Before
    fun setUp() {
        composeRule.enableAccessibilityChecks()
    }

    @Test
    fun pastDayCard_displaysPastDayLabelWithoutEditableSlotControls() {
        val pastDay = WeekDayDraft(
            date = LocalDate.of(2026, 11, 24),
            isEditable = false,
            slots = emptyMap()
        )

        composeRule.setContent {
            MorselTheme(dynamicColor = false) {
                Surface(modifier = Modifier.padding(16.dp)) {
                    WeekDayPlanCard(
                        day = pastDay,
                        today = today,
                        locale = Locale.US,
                        swapOrigin = null,
                        dayBalance = null,
                        slotBalances = emptyMap(),
                        onTapSlot = {},
                        onStartSwap = {},
                        onClearSlot = {}
                    )
                }
            }
        }

        composeRule.onNodeWithText("Past day").assertIsDisplayed()
        composeRule.onNodeWithText("Add snack").assertDoesNotExist()
        composeRule.onNodeWithText("Tap to plan").assertDoesNotExist()
    }

    @Test
    fun editableDayCard_showsProvenanceSnackMenuSwapAndClearActions() {
        val editableDay = WeekDayDraft(
            date = monday,
            isEditable = true,
            slots = mapOf(
                EntrySlot.BREAKFAST to WeekSlotDraft(
                    date = monday,
                    slot = EntrySlot.BREAKFAST,
                    items = listOf(PlannedItemInput(ItemType.FOOD, "Avocado toast")),
                    source = WeekSlotSeedSource.PREVIOUS_WEEK_LOGGED
                ),
                EntrySlot.LUNCH to WeekSlotDraft(
                    date = monday,
                    slot = EntrySlot.LUNCH,
                    items = listOf(PlannedItemInput(ItemType.FOOD, "Lentil soup")),
                    source = WeekSlotSeedSource.EXISTING_TARGET_PLAN
                ),
                EntrySlot.DINNER to WeekSlotDraft(date = monday, slot = EntrySlot.DINNER)
            )
        )
        var swapOrigin by mutableStateOf<WeekSlotKey?>(null)
        var tappedSlot: EntrySlot? = null
        var swapStartedSlot: EntrySlot? = null
        var clearedSlot: EntrySlot? = null

        composeRule.setContent {
            MorselTheme(dynamicColor = false) {
                Surface {
                    Column(
                        modifier = Modifier
                            .verticalScroll(rememberScrollState())
                            .padding(16.dp)
                    ) {
                        WeekDayPlanCard(
                            day = editableDay,
                            today = today,
                            locale = Locale.US,
                            swapOrigin = swapOrigin,
                            dayBalance = null,
                            slotBalances = emptyMap(),
                            onTapSlot = { tappedSlot = it },
                            onStartSwap = {
                                swapStartedSlot = it
                                swapOrigin = WeekSlotKey(monday, it)
                            },
                            onClearSlot = { clearedSlot = it }
                        )
                    }
                }
            }
        }

        composeRule.onNodeWithText("· From last week").assertIsDisplayed()
        composeRule.onNodeWithText("· Already planned").assertIsDisplayed()
        composeRule.onNodeWithText("Tap to plan").assertIsDisplayed()

        // Add snack opens dropdown when both morning and afternoon snacks are empty.
        composeRule.onNodeWithText("Add snack").performScrollTo().performClick()
        composeRule.onNodeWithText("Afternoon snack").assertIsDisplayed().performClick()
        assertEquals(EntrySlot.AFTERNOON_SNACK, tappedSlot)

        // Clear and swap actions on populated slots.
        composeRule.onNodeWithContentDescription("Clear Lunch").performScrollTo().performClick()
        assertEquals(EntrySlot.LUNCH, clearedSlot)

        composeRule.onNodeWithContentDescription("Swap Breakfast with another entry slot")
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()
        assertEquals(EntrySlot.BREAKFAST, swapStartedSlot)

        // While swap mode is active, empty slots show swap prompt and Add snack / clear icons hide.
        composeRule.onNodeWithText("Tap to swap here").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Add snack").assertDoesNotExist()
        composeRule.onNodeWithContentDescription("Clear Lunch").assertDoesNotExist()
    }
}
