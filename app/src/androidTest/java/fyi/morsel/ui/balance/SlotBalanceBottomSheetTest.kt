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
import fyi.morsel.data.balance.ParseSource
import fyi.morsel.data.balance.ParsedFoodSpan
import fyi.morsel.data.balance.ParsedItemBalance
import fyi.morsel.data.balance.PlateCategory
import fyi.morsel.data.balance.PlateSection
import fyi.morsel.data.balance.SlotBalanceStatus
import fyi.morsel.data.balance.SlotBalanceSummary
import fyi.morsel.ui.common.labelRes
import fyi.morsel.ui.theme.MorselTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SlotBalanceBottomSheetTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Before
    fun setUp() {
        composeRule.enableAccessibilityChecks()
    }

    @Test
    fun slotBalanceSheet_allowsOverridePickingResetAndGemmaTrigger() {
        val item = ParsedItemBalance(
            itemId = 42L,
            itemType = ItemType.FOOD,
            description = "Spinach and mystery bowl",
            spans = listOf(
                ParsedFoodSpan(
                    startIndex = 0,
                    endIndex = 7,
                    text = "Spinach",
                    normalizedPhrase = "spinach",
                    categories = listOf(PlateCategory.VEGETABLES),
                    source = ParseSource.USER_OVERRIDE
                )
            ),
            unclassifiedClauses = listOf("mystery bowl")
        )
        val summary = SlotBalanceSummary(
            slot = EntrySlot.LUNCH,
            coveredSections = setOf(PlateSection.VEGETABLES_AND_FRUITS),
            missingSections = setOf(PlateSection.WHOLE_GRAINS, PlateSection.HEALTHY_PROTEIN),
            coveredCategories = setOf(PlateCategory.VEGETABLES),
            moderationCategories = emptySet(),
            status = SlotBalanceStatus.PARTIAL,
            parsedItems = listOf(item)
        )

        var appliedPhrase: String? = null
        var appliedCategories: List<PlateCategory>? = null
        var appliedRemember = false
        var resetItemId: Long? = null
        var gemmaClicks = 0
        var aboutClicks = 0

        composeRule.setContent {
            MorselTheme(dynamicColor = false) {
                SlotBalanceBottomSheet(
                    title = "Lunch",
                    summary = summary,
                    canAnalyzeWithGemma = true,
                    isAnalyzingWithGemma = false,
                    gemmaError = false,
                    onApplySpanOverride = { _, _, _, phrase, categories, remember ->
                        appliedPhrase = phrase
                        appliedCategories = categories
                        appliedRemember = remember
                    },
                    onResetItemOverride = { resetItemId = it },
                    onAnalyzeWithGemma = { gemmaClicks += 1 },
                    onCancelGemmaAnalysis = {},
                    onOpenAbout = { aboutClicks += 1 },
                    onDismiss = {}
                )
            }
        }

        val activity = composeRule.activity
        composeRule.onNodeWithText("Lunch").assertIsDisplayed()
        composeRule.onNodeWithText("Spinach").assertIsDisplayed()

        composeRule.onNodeWithContentDescription(activity.getString(R.string.meal_balance_info_cd)).performClick()
        assertEquals(1, aboutClicks)

        composeRule.onNodeWithText(activity.getString(R.string.meal_balance_sheet_reset_item_action)).performClick()
        assertEquals(42L, resetItemId)

        composeRule.onNodeWithText(activity.getString(R.string.meal_balance_sheet_analyze_gemma))
            .performScrollTo()
            .performClick()
        assertEquals(1, gemmaClicks)

        composeRule.onNodeWithText(activity.getString(R.string.meal_balance_sheet_tag_action))
            .performScrollTo()
            .performClick()
        composeRule.onNodeWithText(activity.getString(PlateCategory.WHOLE_GRAINS.labelRes()))
            .performScrollTo()
            .performClick()
        composeRule.onNodeWithText(activity.getString(R.string.meal_balance_sheet_always_use, "mystery bowl"))
            .performScrollTo()
            .performClick()
        composeRule.onNodeWithText(activity.getString(R.string.meal_balance_sheet_apply_action))
            .performScrollTo()
            .performClick()

        assertEquals("mystery bowl", appliedPhrase)
        assertEquals(listOf(PlateCategory.WHOLE_GRAINS), appliedCategories)
        assertTrue(appliedRemember)
    }

    @Test
    fun slotBalanceSheet_showsGemmaProgressCancelAndError() {
        var cancelClicks = 0
        val summary = SlotBalanceSummary(
            slot = EntrySlot.DINNER,
            coveredSections = emptySet(),
            missingSections = PlateSection.entries.toSet(),
            coveredCategories = emptySet(),
            moderationCategories = emptySet(),
            status = SlotBalanceStatus.UNCLASSIFIED,
            parsedItems = emptyList()
        )

        composeRule.setContent {
            MorselTheme(dynamicColor = false) {
                SlotBalanceBottomSheet(
                    title = "Dinner",
                    summary = summary,
                    canAnalyzeWithGemma = true,
                    isAnalyzingWithGemma = true,
                    gemmaError = true,
                    onApplySpanOverride = { _, _, _, _, _, _ -> },
                    onResetItemOverride = {},
                    onAnalyzeWithGemma = {},
                    onCancelGemmaAnalysis = { cancelClicks += 1 },
                    onOpenAbout = {},
                    onDismiss = {}
                )
            }
        }

        val activity = composeRule.activity
        composeRule.onNodeWithText(activity.getString(R.string.meal_balance_sheet_analyzing_gemma)).assertIsDisplayed()
        composeRule.onNodeWithText(activity.getString(R.string.meal_balance_sheet_gemma_error)).assertIsDisplayed()
        composeRule.onNodeWithText(activity.getString(R.string.action_cancel)).performClick()
        assertEquals(1, cancelClicks)
    }
}
