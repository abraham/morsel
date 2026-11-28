package fyi.morsel.ui.balance

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import fyi.morsel.R
import fyi.morsel.data.EntrySlot
import fyi.morsel.data.ItemType
import fyi.morsel.data.balance.DayBalanceSummary
import fyi.morsel.data.balance.DayBalanceTier
import fyi.morsel.data.balance.ParseSource
import fyi.morsel.data.balance.ParsedFoodSpan
import fyi.morsel.data.balance.ParsedItemBalance
import fyi.morsel.data.balance.PlateCategory
import fyi.morsel.data.balance.PlateSection
import fyi.morsel.data.balance.SlotBalanceStatus
import fyi.morsel.data.balance.SlotBalanceSummary
import fyi.morsel.ui.theme.MorselTheme
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DayBalanceBottomSheetTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Before
    fun setUp() {
        composeRule.enableAccessibilityChecks()
    }

    @Test
    fun dayBalanceSheet_rendersSectionBreakdownSlotListNotesAndAboutAction() {
        val lunchSummary = SlotBalanceSummary(
            slot = EntrySlot.LUNCH,
            coveredSections = PlateSection.entries.toSet(),
            missingSections = emptySet(),
            coveredCategories = setOf(
                PlateCategory.VEGETABLES,
                PlateCategory.WHOLE_GRAINS,
                PlateCategory.HEALTHY_PROTEIN
            ),
            moderationCategories = emptySet(),
            status = SlotBalanceStatus.BALANCED,
            parsedItems = listOf(
                ParsedItemBalance(
                    itemId = 1L,
                    itemType = ItemType.FOOD,
                    description = "Broccoli, brown rice, and salmon",
                    spans = listOf(
                        ParsedFoodSpan(
                            startIndex = 0,
                            endIndex = 8,
                            text = "Broccoli",
                            normalizedPhrase = "broccoli",
                            categories = listOf(PlateCategory.VEGETABLES),
                            source = ParseSource.CATALOG_MATCH
                        ),
                        ParsedFoodSpan(
                            startIndex = 10,
                            endIndex = 20,
                            text = "brown rice",
                            normalizedPhrase = "brown rice",
                            categories = listOf(PlateCategory.WHOLE_GRAINS),
                            source = ParseSource.CATALOG_MATCH
                        ),
                        ParsedFoodSpan(
                            startIndex = 26,
                            endIndex = 32,
                            text = "salmon",
                            normalizedPhrase = "salmon",
                            categories = listOf(PlateCategory.HEALTHY_PROTEIN),
                            source = ParseSource.CATALOG_MATCH
                        )
                    ),
                    unclassifiedClauses = emptyList()
                )
            )
        )
        val summary = DayBalanceSummary(
            date = LocalDate.of(2026, 11, 28),
            tier = DayBalanceTier.BALANCED,
            vegUnits = 2,
            fruitUnits = 0,
            wholeGrainUnits = 1,
            proteinUnits = 1,
            totalCoreUnits = 4,
            vegShare = 0.50f,
            fruitShare = 0f,
            vegAndFruitShare = 0.50f,
            wholeGrainShare = 0.25f,
            proteinShare = 0.25f,
            coveredSections = PlateSection.entries.toSet(),
            missingSections = emptySet(),
            lightSections = emptySet(),
            heavySections = emptySet(),
            balancedMainMeals = 2,
            loggedMainMeals = 2,
            slotSummaries = listOf(lunchSummary),
            hasHealthyOils = true,
            healthyDrinkCount = 2,
            dairyCount = 0,
            fruitJuiceCount = 0,
            sugaryDrinkCount = 0,
            refinedGrainCount = 0,
            potatoCount = 0,
            redOrProcessedMeatCount = 0,
            alcoholCount = 0,
            sweetsCount = 1
        )

        var aboutClicks = 0
        composeRule.setContent {
            MorselTheme(dynamicColor = false) {
                DayBalanceBottomSheet(
                    summary = summary,
                    onOpenAbout = { aboutClicks += 1 },
                    onDismiss = {}
                )
            }
        }

        val activity = composeRule.activity
        composeRule.onNodeWithText("Broccoli").assertIsDisplayed()
        composeRule.onNodeWithText("brown rice").assertIsDisplayed()
        composeRule.onNodeWithText("salmon").assertIsDisplayed()
        composeRule.onNodeWithText(activity.getString(R.string.meal_balance_sheet_note_healthy_oils))
            .performScrollTo()
            .assertIsDisplayed()

        composeRule.onNodeWithContentDescription(activity.getString(R.string.meal_balance_info_cd)).performClick()
        assertEquals(1, aboutClicks)
    }
}
