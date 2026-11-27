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
}
