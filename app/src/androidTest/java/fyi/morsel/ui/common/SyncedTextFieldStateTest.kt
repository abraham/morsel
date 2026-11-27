package fyi.morsel.ui.common

import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.material3.OutlinedTextField
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.text.TextRange
import androidx.test.ext.junit.runners.AndroidJUnit4
import fyi.morsel.data.ItemType
import fyi.morsel.data.balance.ParseSource
import fyi.morsel.data.balance.ParsedFoodSpan
import fyi.morsel.data.balance.ParsedItemBalance
import fyi.morsel.data.balance.PlateCategory
import fyi.morsel.ui.balance.rememberMealBalanceOutputTransformation
import fyi.morsel.ui.theme.MorselTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SyncedTextFieldStateTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun externalReplacement_movesCursorToEndWithoutDuplicateCallback() {
        var externalText by mutableStateOf("")
        val emitted = mutableListOf<String>()
        lateinit var fieldState: TextFieldState

        composeRule.setContent {
            fieldState = rememberSyncedTextFieldState(
                text = externalText,
                onTextChange = { updated ->
                    emitted += updated
                    externalText = updated
                }
            )
            OutlinedTextField(
                state = fieldState,
                modifier = Modifier.testTag("synced_field")
            )
        }

        composeRule.onNodeWithTag("synced_field").performTextInput("avoc")
        composeRule.waitForIdle()
        assertEquals("avoc", externalText)
        val emittedBeforeReplace = emitted.size

        // Simulate autocomplete selection replacing text externally.
        composeRule.runOnIdle { externalText = "Avocado toast" }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("synced_field").assertTextEquals("Avocado toast")
        assertEquals(TextRange("Avocado toast".length), fieldState.selection)
        assertEquals(emittedBeforeReplace, emitted.size)

        // Simulate form reset clearing text externally.
        composeRule.runOnIdle { externalText = "" }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("synced_field").assertTextEquals("")
        assertEquals(TextRange.Zero, fieldState.selection)
        assertEquals(emittedBeforeReplace, emitted.size)
    }

    @Test
    fun mealBalanceOutputTransformation_preservesPlainTextAcrossStaleAndModerationSpans() {
        var text by mutableStateOf("Grilled chicken and bacon")
        val parsedItem = ParsedItemBalance(
            itemId = null,
            itemType = ItemType.FOOD,
            description = "Grilled chicken and bacon",
            spans = listOf(
                ParsedFoodSpan(
                    startIndex = 0,
                    endIndex = 15,
                    text = "Grilled chicken",
                    normalizedPhrase = "grilled chicken",
                    categories = listOf(PlateCategory.HEALTHY_PROTEIN),
                    source = ParseSource.CATALOG_MATCH
                ),
                ParsedFoodSpan(
                    startIndex = 20,
                    endIndex = 25,
                    text = "bacon",
                    normalizedPhrase = "bacon",
                    categories = listOf(PlateCategory.RED_OR_PROCESSED_MEAT),
                    source = ParseSource.CATALOG_MATCH
                )
            ),
            unclassifiedClauses = emptyList()
        )
        lateinit var fieldState: TextFieldState

        composeRule.setContent {
            MorselTheme(dynamicColor = false) {
                fieldState = rememberSyncedTextFieldState(
                    text = text,
                    onTextChange = { text = it }
                )
                OutlinedTextField(
                    state = fieldState,
                    outputTransformation = rememberMealBalanceOutputTransformation(parsedItem),
                    modifier = Modifier.testTag("balance_field")
                )
            }
        }

        composeRule.onNodeWithTag("balance_field").assertTextEquals("Grilled chicken and bacon")
        assertEquals("Grilled chicken and bacon", fieldState.text.toString())

        // Shortening text while stale spans (endIndex = 25) are still present must not crash.
        composeRule.runOnIdle { text = "Grilled" }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("balance_field").assertTextEquals("Grilled")
    }
}
