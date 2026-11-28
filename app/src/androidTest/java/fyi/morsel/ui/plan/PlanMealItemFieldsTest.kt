package fyi.morsel.ui.plan

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import fyi.morsel.data.EntrySlot
import fyi.morsel.data.ItemType
import fyi.morsel.data.PlannedEntryRepository
import fyi.morsel.data.RecentMealSuggestion
import fyi.morsel.data.autocomplete.FoodAutocompleteSource
import fyi.morsel.data.autocomplete.FoodAutocompleteSuggestion
import fyi.morsel.ui.theme.MorselTheme
import java.time.LocalTime
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PlanMealItemFieldsTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Before
    fun setUp() {
        composeRule.enableAccessibilityChecks()
    }

    @Test
    fun plannedItemFields_switchesTypeShowsValidationAutocompleteAndRemovesItem() {
        var item by mutableStateOf(
            PlanMealItemUiState(
                localId = 1L,
                itemType = ItemType.FOOD,
                description = "a".repeat(PlannedEntryRepository.MAX_DESCRIPTION_LENGTH + 1)
            )
        )
        var removed = false
        var selectedSuggestion: FoodAutocompleteSuggestion? = null
        val suggestion = FoodAutocompleteSuggestion(
            displayText = "Matcha latte",
            insertText = "Matcha latte",
            type = ItemType.DRINK,
            source = FoodAutocompleteSource.PERSONAL
        )

        composeRule.setContent {
            MorselTheme(dynamicColor = false) {
                Surface(modifier = Modifier.padding(16.dp)) {
                    PlannedItemFields(
                        item = item,
                        itemIndex = 1,
                        showHeader = true,
                        canRemove = true,
                        isSaving = false,
                        autocompleteSuggestions = listOf(suggestion),
                        onFocused = {},
                        onFocusLost = {},
                        onSelectAutocomplete = { selectedSuggestion = it },
                        onItemTypeChange = { item = item.copy(itemType = it) },
                        onDescriptionChange = { item = item.copy(description = it) },
                        onRemoveItem = { removed = true }
                    )
                }
            }
        }

        composeRule.onNodeWithText("Item 2").assertIsDisplayed()
        composeRule.onNodeWithText("What are you planning to eat?").assertIsDisplayed()
        composeRule.onNodeWithText("${PlannedEntryRepository.MAX_DESCRIPTION_LENGTH} characters", substring = true)
            .assertIsDisplayed()

        composeRule.onNodeWithText("Drink").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertEquals(ItemType.DRINK, item.itemType)
        composeRule.onNodeWithText("What are you planning to drink?").assertIsDisplayed()

        composeRule.onNodeWithText("Matcha latte").assertIsDisplayed().performClick()
        assertEquals(suggestion, selectedSuggestion)

        composeRule.onNodeWithContentDescription("Remove item").assertIsDisplayed().performClick()
        assertTrue(removed)
    }

    @Test
    fun recentSuggestionsSlotSelectorAndTimeSection_invokeCallbacks() {
        val recent = RecentMealSuggestion("Avocado toast", ItemType.FOOD, EntrySlot.BREAKFAST)
        var pickedRecent: RecentMealSuggestion? = null
        var selectedSlot by mutableStateOf(EntrySlot.BREAKFAST)
        var isCustomTime by mutableStateOf(false)
        var openedTimePicker = false
        var resetTimeCalled = false

        composeRule.setContent {
            MorselTheme(dynamicColor = false) {
                Surface {
                    Column(
                        modifier = Modifier
                            .verticalScroll(rememberScrollState())
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        RecentSuggestionsSection(
                            suggestions = listOf(recent),
                            enabled = true,
                            onSelect = { pickedRecent = it }
                        )
                        PlannedSlotSelector(
                            selectedSlot = selectedSlot,
                            enabled = true,
                            onSelectSlot = { selectedSlot = it }
                        )
                        PlannedTimeSection(
                            effectiveTime = LocalTime.of(8, 30),
                            isCustom = isCustomTime,
                            is24Hour = true,
                            locale = Locale.US,
                            enabled = true,
                            onOpenTimePicker = { openedTimePicker = true },
                            onResetTime = {
                                resetTimeCalled = true
                                isCustomTime = false
                            }
                        )
                    }
                }
            }
        }

        composeRule.onNodeWithText("Avocado toast").assertIsDisplayed().performClick()
        assertEquals(recent, pickedRecent)

        composeRule.onNodeWithText("Dinner").assertIsDisplayed().performClick()
        assertEquals(EntrySlot.DINNER, selectedSlot)

        composeRule.onNodeWithText("(default)", substring = true).assertIsDisplayed().performClick()
        assertTrue(openedTimePicker)
        composeRule.onNodeWithContentDescription("Reset to default slot time").assertDoesNotExist()

        composeRule.runOnIdle { isCustomTime = true }
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription("Reset to default slot time").assertIsDisplayed().performClick()
        assertTrue(resetTimeCalled)
    }
}
