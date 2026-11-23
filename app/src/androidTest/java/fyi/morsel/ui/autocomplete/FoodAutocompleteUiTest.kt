package fyi.morsel.ui.autocomplete

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import fyi.morsel.AppDependencies
import fyi.morsel.MorselApp
import fyi.morsel.data.EntryRepository
import fyi.morsel.data.PlannedEntryRepository
import fyi.morsel.data.RoomTransactionRunner
import fyi.morsel.data.autocomplete.BundledAssetFoodCatalogSource
import fyi.morsel.data.autocomplete.FoodAutocompleteRepository
import fyi.morsel.data.autocomplete.InMemoryAutocompletePreferencesStore
import fyi.morsel.data.autocomplete.RoomPersonalFoodHistorySource
import fyi.morsel.data.db.MorselDatabase
import fyi.morsel.data.goals.GoalRepository
import fyi.morsel.data.shopping.ShoppingListRepository
import fyi.morsel.ui.theme.MorselTheme
import java.time.Clock
import java.time.LocalDate
import java.time.ZoneOffset
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class FoodAutocompleteUiTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private lateinit var context: Context
    private lateinit var database: MorselDatabase
    private lateinit var entryRepository: EntryRepository
    private lateinit var plannedEntryRepository: PlannedEntryRepository
    private lateinit var shoppingListRepository: ShoppingListRepository
    private lateinit var goalRepository: GoalRepository
    private lateinit var autocompletePreferencesStore: InMemoryAutocompletePreferencesStore
    private lateinit var foodAutocompleteRepository: FoodAutocompleteRepository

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
        goalRepository = GoalRepository(
            goalDao = database.goalDao(),
            transactionRunner = txRunner,
            clock = fixedClock
        )
        autocompletePreferencesStore = InMemoryAutocompletePreferencesStore()
        foodAutocompleteRepository = FoodAutocompleteRepository(
            personalHistorySource = RoomPersonalFoodHistorySource(database.foodHistoryDao()),
            catalogSource = BundledAssetFoodCatalogSource(context),
            preferencesStore = autocompletePreferencesStore,
            clock = fixedClock,
            debounceMillis = 10L
        )
    }

    @After
    fun tearDown() {
        database.close()
    }

    private fun launchApp() {
        composeRule.setContent {
            MorselTheme(dynamicColor = false) {
                MorselApp(
                    dependencies = AppDependencies(
                        entryRepository = entryRepository,
                        plannedEntryRepository = plannedEntryRepository,
                        shoppingListRepository = shoppingListRepository,
                        goalRepository = goalRepository,
                        foodAutocompleteRepository = foodAutocompleteRepository,
                        autocompletePreferencesStore = autocompletePreferencesStore,
                        clock = fixedClock
                    ),
                    fixedZoneId = utc
                )
            }
        }
    }

    @Test
    fun editorAutocomplete_fillsFromCatalogPromotesToPersonalHistoryAndHandlesCompoundClause() {
        launchApp()

        // Open Editor via FAB -> Log food.
        composeRule.onNodeWithContentDescription("Log food or drink").performClick()
        composeRule.onNodeWithText("Log food").performClick()
        composeRule.waitUntil(5_000L) {
            composeRule.onAllNodesWithText("What did you eat?").fetchSemanticsNodes().isNotEmpty()
        }

        // Type "gr yog" -> select built-in "Greek yogurt" -> fills field without saving.
        composeRule.onNodeWithText("What did you eat?").performTextInput("gr yog")
        composeRule.waitUntil(5_000L) {
            composeRule.onAllNodesWithContentDescription("Greek yogurt, built-in suggestion")
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithContentDescription("Greek yogurt, built-in suggestion")
            .performScrollTo()
            .performClick()
        composeRule.onNodeWithText("Greek yogurt").performScrollTo().assertIsDisplayed()

        // Save entry -> "Greek yogurt" is now promoted into Personal history!
        composeRule.onNodeWithText("Save").performClick()
        composeRule.waitUntil(5_000L) {
            composeRule.onAllNodesWithContentDescription("Log food or drink").fetchSemanticsNodes().isNotEmpty()
        }

        // Open a new Editor -> typing "gr yog" now surfaces "Greek yogurt, from your history".
        composeRule.onNodeWithContentDescription("Log food or drink").performClick()
        composeRule.onNodeWithText("Log food").performClick()
        composeRule.waitUntil(5_000L) {
            composeRule.onAllNodesWithText("What did you eat?").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("What did you eat?").performTextInput("gr yog")
        composeRule.waitUntil(5_000L) {
            composeRule.onAllNodesWithContentDescription("Greek yogurt, from your history")
                .fetchSemanticsNodes().isNotEmpty()
        }

        // Active-clause replacement on compound meal description.
        composeRule.onNodeWithText("What did you eat?").performScrollTo().performTextClearance()
        composeRule.onNodeWithText("What did you eat?").performTextInput("Oatmeal, frozen bl")
        composeRule.waitUntil(5_000L) {
            composeRule.onAllNodesWithContentDescription("Frozen blueberries, built-in suggestion")
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithContentDescription("Frozen blueberries, built-in suggestion")
            .performScrollTo()
            .performClick()
        composeRule.onNodeWithText("Oatmeal, frozen blueberries").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun planShoppingGoalAndSettingsToggle_autocompleteEndToEndWithAccessibility() {
        launchApp()

        // 1. Meal Planner autocomplete.
        composeRule.onNodeWithContentDescription("Log food or drink").performClick()
        composeRule.onNodeWithText("Plan meal").performClick()
        composeRule.waitUntil(5_000L) {
            composeRule.onAllNodesWithText("What are you planning to eat?").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("What are you planning to eat?").performScrollTo().performTextInput("avoc")
        composeRule.waitUntil(5_000L) {
            composeRule.onAllNodesWithContentDescription("Avocado toast, built-in suggestion")
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithContentDescription("Avocado toast, built-in suggestion")
            .performScrollTo()
            .performClick()
        composeRule.onNodeWithText("Avocado toast").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Back").performClick()
        composeRule.onNodeWithText("Discard").performClick()

        // 2. Shopping List manual-add autocomplete + catalog aisle categorization.
        composeRule.waitUntil(5_000L) {
            composeRule.onAllNodesWithContentDescription("Shopping").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithContentDescription("Shopping").performClick()
        composeRule.waitUntil(5_000L) {
            composeRule.onAllNodesWithText("Add item for this trip…").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("Add item for this trip…").performTextInput("spin")
        composeRule.waitUntil(5_000L) {
            composeRule.onAllNodesWithContentDescription("Spinach, built-in suggestion")
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithContentDescription("Spinach, built-in suggestion").performClick()
        composeRule.onNodeWithContentDescription("Add item").performClick()
        composeRule.waitUntil(5_000L) {
            composeRule.onAllNodesWithText("Produce").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("Spinach").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Back").performClick()

        // 3. Goal Editor keyword autocomplete + Settings toggle disabling built-in catalog.
        composeRule.onNodeWithContentDescription("Settings").performClick()
        composeRule.waitUntil(5_000L) {
            composeRule.onAllNodesWithText("Goals").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("Goals").performClick()
        composeRule.waitUntil(5_000L) {
            composeRule.onAllNodesWithText("Create goal").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("Create goal").performClick()
        composeRule.waitUntil(5_000L) {
            composeRule.onAllNodesWithText("Food/drink keyword").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("Food/drink keyword").performScrollTo().performClick()
        composeRule.onNodeWithText("Keyword to match").performScrollTo().performTextInput("cof")
        composeRule.waitUntil(5_000L) {
            composeRule.onAllNodesWithContentDescription("Coffee, built-in suggestion")
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithContentDescription("Coffee, built-in suggestion")
            .performScrollTo()
            .performClick()
        composeRule.onNodeWithText("Coffee").performScrollTo().assertIsDisplayed()

        // Navigate back to Settings (confirming discard on unsaved goal edits) and disable Built-in food suggestions.
        composeRule.onNodeWithContentDescription("Back").performClick()
        composeRule.onNodeWithText("Discard").performClick()
        composeRule.onNodeWithContentDescription("Back").performClick()
        composeRule.waitUntil(5_000L) {
            composeRule.onAllNodesWithContentDescription("Built-in food suggestions").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithContentDescription("Built-in food suggestions")
            .performScrollTo()
            .performClick()
        composeRule.waitUntil(5_000L) {
            composeRule.onAllNodesWithText("Only suggest items from your own log history")
                .fetchSemanticsNodes().isNotEmpty()
        }

        // Return to EditorScreen and confirm built-in catalog suggestions are now suppressed.
        composeRule.onNodeWithContentDescription("Back").performClick()
        composeRule.onNodeWithContentDescription("Log food or drink").performClick()
        composeRule.onNodeWithText("Log food").performClick()
        composeRule.waitUntil(5_000L) {
            composeRule.onAllNodesWithText("What did you eat?").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("What did you eat?").performTextInput("avoc")
        composeRule.waitForIdle()
        assert(
            composeRule.onAllNodesWithContentDescription("Avocado toast, built-in suggestion")
                .fetchSemanticsNodes().isEmpty()
        )
    }
}
