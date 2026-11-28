package fyi.morsel.ui.common

import android.view.inputmethod.EditorInfo
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.InterceptPlatformTextInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertNotEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class IncognitoTextInputTest {
    @get:Rule
    val composeRule = createComposeRule()

    @OptIn(ExperimentalComposeUiApi::class)
    @Test
    fun textField_asksKeyboardNotToLearnFromInput() {
        var imeOptions: Int? = null
        composeRule.setContent {
            // Outer interceptors see the request after inner ones have modified it.
            InterceptPlatformTextInput(
                interceptor = { request, nextHandler ->
                    imeOptions = EditorInfo().also { request.createInputConnection(it) }.imeOptions
                    nextHandler.startInputMethod(request)
                }
            ) {
                IncognitoTextInput {
                    BasicTextField(state = rememberTextFieldState(), modifier = Modifier.testTag("field"))
                }
            }
        }

        composeRule.onNodeWithTag("field").performClick()
        composeRule.waitUntil { imeOptions != null }

        assertNotEquals(0, imeOptions!! and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING)
    }
}
