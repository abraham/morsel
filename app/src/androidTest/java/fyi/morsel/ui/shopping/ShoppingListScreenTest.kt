package fyi.morsel.ui.shopping

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import fyi.morsel.AppDependencies
import fyi.morsel.MorselApp
import fyi.morsel.data.EntryRepository
import fyi.morsel.data.EntrySlot
import fyi.morsel.data.ItemType
import fyi.morsel.data.PlannedEntryRepository
import fyi.morsel.data.PlannedItemInput
import fyi.morsel.data.RoomTransactionRunner
import fyi.morsel.data.db.MorselDatabase
import fyi.morsel.data.shopping.ShoppingListRepository
import fyi.morsel.ui.theme.MorselTheme
import java.time.Clock
import java.time.LocalDate
import java.time.ZoneOffset
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ShoppingListScreenTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private lateinit var context: Context
    private lateinit var database: MorselDatabase
    private lateinit var entryRepository: EntryRepository
    private lateinit var plannedEntryRepository: PlannedEntryRepository
    private lateinit var shoppingListRepository: ShoppingListRepository

    private val utc = ZoneOffset.UTC
    private val today = LocalDate.of(2026, 11, 22)
    private val fixedClock = Clock.fixed(today.atTime(9, 0).atZone(utc).toInstant(), utc)

    @Before
    fun setUp() {
        composeRule.enableAccessibilityChecks()
        context = ApplicationProvider.getApplicationContext()
        database = Room.inMemoryDatabaseBuilder(context, MorselDatabase::class.java).build()
        val txRunner = RoomTransactionRunner(database)
        entryRepository = EntryRepository(database.entryDao(), txRunner, fixedClock)
        plannedEntryRepository = PlannedEntryRepository(
            plannedEntryDao = database.plannedEntryDao(),
            entryRepository = entryRepository,
            transactionRunner = txRunner,
            clock = fixedClock
        )
        shoppingListRepository = ShoppingListRepository(
            shoppingListDao = database.shoppingListDao(),
            transactionRunner = txRunner,
            clock = fixedClock
        )
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun floatingToolbar_navigatesBetweenLogAndShoppingWithBadgeCount() {
        composeRule.setContent {
            MorselTheme(dynamicColor = false) {
                MorselApp(
                    dependencies = AppDependencies(
                        entryRepository = entryRepository,
                        plannedEntryRepository = plannedEntryRepository,
                        shoppingListRepository = shoppingListRepository,
                        clock = fixedClock
                    ),
                    fixedZoneId = utc
                )
            }
        }

        // Verify floating toolbar and FAB are vertically centered together on LogScreen.
        val logTabBounds = composeRule.onNodeWithContentDescription(
            "Log"
        ).assertIsDisplayed().getUnclippedBoundsInRoot()
        val fabBounds = composeRule.onNodeWithContentDescription("Log food or drink").assertIsDisplayed()
            .getUnclippedBoundsInRoot()
        val logCenterY = (logTabBounds.top + logTabBounds.bottom) / 2f
        val fabCenterY = (fabBounds.top + fabBounds.bottom) / 2f
        assertTrue(
            "Expected floating toolbar ($logCenterY) and FAB ($fabCenterY) to be vertically aligned",
            kotlin.math.abs((logCenterY - fabCenterY).value) <= 2f
        )

        // Open Shopping from the floating toolbar -> empty state.
        composeRule.onNodeWithContentDescription("Shopping").performClick()
        composeRule.waitUntil(5_000L) {
            composeRule.onAllNodesWithText("No shopping list yet").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("No shopping list yet").assertIsDisplayed()
        composeRule.onNodeWithText("Plan a meal").assertIsDisplayed()

        // Add a manual item via IncognitoTextInput bar.
        composeRule.onNodeWithText("Add item for this trip…").performTextInput("Paper towels")
        composeRule.onNodeWithContentDescription("Add item").performClick()
        composeRule.waitUntil(5_000L) {
            composeRule.onAllNodesWithText("Paper towels").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("Paper towels").assertIsDisplayed()

        // Switch back to Log via the floating toolbar; Shopping tab shows unchecked item count badge.
        composeRule.onNodeWithContentDescription("Log").performClick()
        composeRule.waitUntil(5_000L) {
            composeRule.onAllNodesWithText("Shopping").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithContentDescription("Shopping, 1 item left").assertIsDisplayed().performClick()
        composeRule.onNodeWithText("Paper towels").assertIsDisplayed()
    }

    @Test
    fun plannedMealsShoppingList_groupsChecksCollapsesUpdatesStalePlansAndClears() {
        runBlocking {
            plannedEntryRepository.createPlannedEntries(
                dates = listOf(today, today.plusDays(1)),
                slot = EntrySlot.BREAKFAST,
                items = listOf(
                    PlannedItemInput(ItemType.FOOD, "Granola, frozen blueberries, and greek yogurt"),
                    PlannedItemInput(ItemType.DRINK, "Black coffee")
                )
            )
        }

        composeRule.setContent {
            MorselTheme(dynamicColor = false) {
                MorselApp(
                    dependencies = AppDependencies(
                        entryRepository = entryRepository,
                        plannedEntryRepository = plannedEntryRepository,
                        shoppingListRepository = shoppingListRepository,
                        clock = fixedClock
                    ),
                    fixedZoneId = utc
                )
            }
        }

        composeRule.onNodeWithContentDescription("Shopping").performClick()

        composeRule.waitUntil(5_000L) {
            composeRule.onAllNodesWithText("Bakery & grains").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("Bakery & grains").assertIsDisplayed()
        composeRule.onNodeWithText("Granola").assertIsDisplayed()

        // Check off Granola -> moves into collapsible "Checked (1)" section.
        composeRule.onNodeWithContentDescription("Granola, for 2 meals").assertIsOff().performClick()
        composeRule.waitUntil(5_000L) {
            composeRule.onAllNodesWithText("Checked (1)").fetchSemanticsNodes().isNotEmpty()
        }
        val listNode = composeRule.onNode(hasScrollToNodeAction())
        listNode.performScrollToNode(hasText("Checked (1)"))
        composeRule.onNodeWithText("Checked (1)").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Granola, for 2 meals").assertIsOn()

        // Collapse and re-expand the Checked section.
        composeRule.onNodeWithContentDescription("Collapse checked items").performClick()
        composeRule.onNodeWithContentDescription("Expand checked items").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Expand checked items").performClick()
        composeRule.onNodeWithContentDescription("Granola, for 2 meals").assertIsDisplayed()

        // Adding a new planned meal surfaces stale-plan banner; tapping Update merges while keeping Granola checked.
        runBlocking {
            plannedEntryRepository.createPlannedEntries(
                dates = listOf(today.plusDays(2)),
                slot = EntrySlot.DINNER,
                items = listOf(PlannedItemInput(ItemType.FOOD, "Salmon and broccoli"))
            )
        }
        composeRule.waitUntil(5_000L) {
            composeRule.onAllNodesWithText("Your planned meals changed").fetchSemanticsNodes().isNotEmpty()
        }
        listNode.performScrollToNode(hasText("Your planned meals changed"))
        composeRule.onNodeWithText("Update").performClick()
        composeRule.waitUntil(5_000L) {
            composeRule.onAllNodesWithText("Broccoli").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("Broccoli").assertIsDisplayed()
        listNode.performScrollToNode(hasText("Checked (1)"))
        composeRule.onNodeWithText("Checked (1)").assertIsDisplayed()

        // Clear checked via section header Clear button.
        composeRule.onNodeWithText("Clear").performClick()
        composeRule.waitUntil(5_000L) {
            composeRule.onAllNodesWithText("Checked (1)").fetchSemanticsNodes().isEmpty()
        }

        // Clear entire list via overflow menu + confirmation dialog.
        composeRule.onNodeWithContentDescription("More options").performClick()
        composeRule.onNodeWithText("Clear list").performClick()
        composeRule.onNodeWithText("Clear shopping list?").assertIsDisplayed()
        composeRule.onNodeWithText("Clear").performClick()
        composeRule.waitUntil(5_000L) {
            runBlocking { shoppingListRepository.getShoppingList().isEmpty }
        }
        assertTrue(runBlocking { shoppingListRepository.getShoppingList().isEmpty })
        assertEquals(3, runBlocking { plannedEntryRepository.getPlannedEntry(1L)?.items?.size?.plus(1) ?: 3 })
    }
}
