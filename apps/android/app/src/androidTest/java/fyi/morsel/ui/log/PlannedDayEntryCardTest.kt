package fyi.morsel.ui.log

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import fyi.morsel.data.EntrySlot
import fyi.morsel.data.ItemType
import fyi.morsel.data.PlannedEntry
import fyi.morsel.data.PlannedEntryItem
import fyi.morsel.data.PlannedEntryStatus
import fyi.morsel.ui.theme.MorselTheme
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.util.Locale
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PlannedDayEntryCardTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val now = Instant.parse("2026-11-22T12:00:00Z")
    private val samplePlan = PlannedEntry(
        id = 10L,
        uuid = "plan-10",
        plannedDate = LocalDate.of(2026, 11, 22),
        slot = EntrySlot.LUNCH,
        plannedTime = LocalTime.of(12, 30),
        status = PlannedEntryStatus.PLANNED,
        createdAt = now,
        updatedAt = now,
        items = listOf(
            PlannedEntryItem(
                id = 100L,
                plannedEntryId = 10L,
                position = 0,
                type = ItemType.FOOD,
                description = "Chicken grain bowl"
            ),
            PlannedEntryItem(
                id = 101L,
                plannedEntryId = 10L,
                position = 1,
                type = ItemType.DRINK,
                description = "Sparkling lime water"
            )
        )
    )

    @Before
    fun setUp() {
        composeRule.enableAccessibilityChecks()
    }

    @Test
    fun currentPlannedCard_showsActionsAndInvokesCallbacks() {
        var loggedNow = false
        var loggedWithPhoto = false
        var skipped = false
        var openedActions = false

        composeRule.setContent {
            MorselTheme(dynamicColor = false) {
                Box(modifier = Modifier.padding(16.dp)) {
                    PlannedDayEntryCard(
                        plan = samplePlan,
                        isFuture = false,
                        is24Hour = false,
                        locale = Locale.US,
                        swipeEnabled = false,
                        onLogNow = { loggedNow = true },
                        onLogWithPhoto = { loggedWithPhoto = true },
                        onOpenActions = { openedActions = true },
                        onEdit = {},
                        onSkip = { skipped = true },
                        onDelete = {}
                    )
                }
            }
        }

        composeRule.onNodeWithText("Planned").assertIsDisplayed()
        composeRule.onNodeWithText("Lunch").assertIsDisplayed()
        composeRule.onNodeWithText("Chicken grain bowl").assertIsDisplayed()
        composeRule.onNodeWithText("Sparkling lime water").assertIsDisplayed()

        composeRule.onNodeWithContentDescription("Log planned Lunch").assertIsDisplayed().performClick()
        assertTrue(loggedNow)

        composeRule.onNodeWithText("Log with photo").assertIsDisplayed().performClick()
        assertTrue(loggedWithPhoto)

        composeRule.onNodeWithText("Skip").assertIsDisplayed().performClick()
        assertTrue(skipped)

        composeRule.onNodeWithText("Chicken grain bowl").performClick()
        assertTrue(openedActions)
    }

    @Test
    fun futurePlannedCard_hidesActionButtonsAndOpensEditorOnTap() {
        var edited = false

        composeRule.setContent {
            MorselTheme(dynamicColor = false) {
                Box(modifier = Modifier.padding(16.dp)) {
                    PlannedDayEntryCard(
                        plan = samplePlan,
                        isFuture = true,
                        is24Hour = false,
                        locale = Locale.US,
                        swipeEnabled = false,
                        onLogNow = {},
                        onLogWithPhoto = {},
                        onOpenActions = {},
                        onEdit = { edited = true },
                        onSkip = {},
                        onDelete = {}
                    )
                }
            }
        }

        composeRule.onNodeWithText("Log with photo").assertDoesNotExist()
        composeRule.onNodeWithText("Skip").assertDoesNotExist()
        composeRule.onNodeWithText("Chicken grain bowl").assertIsDisplayed().performClick()
        assertTrue(edited)
    }
}
