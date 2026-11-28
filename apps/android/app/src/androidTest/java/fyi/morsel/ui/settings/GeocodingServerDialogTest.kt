package fyi.morsel.ui.settings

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
import fyi.morsel.ui.theme.MorselTheme
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class GeocodingServerDialogTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Before
    fun setUp() {
        composeRule.enableAccessibilityChecks()
    }

    @Test
    fun geocodingServerDialog_displaysValidationErrorAndDispatchesResetSaveCancel() {
        var urlInput by mutableStateOf("http://insecure.example")
        var hasError by mutableStateOf(true)
        var resetClicked = false
        var saveClicked = false
        var cancelClicked = false

        composeRule.setContent {
            MorselTheme(dynamicColor = false) {
                GeocodingServerDialog(
                    urlInput = urlInput,
                    hasError = hasError,
                    onUrlInputChange = { urlInput = it },
                    onSave = { saveClicked = true },
                    onReset = {
                        resetClicked = true
                        urlInput = "https://nominatim.openstreetmap.org"
                        hasError = false
                    },
                    onDismiss = { cancelClicked = true }
                )
            }
        }

        composeRule.onNodeWithText("Geocoding server").assertIsDisplayed()
        composeRule.onNodeWithText("Enter a valid HTTPS URL without credentials or query parameters.")
            .assertIsDisplayed()

        composeRule.onNodeWithText("Reset to default").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertTrue(resetClicked)
        composeRule.onNodeWithText("Enter a valid HTTPS URL without credentials or query parameters.")
            .assertDoesNotExist()

        composeRule.onNodeWithText("Save").assertIsDisplayed().performClick()
        assertTrue(saveClicked)

        composeRule.onNodeWithText("Cancel").assertIsDisplayed().performClick()
        assertTrue(cancelClicked)
    }
}
