package fyi.morsel.ui.balance

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import fyi.morsel.R
import fyi.morsel.ui.theme.MorselTheme
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class HealthyEatingPlateAboutSheetTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Before
    fun setUp() {
        composeRule.enableAccessibilityChecks()
    }

    @Test
    fun aboutSheet_rendersTitleGuidanceAndAttribution() {
        composeRule.setContent {
            MorselTheme(dynamicColor = false) {
                HealthyEatingPlateAboutSheet(onDismiss = {})
            }
        }

        val activity = composeRule.activity
        composeRule.onNodeWithText(activity.getString(R.string.meal_balance_about_title)).assertIsDisplayed()
        composeRule.onNodeWithText(activity.getString(R.string.meal_balance_about_proportions)).assertIsDisplayed()
        composeRule.onNodeWithText(activity.getString(R.string.meal_balance_about_attribution))
            .performScrollTo()
            .assertIsDisplayed()
    }
}
