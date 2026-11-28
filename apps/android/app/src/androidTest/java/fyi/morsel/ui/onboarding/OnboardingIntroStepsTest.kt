package fyi.morsel.ui.onboarding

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
import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import fyi.morsel.data.EntrySlot
import fyi.morsel.data.ItemType
import fyi.morsel.data.balance.MealBalanceCalculator
import fyi.morsel.data.balance.MealBalanceParser
import fyi.morsel.ui.common.LegalDocument
import fyi.morsel.ui.theme.MorselTheme
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class OnboardingIntroStepsTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Before
    fun setUp() {
        composeRule.enableAccessibilityChecks()
    }

    @Test
    fun welcomePrivacyStep_opensPrivacyPolicyAndTermsOfService() {
        val openedDocuments = mutableListOf<LegalDocument>()

        composeRule.setContent {
            MorselTheme(dynamicColor = false) {
                Surface {
                    Column(
                        modifier = Modifier
                            .verticalScroll(rememberScrollState())
                            .padding(24.dp)
                    ) {
                        WelcomePrivacyStep(onOpenLegalDocument = { openedDocuments += it })
                    }
                }
            }
        }

        composeRule.onNodeWithText("A calm, private food journal").assertIsDisplayed()
        composeRule.onNodeWithText("Privacy policy").performScrollTo().assertIsDisplayed().performClick()
        composeRule.onNodeWithText("Terms of service").performScrollTo().assertIsDisplayed().performClick()

        assertEquals(listOf(LegalDocument.PRIVACY_POLICY, LegalDocument.TERMS_OF_SERVICE), openedDocuments)
    }

    @Test
    fun mealBalanceStep_togglesLivePreviewHintAndOpensAboutSheet() {
        val sample = OnboardingUiState.DEFAULT_SAMPLE_MEAL_DESCRIPTION
        val parsed = MealBalanceParser().parseItem(sample, ItemType.FOOD)
        val summary = MealBalanceCalculator.evaluateSlot(EntrySlot.LUNCH, listOf(parsed))
        var highlightsEnabled by mutableStateOf(true)
        var aboutOpened = false

        composeRule.setContent {
            MorselTheme(dynamicColor = false) {
                Surface {
                    Column(
                        modifier = Modifier
                            .verticalScroll(rememberScrollState())
                            .padding(24.dp)
                    ) {
                        MealBalanceStep(
                            highlightsEnabled = highlightsEnabled,
                            sampleDescription = sample,
                            sampleSummary = summary,
                            is24Hour = false,
                            locale = Locale.US,
                            onToggleHighlights = { highlightsEnabled = it },
                            onOpenAbout = { aboutOpened = true }
                        )
                    }
                }
            }
        }

        composeRule.onNodeWithText(sample).assertIsDisplayed()
        composeRule.onNodeWithText("Balanced plate · 3/3").assertIsDisplayed()

        composeRule.onNodeWithText("Show meal balance highlights").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertFalse(highlightsEnabled)
        composeRule.onNodeWithText("Balanced plate · 3/3").assertDoesNotExist()

        composeRule.onNodeWithText("About the Healthy Eating Plate").performScrollTo().performClick()
        assertTrue(aboutOpened)
    }
}
