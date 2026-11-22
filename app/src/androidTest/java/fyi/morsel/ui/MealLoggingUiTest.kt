package fyi.morsel.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import fyi.morsel.MorselApp
import fyi.morsel.data.ItemRepository
import fyi.morsel.data.RoomTransactionRunner
import fyi.morsel.data.db.MorselDatabase
import fyi.morsel.ui.theme.MorselTheme
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MealLoggingUiTest {
    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var database: MorselDatabase
    private lateinit var repository: ItemRepository
    private val fixedClock = Clock.fixed(Instant.parse("2026-11-21T12:00:00Z"), ZoneOffset.UTC)

    @Before
    fun setUp() {
        // Runs Google's Accessibility Test Framework on every interaction (labels, touch targets, contrast).
        composeRule.enableAccessibilityChecks()
        database = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(),
            MorselDatabase::class.java
        ).build()
        repository = ItemRepository(
            itemDao = database.itemDao(),
            transactionRunner = RoomTransactionRunner(database),
            clock = fixedClock
        )
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun createEditDeleteAndUndoMealFlow() {
        composeRule.setContent {
            MorselTheme(dynamicColor = false) {
                MorselApp(
                    itemRepository = repository,
                    clock = fixedClock,
                    fixedZoneId = ZoneOffset.UTC
                )
            }
        }

        // Empty state is shown initially.
        awaitDisplayed("Nothing logged yet")

        // Create a meal via the FAB menu.
        composeRule.onNodeWithContentDescription("Log food or drink").performClick()
        composeRule.onNodeWithText("Log food", useUnmergedTree = true).performClick()
        composeRule.onNodeWithText("Save").assertIsNotEnabled()
        composeRule.onNodeWithText("What did you eat?").performTextInput("Avocado toast")
        composeRule.onNodeWithText("Save").assertIsEnabled().performClick()

        // Row appears under Today header.
        composeRule.onNodeWithText("Today").assertIsDisplayed()
        composeRule.onNodeWithText("Avocado toast").assertIsDisplayed()

        // Edit the meal.
        composeRule.onNodeWithText("Avocado toast").performClick()
        composeRule.onNodeWithText("Edit meal").assertIsDisplayed()
        composeRule.onNodeWithText("Avocado toast").performTextClearance()
        composeRule.onNodeWithText("What did you eat?").performTextInput("Avocado toast with egg")
        composeRule.onNodeWithText("Save").performClick()

        composeRule.onNodeWithText("Avocado toast with egg").assertIsDisplayed()

        // Delete from editor and undo from snackbar.
        composeRule.onNodeWithText("Avocado toast with egg").performClick()
        composeRule.onNodeWithContentDescription("Delete meal").performClick()

        composeRule.onNodeWithText("Meal deleted").assertIsDisplayed()
        composeRule.onNodeWithText("Undo").performClick()

        composeRule.onNodeWithText("Avocado toast with egg").assertIsDisplayed()
    }

    @Test
    fun createFilterSwitchAndDeleteDrinkFlow() {
        composeRule.setContent {
            MorselTheme(dynamicColor = false) {
                MorselApp(
                    itemRepository = repository,
                    clock = fixedClock,
                    fixedZoneId = ZoneOffset.UTC
                )
            }
        }

        awaitDisplayed("Nothing logged yet")

        // Log a drink directly into the editor.
        composeRule.onNodeWithContentDescription("Log food or drink").performClick()
        composeRule.onNodeWithText("Log drink", useUnmergedTree = true).performClick()
        composeRule.onNodeWithText("Log drink").assertIsDisplayed()
        composeRule.onNodeWithText("What did you drink?").performTextInput("Oat milk latte")
        composeRule.onNodeWithText("Save").assertIsEnabled().performClick()

        composeRule.onNodeWithText("Oat milk latte").assertIsDisplayed()

        // Log a meal so both types exist and the type filter appears.
        composeRule.onNodeWithContentDescription("Log food or drink").performClick()
        composeRule.onNodeWithText("Log food", useUnmergedTree = true).performClick()
        composeRule.onNodeWithText("What did you eat?").performTextInput("Sourdough toast")
        composeRule.onNodeWithText("Save").performClick()

        composeRule.onNodeWithText("Sourdough toast").assertIsDisplayed()
        composeRule.onNodeWithText("Drinks").assertIsDisplayed().performClick()
        composeRule.onNodeWithText("Oat milk latte").assertIsDisplayed()
        composeRule.onNodeWithText("Sourdough toast").assertDoesNotExist()

        // Edit the drink, switch types and back, delete, and undo.
        composeRule.onNodeWithText("Oat milk latte").performClick()
        composeRule.onNodeWithText("Edit drink").assertIsDisplayed()
        composeRule.onNodeWithText("Food").performClick()
        composeRule.onNodeWithText("Edit meal").assertIsDisplayed()
        composeRule.onNodeWithText("Drink").performClick()
        composeRule.onNodeWithText("Edit drink").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Delete drink").performClick()

        composeRule.onNodeWithText("Drink deleted").assertIsDisplayed()
        composeRule.onNodeWithText("Undo").performClick()
        composeRule.onNodeWithText("Oat milk latte").assertIsDisplayed()
    }

    @Test
    fun mealWithMultiplePhotos_displaysPlusCountBadge() {
        kotlinx.coroutines.runBlocking {
            repository.createItem(
                description = "Dim sum spread",
                photoFileNames = listOf("a.enc", "b.enc", "c.enc")
            )
        }

        composeRule.setContent {
            MorselTheme(dynamicColor = false) {
                MorselApp(
                    itemRepository = repository,
                    clock = fixedClock,
                    fixedZoneId = ZoneOffset.UTC
                )
            }
        }

        awaitDisplayed("Dim sum spread")
        composeRule.onNodeWithContentDescription("Meal photo, plus 2 more").assertIsDisplayed()
    }

    /**
     * The first screen can be composed before the test activity's window is visible, so asserting
     * immediately is flaky; wait for it to actually be on screen.
     */
    private fun awaitDisplayed(text: String) {
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() &&
                composeRule.onNodeWithText(text).isDisplayed()
        }
    }
}
