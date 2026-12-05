package fyi.morsel.ui.sync

import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import fyi.morsel.data.sync.SyncJoinMode
import fyi.morsel.data.sync.SyncQrCodec
import fyi.morsel.navigation.SyncPairMode
import fyi.morsel.ui.theme.MorselTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SyncPairDeviceScreenTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Before
    fun setUp() {
        composeRule.enableAccessibilityChecks()
    }

    @Test
    fun syncPairScreen_setsAndRestoresFlagSecureAndShowsQrAndMergeReplaceCancelPrompt() {
        var mounted by mutableStateOf(true)
        var state by mutableStateOf(
            SyncPairUiState(
                mode = SyncPairMode.SHOW_QR,
                step = SyncPairStep.SHOW_QR,
                qrMatrix = SyncQrCodec.encodeMatrix("morsel-pair://v1/test-payload", sizePx = 256),
                remainingSeconds = 120
            )
        )
        var confirmedMode: SyncJoinMode? = null
        var cancelled = false

        composeRule.setContent {
            MorselTheme(dynamicColor = false) {
                if (mounted) {
                    SyncPairDeviceScreen(
                        uiState = state,
                        hasCamera = false,
                        onToggleIncludePassword = { state = state.copy(includePasswordInQr = it) },
                        onShowNewQrCode = { state = state.copy(step = SyncPairStep.SHOW_QR, remainingSeconds = 120) },
                        onQrCodeScanned = {},
                        onPasswordInputChanged = {},
                        onTogglePasswordVisibility = {},
                        onSubmitPassword = {},
                        onSelectJoinMode = { state = state.copy(selectedJoinMode = it) },
                        onConfirmJoin = { confirmedMode = state.selectedJoinMode },
                        onCancelJoin = { cancelled = true },
                        onUseRecoveryPhraseInstead = {},
                        onNavigateBack = {}
                    )
                }
            }
        }

        // 1. FLAG_SECURE MUST be active while SyncPairDeviceScreen is mounted!
        composeRule.waitForIdle()
        var hasFlagSecure = false
        composeRule.runOnUiThread {
            hasFlagSecure = (
                composeRule.activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE
                ) != 0
        }
        assertTrue("Expected FLAG_SECURE to be set while SyncPairDeviceScreen is mounted", hasFlagSecure)

        // 2. QR code, 120 s countdown, and recovery phrase fallback link are displayed.
        composeRule.onNodeWithContentDescription("Device sync pairing QR code").assertIsDisplayed()
        composeRule.onNodeWithText("Hides in 120 s").assertIsDisplayed()
        composeRule.onNodeWithText("Use recovery phrase instead").performScrollTo().assertIsDisplayed()

        // 3. Auto-hidden state offers "Show new QR code".
        state = state.copy(step = SyncPairStep.QR_HIDDEN, qrMatrix = null, remainingSeconds = 0)
        composeRule.onNodeWithText("QR code hidden for your privacy").assertIsDisplayed()
        composeRule.onNodeWithText("Show new QR code").assertIsDisplayed()

        // 4. Confirm Join prompt shows WebDAV host, 8-char vault ID prefix, Merge (default), Replace, and Cancel.
        state = SyncPairUiState(
            mode = SyncPairMode.SCAN_QR,
            step = SyncPairStep.CONFIRM_JOIN,
            scannedHost = "files.example.com",
            scannedVaultIdPrefix = "550e8400",
            hasExistingLocalData = true,
            selectedJoinMode = SyncJoinMode.MERGE
        )
        composeRule.onNodeWithText("Server: files.example.com").assertIsDisplayed()
        composeRule.onNodeWithText("Vault ID: 550e8400…").assertIsDisplayed()
        composeRule.onNodeWithText("You already have meals on this device").assertIsDisplayed()
        composeRule.onNodeWithText("Merge with this vault").assertIsDisplayed()
        composeRule.onNodeWithText("Replace local data with vault").performScrollTo().performClick()
        composeRule.onNodeWithText("Join vault").performScrollTo().performClick()
        assertEquals(SyncJoinMode.REPLACE, confirmedMode)

        composeRule.onNodeWithText("Cancel").performScrollTo().performClick()
        assertTrue(cancelled)

        // 5. Disposing SyncPairDeviceScreen restores prior window flags (FLAG_SECURE cleared)!
        mounted = false
        composeRule.waitForIdle()
        composeRule.runOnUiThread {
            hasFlagSecure = (
                composeRule.activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE
                ) != 0
        }
        assertFalse("Expected FLAG_SECURE to be cleared on disposal", hasFlagSecure)
    }

    @Test
    fun qrCameraUnavailableCard_displaysFallbackCopyAndRetriesOnTap() {
        var retries = 0

        composeRule.setContent {
            MorselTheme(dynamicColor = false) {
                QrCameraUnavailableCard(onRetry = { retries += 1 })
            }
        }

        composeRule.onNodeWithText(
            "Couldn’t open the camera on this device. Try again or use your 24-word recovery phrase instead."
        ).assertIsDisplayed()
        composeRule.onNodeWithText("Try again").assertIsDisplayed().performClick()
        assertEquals(1, retries)
    }
}
