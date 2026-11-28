package fyi.morsel.ui.log

import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import fyi.morsel.data.EntrySlot
import fyi.morsel.data.ItemType
import fyi.morsel.data.PlannedEntry
import fyi.morsel.data.PlannedEntryItem
import fyi.morsel.data.PlannedEntryStatus
import fyi.morsel.data.balance.MealBalanceCalculator
import fyi.morsel.data.balance.ParseSource
import fyi.morsel.data.balance.ParsedFoodSpan
import fyi.morsel.data.balance.ParsedItemBalance
import fyi.morsel.data.balance.PlateCategory
import fyi.morsel.ui.common.DayHeaderLabel
import fyi.morsel.ui.theme.MorselTheme
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.YearMonth
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LogSheetsTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val today = LocalDate.of(2026, 11, 21)
    private val now = Instant.parse("2026-11-21T12:00:00Z")

    @Before
    fun setUp() {
        composeRule.enableAccessibilityChecks()
    }

    @Test
    fun plannedEntryActionSheet_displaysAllActionsAndDispatchesSelection() {
        val plan = PlannedEntry(
            id = 7L,
            uuid = "plan-7",
            plannedDate = today,
            slot = EntrySlot.LUNCH,
            plannedTime = LocalTime.of(12, 30),
            status = PlannedEntryStatus.PLANNED,
            createdAt = now,
            updatedAt = now,
            items = listOf(
                PlannedEntryItem(
                    id = 70L,
                    plannedEntryId = 7L,
                    position = 0,
                    type = ItemType.FOOD,
                    description = "Turkey sandwich"
                )
            )
        )
        val uiState = LogUiState(
            today = today,
            daySections = listOf(
                CalendarDaySection(
                    date = today,
                    header = DayHeaderLabel.Today,
                    isToday = true,
                    showMonthHeader = false,
                    yearMonth = YearMonth.from(today),
                    entries = emptyList(),
                    plannedEntries = listOf(plan)
                )
            )
        )
        var actionSheetPlanId by mutableStateOf<Long?>(plan.id)
        var loggedPlanId: Long? = null

        composeRule.setContent {
            MorselTheme(dynamicColor = false) {
                LogModalSheets(
                    uiState = uiState,
                    callbacks = LogCallbacks(onLogPlannedEntry = { loggedPlanId = it }),
                    actionSheetPlanId = actionSheetPlanId,
                    onDismissActionSheet = { actionSheetPlanId = null },
                    balanceSheetDayIso = null,
                    onDismissDayBalance = {},
                    balanceSheetEntryId = null,
                    onDismissEntryBalance = {},
                    balanceSheetPlanId = null,
                    onDismissPlannedBalance = {},
                    showHealthyPlateAbout = false,
                    onOpenHealthyPlateAbout = {},
                    onDismissHealthyPlateAbout = {}
                )
            }
        }

        composeRule.onNodeWithText("Lunch").assertIsDisplayed()
        composeRule.onNodeWithText("Log with photo or edit").assertIsDisplayed()
        composeRule.onNodeWithText("Edit plan").assertIsDisplayed()
        composeRule.onNodeWithText("Skip").assertIsDisplayed()
        composeRule.onNodeWithText("Delete planned meal").assertIsDisplayed()
        composeRule.onNodeWithText("Log now").assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        assertEquals(7L, loggedPlanId)
        assertNull(actionSheetPlanId)
    }

    @Test
    fun balanceModalSheets_showEntryBalanceAndAboutSheet() {
        val parsedItem = ParsedItemBalance(
            itemId = 100L,
            itemType = ItemType.FOOD,
            description = "Grilled salmon and spinach",
            spans = listOf(
                ParsedFoodSpan(
                    startIndex = 0,
                    endIndex = 14,
                    text = "Grilled salmon",
                    normalizedPhrase = "grilled salmon",
                    categories = listOf(PlateCategory.HEALTHY_PROTEIN),
                    source = ParseSource.CATALOG_MATCH
                ),
                ParsedFoodSpan(
                    startIndex = 19,
                    endIndex = 26,
                    text = "spinach",
                    normalizedPhrase = "spinach",
                    categories = listOf(PlateCategory.VEGETABLES),
                    source = ParseSource.CATALOG_MATCH
                )
            ),
            unclassifiedClauses = emptyList()
        )
        val slotSummary = MealBalanceCalculator.evaluateSlot(
            slot = EntrySlot.DINNER,
            parsedItems = listOf(parsedItem)
        )
        val daySummary = MealBalanceCalculator.evaluateDaySlots(today, listOf(slotSummary))
        val uiState = LogUiState(
            today = today,
            daySections = listOf(
                CalendarDaySection(
                    date = today,
                    header = DayHeaderLabel.Today,
                    isToday = true,
                    showMonthHeader = false,
                    yearMonth = YearMonth.from(today),
                    entries = emptyList(),
                    dayBalance = daySummary,
                    entryBalances = mapOf(10L to slotSummary)
                )
            )
        )
        var balanceSheetEntryId by mutableStateOf<Long?>(10L)
        var showAbout by mutableStateOf(false)

        composeRule.setContent {
            MorselTheme(dynamicColor = false) {
                LogModalSheets(
                    uiState = uiState,
                    callbacks = LogCallbacks(),
                    actionSheetPlanId = null,
                    onDismissActionSheet = {},
                    balanceSheetDayIso = null,
                    onDismissDayBalance = {},
                    balanceSheetEntryId = balanceSheetEntryId,
                    onDismissEntryBalance = { balanceSheetEntryId = null },
                    balanceSheetPlanId = null,
                    onDismissPlannedBalance = {},
                    showHealthyPlateAbout = showAbout,
                    onOpenHealthyPlateAbout = { showAbout = true },
                    onDismissHealthyPlateAbout = { showAbout = false }
                )
            }
        }

        composeRule.onNodeWithText("Dinner").assertIsDisplayed()
        composeRule.onNodeWithText("Grilled salmon").assertIsDisplayed()

        composeRule.runOnIdle {
            balanceSheetEntryId = null
            showAbout = true
        }
        composeRule.waitForIdle()

        assertTrue(showAbout)
        composeRule.onNodeWithText("About the Healthy Eating Plate").assertIsDisplayed()
    }
}
