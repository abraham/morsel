package fyi.morsel.ui.goals

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import fyi.morsel.AppDependencies
import fyi.morsel.MorselApp
import fyi.morsel.data.EntryRepository
import fyi.morsel.data.NewItemInput
import fyi.morsel.data.PlannedEntryRepository
import fyi.morsel.data.Preparation
import fyi.morsel.data.RoomTransactionRunner
import fyi.morsel.data.db.MorselDatabase
import fyi.morsel.data.goals.GoalCategory
import fyi.morsel.data.goals.GoalInput
import fyi.morsel.data.goals.GoalOperator
import fyi.morsel.data.goals.GoalPeriod
import fyi.morsel.data.goals.GoalRepository
import fyi.morsel.data.goals.GoalTargetUnit
import fyi.morsel.ui.theme.MorselTheme
import java.time.Clock
import java.time.LocalDate
import java.time.ZoneOffset
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class GoalsUiTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private lateinit var context: Context
    private lateinit var database: MorselDatabase
    private lateinit var entryRepository: EntryRepository
    private lateinit var plannedEntryRepository: PlannedEntryRepository
    private lateinit var goalRepository: GoalRepository

    private val utc = ZoneOffset.UTC
    private val today = LocalDate.of(2026, 11, 22)
    private val fixedClock = Clock.fixed(today.atTime(12, 0).atZone(utc).toInstant(), utc)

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
        goalRepository = GoalRepository(
            goalDao = database.goalDao(),
            transactionRunner = txRunner,
            clock = fixedClock
        )
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun createViaQuickInputPinLiveProgressUpdatePauseDeleteUndo() {
        composeRule.setContent {
            MorselTheme(dynamicColor = false) {
                MorselApp(
                    dependencies = AppDependencies(
                        entryRepository = entryRepository,
                        plannedEntryRepository = plannedEntryRepository,
                        goalRepository = goalRepository,
                        clock = fixedClock
                    ),
                    fixedZoneId = utc
                )
            }
        }

        // Navigate Log -> Settings -> Goals -> empty state.
        composeRule.onNodeWithContentDescription("Settings").performClick()
        composeRule.waitUntil(5_000L) {
            composeRule.onAllNodesWithText("Goals").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("Goals").performClick()
        composeRule.waitUntil(5_000L) {
            composeRule.onAllNodesWithText("Set calm, measurable habit goals").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("Eat out at most 2×/week").assertIsDisplayed()

        // Create goal via Quick Input + pin to Log.
        composeRule.onNodeWithText("Create goal").performClick()
        composeRule.waitUntil(5_000L) {
            composeRule.onAllNodesWithText("Quick input (optional)").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("Quick input (optional)")
            .performTextInput("Eat out at most twice per week")
        composeRule.onNodeWithContentDescription("Parse goal phrase").performClick()
        composeRule.waitForIdle()
        // Include Takeout alongside Dining out in one tap, matching the spec flow.
        composeRule.onNodeWithText("Takeout").performScrollTo().performClick()

        composeRule.onNodeWithContentDescription("Pin progress chip to Log")
            .performScrollTo()
            .performClick()
        composeRule.onNodeWithText("Save").performClick()

        // Back on GoalsScreen -> active card shows 0 of 2 max this week.
        val expectedTitle = "Eat out at most twice per week"
        composeRule.waitUntil(5_000L) {
            composeRule.onAllNodesWithText(expectedTitle).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("On track").assertIsDisplayed()

        // Navigate back to LogScreen -> pinned chip is visible and updates live as meals are logged.
        composeRule.onNodeWithContentDescription("Back").performClick()
        composeRule.onNodeWithContentDescription("Back").performClick()
        composeRule.waitUntil(5_000L) {
            composeRule.onAllNodesWithText("$expectedTitle: 0/2").fetchSemanticsNodes().isNotEmpty()
        }

        runBlocking {
            entryRepository.createEntry(
                items = listOf(NewItemInput(preparation = Preparation.DINING_OUT, description = "Ramen"))
            )
            entryRepository.createEntry(
                items = listOf(NewItemInput(preparation = Preparation.TAKEOUT, description = "Burrito"))
            )
        }

        composeRule.waitUntil(5_000L) {
            composeRule.onAllNodesWithText("$expectedTitle: 2/2").fetchSemanticsNodes().isNotEmpty()
        }

        // Open Settings -> Goals to verify the live 2/2 At limit update on GoalsScreen itself.
        composeRule.onNodeWithContentDescription("Settings").performClick()
        composeRule.waitUntil(5_000L) {
            composeRule.onAllNodesWithText("Goals").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("Goals").performClick()
        composeRule.waitUntil(5_000L) {
            composeRule.onAllNodesWithText("At limit").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithContentDescription("$expectedTitle: 2 of 2, At limit").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("No completed periods yet").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Back").performClick()
        composeRule.onNodeWithContentDescription("Back").performClick()

        // Tapping pinned Home chip opens GoalEditorScreen directly; pause -> verify in Paused section.
        composeRule.onNodeWithText("$expectedTitle: 2/2").performClick()
        composeRule.waitUntil(5_000L) {
            composeRule.onAllNodesWithText("Edit goal").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("Pause goal").performScrollTo().performClick()
        composeRule.onNodeWithContentDescription("Back").performClick()

        // Open Settings -> Goals -> expand Paused & completed (1).
        composeRule.onNodeWithContentDescription("Settings").performClick()
        composeRule.waitUntil(5_000L) {
            composeRule.onAllNodesWithText("Goals").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("Goals").performClick()
        composeRule.waitUntil(5_000L) {
            composeRule.onAllNodesWithText("Paused & completed (1)").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("Paused & completed (1)").performClick()
        composeRule.onNodeWithText(expectedTitle).assertIsDisplayed().performClick()

        // Delete goal -> Undo restores it.
        composeRule.waitUntil(5_000L) {
            composeRule.onAllNodesWithText("Edit goal").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("Delete goal").performScrollTo().performClick()
        composeRule.waitUntil(5_000L) {
            composeRule.onAllNodesWithText("Goal deleted").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("Undo").performClick()
        composeRule.waitUntil(5_000L) {
            composeRule.onAllNodesWithText("Paused & completed (1)").fetchSemanticsNodes().isNotEmpty()
        }
    }

    @Test
    fun createViaStructuredFormWithMealTimingDrift_savesAndDisplays() {
        composeRule.setContent {
            MorselTheme(dynamicColor = false) {
                MorselApp(
                    dependencies = AppDependencies(
                        entryRepository = entryRepository,
                        plannedEntryRepository = plannedEntryRepository,
                        goalRepository = goalRepository,
                        clock = fixedClock
                    ),
                    fixedZoneId = utc
                )
            }
        }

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
            composeRule.onAllNodesWithText("Create goal").fetchSemanticsNodes().isNotEmpty()
        }

        // Configure Entry slot -> Breakfast -> ±30 min -> Save purely via structured controls.
        composeRule.onNodeWithText("Entry slot").performScrollTo().performClick()
        composeRule.onNodeWithText("±30 min").performScrollTo().performClick()
        composeRule.onNodeWithText("Save").performClick()

        composeRule.waitUntil(5_000L) {
            composeRule.onAllNodesWithText("Eat breakfast at least 5 days per week").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("Eat breakfast at least 5 days per week").assertIsDisplayed()
    }

    @Test
    fun signalsScreen_showsGoalsSummaryCardAndNavigatesToGoals() {
        runBlocking {
            goalRepository.createGoal(
                GoalInput(
                    title = "Eat out at most twice per week",
                    category = GoalCategory.PREPARATION,
                    operator = GoalOperator.AT_MOST,
                    targetCount = 2,
                    targetUnit = GoalTargetUnit.ENTRIES,
                    period = GoalPeriod.WEEKLY,
                    preparations = setOf(Preparation.DINING_OUT, Preparation.TAKEOUT),
                    startDate = today
                )
            )
        }

        composeRule.setContent {
            MorselTheme(dynamicColor = false) {
                MorselApp(
                    dependencies = AppDependencies(
                        entryRepository = entryRepository,
                        plannedEntryRepository = plannedEntryRepository,
                        goalRepository = goalRepository,
                        clock = fixedClock
                    ),
                    fixedZoneId = utc
                )
            }
        }

        composeRule.onNodeWithContentDescription("Settings").performClick()
        composeRule.waitUntil(5_000L) {
            composeRule.onAllNodesWithText("Signals").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("Signals").performClick()
        composeRule.waitUntil(5_000L) {
            composeRule.onAllNodesWithText("1 of 1 active goal on track or met").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("Manage goals").assertIsDisplayed().performClick()
        composeRule.waitUntil(5_000L) {
            composeRule.onAllNodesWithText("Eat out at most twice per week").fetchSemanticsNodes().isNotEmpty()
        }
    }

    @Test
    fun pinnedGoalFromLog_guardsUnsavedDiscardAndSupportsDeleteUndoOnLogScreen() {
        runBlocking {
            goalRepository.createGoal(
                GoalInput(
                    title = "Eat out at most twice per week",
                    category = GoalCategory.PREPARATION,
                    operator = GoalOperator.AT_MOST,
                    targetCount = 2,
                    targetUnit = GoalTargetUnit.ENTRIES,
                    period = GoalPeriod.WEEKLY,
                    preparations = setOf(Preparation.DINING_OUT, Preparation.TAKEOUT),
                    startDate = today,
                    pinnedToHome = true
                )
            )
        }

        composeRule.setContent {
            MorselTheme(dynamicColor = false) {
                MorselApp(
                    dependencies = AppDependencies(
                        entryRepository = entryRepository,
                        plannedEntryRepository = plannedEntryRepository,
                        goalRepository = goalRepository,
                        clock = fixedClock
                    ),
                    fixedZoneId = utc
                )
            }
        }

        val chipLabel = "Eat out at most twice per week: 0/2"
        composeRule.waitUntil(5_000L) {
            composeRule.onAllNodesWithText(chipLabel).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText(chipLabel).performClick()
        composeRule.waitUntil(5_000L) {
            composeRule.onAllNodesWithText("Edit goal").fetchSemanticsNodes().isNotEmpty()
        }

        // Make an unsaved edit -> Back prompts discard confirmation.
        composeRule.onNodeWithText("Why it matters (optional)")
            .performScrollTo()
            .performTextInput("Save money")
        composeRule.onNodeWithContentDescription("Back").performClick()
        composeRule.onNodeWithText("Discard changes?").assertIsDisplayed()
        composeRule.onNodeWithText("Keep editing").performClick()
        composeRule.onNodeWithText("Edit goal").assertIsDisplayed()

        composeRule.onNodeWithContentDescription("Back").performClick()
        composeRule.onNodeWithText("Discard").performClick()
        composeRule.waitUntil(5_000L) {
            composeRule.onAllNodesWithText(chipLabel).fetchSemanticsNodes().isNotEmpty()
        }

        // Re-open from LogScreen pinned chip and delete -> LogScreen shows Goal deleted + Undo.
        composeRule.onNodeWithText(chipLabel).performClick()
        composeRule.waitUntil(5_000L) {
            composeRule.onAllNodesWithText("Edit goal").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("Delete goal").performScrollTo().performClick()

        composeRule.waitUntil(5_000L) {
            composeRule.onAllNodesWithText("Goal deleted").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("Undo").performClick()
        composeRule.waitUntil(5_000L) {
            composeRule.onAllNodesWithText(chipLabel).fetchSemanticsNodes().isNotEmpty()
        }
    }
}
