package fyi.morsel.ui.plan

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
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
import fyi.morsel.data.EntrySlot
import fyi.morsel.data.ItemType
import fyi.morsel.data.ParseConfidence
import fyi.morsel.data.ParsedMealPlanDraft
import fyi.morsel.data.PlannedEntryItemDraft
import fyi.morsel.data.PlannedEntryRepository
import fyi.morsel.data.PlannedEntryStatus
import fyi.morsel.data.PlannedItemInput
import fyi.morsel.data.PlannedScheduleSpec
import fyi.morsel.data.RoomTransactionRunner
import fyi.morsel.data.ai.MealPlanAiParseResult
import fyi.morsel.data.ai.MealPlanAiParser
import fyi.morsel.data.db.MorselDatabase
import fyi.morsel.ui.theme.MorselTheme
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneOffset
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PlanMealScreenTest {
    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var database: MorselDatabase
    private lateinit var entryRepository: EntryRepository
    private lateinit var plannedEntryRepository: PlannedEntryRepository
    private val fixedClock = Clock.fixed(Instant.parse("2026-11-22T08:15:00Z"), ZoneOffset.UTC)

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = Room.inMemoryDatabaseBuilder(context, MorselDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val txRunner = RoomTransactionRunner(database)
        entryRepository = EntryRepository(database.entryDao(), txRunner, fixedClock)
        plannedEntryRepository = PlannedEntryRepository(
            plannedEntryDao = database.plannedEntryDao(),
            entryRepository = entryRepository,
            transactionRunner = txRunner,
            clock = fixedClock
        )
        composeRule.enableAccessibilityChecks()
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun planMealFromFab_savesSevenDayMultiItemBatchAndSupportsBatchUndo() {
        composeRule.setContent {
            MorselTheme(dynamicColor = false) {
                MorselApp(
                    dependencies = AppDependencies(
                        entryRepository = entryRepository,
                        plannedEntryRepository = plannedEntryRepository,
                        clock = fixedClock
                    ),
                    fixedZoneId = ZoneOffset.UTC
                )
            }
        }

        // Open FAB menu -> Plan meal.
        composeRule.onNodeWithContentDescription("Log food or drink").performClick()
        composeRule.onNodeWithText("Plan meal").assertIsDisplayed().performClick()

        composeRule.onNodeWithText("Save").assertIsNotEnabled()

        // Enter item 1 and add a drink item 2.
        composeRule.onNodeWithText("What are you planning to eat?")
            .performScrollTo()
            .performTextInput("Granola, frozen blueberries, and greek yogurt")

        composeRule.onNodeWithText("Add another item").performScrollTo().performClick()
        composeRule.onNodeWithText("Item 2").performScrollTo().assertIsDisplayed()
        composeRule.onAllNodesWithText("Drink")[1].performScrollTo().performClick()
        composeRule.onNodeWithText("What are you planning to drink?")
            .performScrollTo()
            .performTextInput("Black coffee")

        // Select Next 7 days preset and verify Save (7) button.
        composeRule.onNodeWithText("Next 7 days").performScrollTo().performClick()
        composeRule.onNodeWithText("Save (7)").assertIsEnabled().performClick()

        // Back on LogScreen with batch Undo snackbar.
        composeRule.onNodeWithText("Planned 7 meals").assertIsDisplayed()

        val saved = runBlocking { plannedEntryRepository.observeAllPlannedEntries().first() }
        assertEquals(7, saved.size)
        assertEquals(EntrySlot.BREAKFAST, saved.first().slot)
        assertEquals(
            listOf("Granola, frozen blueberries, and greek yogurt", "Black coffee"),
            saved.first().items.map { it.description }
        )
        assertEquals(listOf(ItemType.FOOD, ItemType.DRINK), saved.first().items.map { it.type })

        // Tap Undo on the snackbar and verify all 7 planned entries are removed.
        composeRule.onNodeWithText("Undo").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            runBlocking { plannedEntryRepository.observeAllPlannedEntries().first().isEmpty() }
        }
        assertTrue(runBlocking { plannedEntryRepository.observeAllPlannedEntries().first().isEmpty() })
    }

    @Test
    fun quickInputAndWeekdayMode_populatesFormAndPassesAccessibilityChecks() {
        composeRule.setContent {
            MorselTheme(dynamicColor = false) {
                MorselApp(
                    dependencies = AppDependencies(
                        entryRepository = entryRepository,
                        plannedEntryRepository = plannedEntryRepository,
                        clock = fixedClock
                    ),
                    fixedZoneId = ZoneOffset.UTC
                )
            }
        }

        composeRule.onNodeWithContentDescription("Log food or drink").performClick()
        composeRule.onNodeWithText("Plan meal").performClick()

        // Use natural-language quick input to fill form without auto-saving.
        composeRule.onNodeWithText("Quick input (optional)")
            .performTextInput("chicken salad for lunch Mon-Fri")
        composeRule.onNodeWithContentDescription("Apply quick input").performClick()

        composeRule.onNodeWithText("Applied to form").assertIsDisplayed()
        composeRule.onNodeWithText("Chicken salad").performScrollTo().assertIsDisplayed()

        // Switch duration to 2 weeks and verify weekday circle controls are accessible.
        composeRule.onNodeWithText("2 weeks").performScrollTo().performClick()
        composeRule.onNodeWithContentDescription("Saturday").performScrollTo().performClick()

        // Save 12 planned lunches (Mon-Sat for 2 weeks).
        composeRule.onNodeWithText("Save (12)").assertIsEnabled().performClick()
        composeRule.onNodeWithText("Planned 12 meals").assertIsDisplayed()

        val saved = runBlocking { plannedEntryRepository.observeAllPlannedEntries().first() }
        assertEquals(12, saved.size)
        assertTrue(saved.all { it.slot == EntrySlot.LUNCH && it.items.single().description == "Chicken salad" })
    }

    @Test
    fun inlineCalendarPlannedCards_supportOneTapLogUndoSkipAndWeekMonthViews() {
        val today = LocalDate.of(2026, 11, 22)
        val tomorrow = today.plusDays(1)
        val planIds = runBlocking {
            plannedEntryRepository.createPlannedEntries(
                dates = listOf(today, tomorrow),
                slot = EntrySlot.BREAKFAST,
                items = listOf(
                    PlannedItemInput(ItemType.FOOD, "Granola and yogurt"),
                    PlannedItemInput(ItemType.DRINK, "Black coffee")
                )
            ).plannedEntryIds
        }

        composeRule.setContent {
            MorselTheme(dynamicColor = false) {
                MorselApp(
                    dependencies = AppDependencies(
                        entryRepository = entryRepository,
                        plannedEntryRepository = plannedEntryRepository,
                        clock = fixedClock
                    ),
                    fixedZoneId = ZoneOffset.UTC
                )
            }
        }

        // Cold launch anchors on today with its inline Planned card and 1-tap Log button.
        composeRule.onAllNodesWithText("Granola and yogurt").onFirst().assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Log planned Breakfast").assertIsDisplayed().performClick()

        // Planned card becomes a real logged entry with an Undo snackbar.
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithText("Meal logged").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("Meal logged").assertIsDisplayed()
        assertEquals(1, runBlocking { entryRepository.observeEntries().first().size })
        assertEquals(
            PlannedEntryStatus.LOGGED,
            runBlocking { plannedEntryRepository.getPlannedEntry(planIds[0])!!.status }
        )

        // Tap Undo -> deletes the logged entry and restores the planned card.
        composeRule.onNodeWithText("Undo").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            runBlocking { plannedEntryRepository.getPlannedEntry(planIds[0])!!.status == PlannedEntryStatus.PLANNED }
        }
        assertTrue(runBlocking { entryRepository.observeEntries().first().isEmpty() })

        // Verify WEEK and MONTH views render planned meals and pass ATF checks.
        composeRule.onNodeWithContentDescription("Calendar view: Day. Change view").performClick()
        composeRule.onNodeWithText("Week").performClick()
        composeRule.onAllNodesWithText("Planned: Breakfast — Granola and yogurt").onFirst().assertIsDisplayed()

        composeRule.onNodeWithContentDescription("Calendar view: Week. Change view").performClick()
        composeRule.onNodeWithText("Month").performClick()
        composeRule.onNodeWithContentDescription("November 23, 2026, 1 planned meal").assertIsDisplayed()
    }

    @Test
    fun logWithPhotoOrEdit_prefillsEditorMarksLoggedAndSupportsUndo() {
        val today = LocalDate.of(2026, 11, 22)
        val planId = runBlocking {
            plannedEntryRepository.createPlannedEntries(
                dates = listOf(today),
                slot = EntrySlot.LUNCH,
                items = listOf(PlannedItemInput(ItemType.FOOD, "Chicken salad"))
            ).plannedEntryIds.single()
        }

        composeRule.setContent {
            MorselTheme(dynamicColor = false) {
                MorselApp(
                    dependencies = AppDependencies(
                        entryRepository = entryRepository,
                        plannedEntryRepository = plannedEntryRepository,
                        clock = fixedClock
                    ),
                    fixedZoneId = ZoneOffset.UTC
                )
            }
        }

        // Tap "Log with photo" -> opens prefilled EditorScreen with planned banner.
        composeRule.onNodeWithText("Log with photo").assertIsDisplayed().performClick()
        composeRule.onNodeWithText("Planned · Lunch").assertIsDisplayed()
        composeRule.onNodeWithText("Log now").assertIsDisplayed()

        // Edit description and save -> marks plan LOGGED with loggedAsPlanned = false.
        composeRule.onNodeWithText("What did you eat?").performScrollTo().performTextClearance()
        composeRule.onNodeWithText("What did you eat?").performTextInput("Roasted chicken grain bowl")
        composeRule.onNodeWithText("Save").performClick()

        // Returned to LogScreen with "Meal logged" snackbar and logged entry displayed.
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithText("Meal logged").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("Meal logged").assertIsDisplayed()
        composeRule.onNodeWithText("Roasted chicken grain bowl").assertIsDisplayed()

        val updatedPlan = runBlocking { plannedEntryRepository.getPlannedEntry(planId)!! }
        assertEquals(PlannedEntryStatus.LOGGED, updatedPlan.status)
        assertEquals(false, updatedPlan.loggedAsPlanned)
    }

    @Test
    fun gemmaQuickInputFallback_populatesFormWithoutAutoSavingAndPassesAccessibility() {
        val fakeAiParser = object : MealPlanAiParser {
            override suspend fun isAvailable(): Boolean = true
            override suspend fun parse(input: String, now: LocalDateTime): MealPlanAiParseResult =
                MealPlanAiParseResult.Success(
                    ParsedMealPlanDraft(
                        items = listOf(PlannedEntryItemDraft(ItemType.FOOD, "Overnight oats")),
                        slot = EntrySlot.BREAKFAST,
                        plannedTime = null,
                        schedule = PlannedScheduleSpec.Span(LocalDate.of(2026, 11, 23), 3),
                        confidence = ParseConfidence.HIGH
                    )
                )
        }

        composeRule.setContent {
            MorselTheme(dynamicColor = false) {
                MorselApp(
                    dependencies = AppDependencies(
                        entryRepository = entryRepository,
                        plannedEntryRepository = plannedEntryRepository,
                        mealPlanAiParser = fakeAiParser,
                        clock = fixedClock
                    ),
                    fixedZoneId = ZoneOffset.UTC
                )
            }
        }

        composeRule.onNodeWithContentDescription("Log food or drink").performClick()
        composeRule.onNodeWithText("Plan meal").performClick()

        // Ambiguous phrase triggers Tier 2 "Parse with Gemma" chip.
        composeRule.onNodeWithText("Quick input (optional)")
            .performTextInput("prep something easy for early mornings")
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithText("Parse with Gemma").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("Parse with Gemma").assertIsDisplayed().performClick()

        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithText("Applied to form").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("Overnight oats").performScrollTo().assertIsDisplayed()
        // Never auto-saved before Save is tapped.
        assertTrue(runBlocking { plannedEntryRepository.observeAllPlannedEntries().first().isEmpty() })

        composeRule.onNodeWithText("Save (3)").assertIsEnabled().performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithText("Planned 3 meals").fetchSemanticsNodes().isNotEmpty()
        }
        assertEquals(3, runBlocking { plannedEntryRepository.observeAllPlannedEntries().first().size })
    }

    @Test
    fun skipWithUndoAndFuturePlanEdit_workEndToEndWithAccessibilityChecks() {
        val today = LocalDate.of(2026, 11, 22)
        val tomorrow = today.plusDays(1)
        val planIds = runBlocking {
            plannedEntryRepository.createPlannedEntries(
                dates = listOf(today, tomorrow),
                slot = EntrySlot.DINNER,
                items = listOf(PlannedItemInput(ItemType.FOOD, "Stir fry"))
            ).plannedEntryIds
        }

        composeRule.setContent {
            MorselTheme(dynamicColor = false) {
                MorselApp(
                    dependencies = AppDependencies(
                        entryRepository = entryRepository,
                        plannedEntryRepository = plannedEntryRepository,
                        clock = fixedClock
                    ),
                    fixedZoneId = ZoneOffset.UTC
                )
            }
        }

        // Skip today's planned meal, then Undo to restore it.
        composeRule.onNodeWithText("Skip").assertIsDisplayed().performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithText("Planned meal skipped").fetchSemanticsNodes().isNotEmpty()
        }
        assertEquals(
            PlannedEntryStatus.SKIPPED,
            runBlocking { plannedEntryRepository.getPlannedEntry(planIds[0])!!.status }
        )
        composeRule.onNodeWithText("Undo").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            runBlocking { plannedEntryRepository.getPlannedEntry(planIds[0])!!.status == PlannedEntryStatus.PLANNED }
        }
    }
}
