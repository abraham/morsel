package fyi.morsel.ui.goals

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import fyi.morsel.data.EntrySlot
import fyi.morsel.data.ItemType
import fyi.morsel.data.ParseConfidence
import fyi.morsel.data.Preparation
import fyi.morsel.data.autocomplete.FoodAutocompleteSource
import fyi.morsel.data.autocomplete.FoodAutocompleteSuggestion
import fyi.morsel.data.balance.PlateCategory
import fyi.morsel.data.goals.GoalCategory
import fyi.morsel.data.goals.PlateBalanceGoalRuleType
import fyi.morsel.ui.theme.MorselTheme
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class GoalEditorRuleSectionsTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val startDate = LocalDate.of(2026, 11, 22)

    @Before
    fun setUp() {
        composeRule.enableAccessibilityChecks()
    }

    @Test
    fun goalQuickInputSection_showsLowConfidenceGemmaFallbackProgressAndError() {
        var uiState by mutableStateOf(
            GoalEditorUiState(
                startDate = startDate,
                quickInput = "Eat healthier",
                quickInputConfidence = ParseConfidence.LOW,
                canParseWithAi = true
            )
        )
        var applied = false
        var parsedWithGemma = false

        composeRule.setContent {
            MorselTheme(dynamicColor = false) {
                Surface(modifier = Modifier.padding(16.dp)) {
                    GoalQuickInputSection(
                        uiState = uiState,
                        onQuickInputChange = { uiState = uiState.copy(quickInput = it) },
                        onApplyQuickInput = { applied = true },
                        onParseWithGemma = {
                            parsedWithGemma = true
                            uiState = uiState.copy(isParsingWithAi = true)
                        }
                    )
                }
            }
        }

        composeRule.onNodeWithText("Couldn’t fully parse that. Adjust the fields below or try Gemma.")
            .assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Parse goal phrase").assertIsDisplayed().performClick()
        assertTrue(applied)

        composeRule.onNodeWithText("Parse with Gemma").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertTrue(parsedWithGemma)
        composeRule.onNodeWithText("Parsing with Gemma…").assertIsDisplayed()

        composeRule.runOnIdle {
            uiState = uiState.copy(isParsingWithAi = false, aiParseError = true)
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Couldn’t parse with Gemma. Fill in the fields below.").assertIsDisplayed()
    }

    @Test
    fun specificCategorySection_switchesAcrossPreparationTimingEatingWindowKeywordAndPlateBalance() {
        val suggestion = FoodAutocompleteSuggestion(
            displayText = "Green tea",
            insertText = "Green tea",
            type = ItemType.DRINK,
            source = FoodAutocompleteSource.CATALOG
        )
        var uiState by mutableStateOf(
            GoalEditorUiState(
                startDate = startDate,
                category = GoalCategory.PREPARATION,
                preparations = setOf(Preparation.DINING_OUT),
                keywordSuggestions = listOf(suggestion)
            )
        )
        var toggledPreparation: Preparation? = null
        var selectedSlot: EntrySlot? = null
        var selectedDrift: Int? = -1
        var selectedSpanHours: Int? = null
        var pickedSuggestion: FoodAutocompleteSuggestion? = null
        var selectedPlateCategory: PlateCategory? = null

        composeRule.setContent {
            MorselTheme(dynamicColor = false) {
                Surface {
                    Column(
                        modifier = Modifier
                            .verticalScroll(rememberScrollState())
                            .padding(16.dp)
                    ) {
                        SpecificCategorySection(
                            uiState = uiState,
                            callbacks = GoalEditorCallbacks(
                                onCategoryChange = { uiState = uiState.copy(category = it) },
                                onTogglePreparation = { toggledPreparation = it },
                                onSlotChange = {
                                    selectedSlot = it
                                    uiState = uiState.copy(slot = it)
                                },
                                onMaxDriftMinutesChange = {
                                    selectedDrift = it
                                    uiState = uiState.copy(maxDriftMinutes = it)
                                },
                                onEatingWindowRuleTypeChange = {
                                    uiState = uiState.copy(eatingWindowRuleType = it)
                                },
                                onMaxWindowHoursChange = {
                                    selectedSpanHours = it
                                    uiState = uiState.copy(maxWindowMinutes = it * 60)
                                },
                                onSelectKeywordSuggestion = { pickedSuggestion = it },
                                onRequireFlagChange = { uiState = uiState.copy(requireFlag = it) },
                                onPlateBalanceRuleTypeChange = {
                                    uiState = uiState.copy(plateBalanceRuleType = it)
                                },
                                onPlateBalanceCategoryChange = {
                                    selectedPlateCategory = it
                                    uiState = uiState.copy(plateBalanceCategory = it)
                                }
                            )
                        )
                    }
                }
            }
        }

        // Preparation controls.
        composeRule.onNodeWithText("Takeout").performScrollTo().performClick()
        assertEquals(Preparation.TAKEOUT, toggledPreparation)

        // Entry slot consistency controls.
        composeRule.onNodeWithText("Entry slot").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Lunch").performScrollTo().performClick()
        composeRule.onNodeWithText("Any time").performScrollTo().performClick()
        assertEquals(EntrySlot.LUNCH, selectedSlot)
        assertEquals(null, selectedDrift)

        // Eating window controls.
        composeRule.onNodeWithText("Eating window").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Max window span").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.runOnIdle { uiState = uiState.copy(maxWindowMinutes = 6 * 60) }
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription("Decrease target").assertIsNotEnabled()
        composeRule.onNodeWithContentDescription("Increase target").performClick()
        assertEquals(7, selectedSpanHours)

        // Keyword frequency with autocomplete.
        composeRule.onNodeWithText("Keyword").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Green tea").performScrollTo().performClick()
        assertEquals(suggestion, pickedSuggestion)

        // Plate balance controls.
        composeRule.onNodeWithText("Meal balance").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Limit category").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Sugary drink").performScrollTo().performClick()
        assertEquals(PlateCategory.SUGARY_DRINK, selectedPlateCategory)
    }
}
