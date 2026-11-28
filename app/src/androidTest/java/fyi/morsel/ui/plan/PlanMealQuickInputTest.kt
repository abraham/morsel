package fyi.morsel.ui.plan

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import fyi.morsel.data.EntrySlot
import fyi.morsel.data.ItemType
import fyi.morsel.data.ParseConfidence
import fyi.morsel.data.ParsedMealPlanDraft
import fyi.morsel.data.PlannedEntryItemDraft
import fyi.morsel.data.PlannedScheduleSpec
import fyi.morsel.ui.theme.MorselTheme
import java.time.LocalDate
import java.util.Locale
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PlanMealQuickInputTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val today = LocalDate.of(2026, 11, 22)

    @Before
    fun setUp() {
        composeRule.enableAccessibilityChecks()
    }

    @Test
    fun quickInput_showsParsedSummaryAppliesAndDisplaysAppliedConfirmation() {
        var applied by mutableStateOf(false)
        val parsed = ParsedMealPlanDraft(
            items = listOf(PlannedEntryItemDraft(ItemType.FOOD, "Oatmeal")),
            slot = EntrySlot.BREAKFAST,
            plannedTime = null,
            schedule = PlannedScheduleSpec.Span(startDate = today, dayCount = 3),
            confidence = ParseConfidence.HIGH
        )

        composeRule.setContent {
            MorselTheme(dynamicColor = false) {
                Surface(modifier = Modifier.padding(16.dp)) {
                    PlanMealQuickInputSection(
                        text = "Oatmeal for breakfast next 3 days",
                        parsed = parsed,
                        applied = applied,
                        showParseWithGemmaChip = false,
                        isParsingWithGemma = false,
                        gemmaParseError = false,
                        today = today,
                        locale = Locale.US,
                        enabled = true,
                        onTextChange = {},
                        onApply = { applied = true },
                        onParseWithGemma = {},
                        onCancelGemmaParse = {}
                    )
                }
            }
        }

        composeRule.onNodeWithText("Parsed: Breakfast ·", substring = true).assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Apply quick input")
            .assertIsDisplayed()
            .assertIsEnabled()
            .performClick()
        composeRule.waitForIdle()

        assertTrue(applied)
        composeRule.onNodeWithText("Applied to form").assertIsDisplayed()
    }

    @Test
    fun quickInput_gemmaChipProgressCancelAndErrorStatesWork() {
        var isParsing by mutableStateOf(false)
        var showError by mutableStateOf(false)
        var parseRequested = false
        var cancelRequested = false

        composeRule.setContent {
            MorselTheme(dynamicColor = false) {
                Surface(modifier = Modifier.padding(16.dp)) {
                    PlanMealQuickInputSection(
                        text = "Leftover pasta tomorrow",
                        parsed = null,
                        applied = false,
                        showParseWithGemmaChip = !isParsing,
                        isParsingWithGemma = isParsing,
                        gemmaParseError = showError,
                        today = today,
                        locale = Locale.US,
                        enabled = true,
                        onTextChange = {},
                        onApply = {},
                        onParseWithGemma = {
                            parseRequested = true
                            isParsing = true
                        },
                        onCancelGemmaParse = {
                            cancelRequested = true
                            isParsing = false
                        }
                    )
                }
            }
        }

        composeRule.onNodeWithText("Parse with Gemma").assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        assertTrue(parseRequested)
        composeRule.onNodeWithText("Parsing with Gemma…").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Apply quick input").assertDoesNotExist()
        composeRule.onNodeWithText("Cancel").assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        assertTrue(cancelRequested)

        composeRule.runOnIdle { showError = true }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Couldn’t parse that with Gemma.", substring = true).assertIsDisplayed()
    }

    @Test
    fun quickInput_lowConfidenceWithoutItemsDisablesApplyButton() {
        val lowConfidenceEmpty = ParsedMealPlanDraft(
            items = emptyList(),
            slot = null,
            plannedTime = null,
            schedule = null,
            confidence = ParseConfidence.LOW
        )

        composeRule.setContent {
            MorselTheme(dynamicColor = false) {
                Surface(modifier = Modifier.padding(16.dp)) {
                    PlanMealQuickInputSection(
                        text = "???",
                        parsed = lowConfidenceEmpty,
                        applied = false,
                        showParseWithGemmaChip = false,
                        isParsingWithGemma = false,
                        gemmaParseError = false,
                        today = today,
                        locale = Locale.US,
                        enabled = true,
                        onTextChange = {},
                        onApply = {},
                        onParseWithGemma = {},
                        onCancelGemmaParse = {}
                    )
                }
            }
        }

        composeRule.onNodeWithContentDescription("Apply quick input")
            .assertIsDisplayed()
            .assertIsNotEnabled()
    }
}
