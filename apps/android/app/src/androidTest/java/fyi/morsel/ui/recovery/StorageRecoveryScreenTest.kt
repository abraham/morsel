package fyi.morsel.ui.recovery

import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import fyi.morsel.ui.theme.MorselTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class StorageRecoveryScreenTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun reset_requiresExplicitConfirmation() {
        composeRule.enableAccessibilityChecks()
        var resets = 0
        composeRule.setContent {
            MorselTheme(dynamicColor = false) {
                StorageRecoveryScreen(unrecoverable = true, onRetry = {}, onReset = { resets += 1 })
            }
        }

        composeRule.onNodeWithText("Reset Morsel").performClick()
        composeRule.onNodeWithText("Cancel").performClick()
        assertEquals(0, resets)

        composeRule.onNodeWithText("Reset Morsel").performClick()
        composeRule.onNodeWithText("Delete everything").performClick()
        assertEquals(1, resets)
    }

    @Test
    fun retryableFailure_offersNoReset() {
        var retries = 0
        composeRule.setContent {
            MorselTheme(dynamicColor = false) {
                StorageRecoveryScreen(unrecoverable = false, onRetry = { retries += 1 }, onReset = {})
            }
        }

        composeRule.onAllNodesWithText("Reset Morsel").assertCountEquals(0)
        composeRule.onNodeWithText("Try again").performClick()
        assertEquals(1, retries)
    }

    @Test
    fun migratingLoadingScreen_displaysUpdateMessageAndPassesAtf() {
        composeRule.enableAccessibilityChecks()
        composeRule.setContent {
            MorselTheme(dynamicColor = false) {
                StorageLoadingScreen(migrating = true)
            }
        }

        composeRule.onNodeWithText("Updating your food log…").assertExists()
        composeRule.onNodeWithText("Migrating your encrypted database. This only takes a moment.").assertExists()
    }

    @Test
    fun busyState_disablesAllActionsAndShowsProgressIndicator() {
        composeRule.enableAccessibilityChecks()
        composeRule.setContent {
            MorselTheme(dynamicColor = false) {
                StorageRecoveryScreen(
                    unrecoverable = true,
                    isBusy = true,
                    onRetry = {},
                    onReset = {},
                    onResetAndRestoreFromSync = {}
                )
            }
        }

        composeRule.onNodeWithContentDescription("Opening your food log").assertExists()
        composeRule.onNodeWithText("Try again").assertIsNotEnabled()
        composeRule.onNodeWithText("Reset Morsel").assertIsNotEnabled()
        composeRule.onNodeWithText("Reset & restore from sync").assertIsNotEnabled()
    }
}
