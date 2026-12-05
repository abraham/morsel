package fyi.morsel.ui.sync

import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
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
class SyncSettingsDialogsTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Before
    fun setUp() {
        composeRule.enableAccessibilityChecks()
    }

    @Test
    fun updateWebDavDialog_rendersErrorsPasswordToggleTestingStateAndSave() {
        var dialogState by mutableStateOf(
            WebDavEditDialogState(
                visible = true,
                authStage = WebDavAuthStage.BASIC_CREDENTIALS,
                baseUrl = "https://cloud.example.com/dav",
                username = "alice",
                passwordOrToken = "secret",
                vaultMismatch = true
            )
        )
        var saveClicked = false
        var toggledVisibility = false

        composeRule.setContent {
            MorselTheme(dynamicColor = false) {
                UpdateWebDavDialog(
                    state = dialogState,
                    onUrlChanged = { dialogState = dialogState.copy(baseUrl = it) },
                    onUsernameChanged = { dialogState = dialogState.copy(username = it) },
                    onPasswordChanged = { dialogState = dialogState.copy(passwordOrToken = it) },
                    onTogglePasswordVisibility = {
                        toggledVisibility = true
                        dialogState = dialogState.copy(passwordVisible = !dialogState.passwordVisible)
                    },
                    onSave = { saveClicked = true },
                    onDismiss = {}
                )
            }
        }

        composeRule.onNodeWithText("WebDAV server").assertIsDisplayed()
        composeRule.onNodeWithText("This WebDAV folder holds a different sync vault").assertIsDisplayed()

        composeRule.onNodeWithContentDescription("Show password").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertTrue(toggledVisibility)
        composeRule.onNodeWithContentDescription("Hide password").assertIsDisplayed()

        composeRule.onNodeWithText("Test & save").assertIsDisplayed().performClick()
        assertTrue(saveClicked)

        composeRule.runOnIdle {
            dialogState = dialogState.copy(
                vaultMismatch = false,
                setupError = SyncSetupError.AUTH_FAILED,
                isTesting = true
            )
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Authentication failed").assertIsDisplayed()
        composeRule.onNodeWithText("Testing connection…").assertIsDisplayed().assertIsNotEnabled()
        composeRule.onNodeWithText("Cancel").assertIsNotEnabled()
    }

    @Test
    fun syncSettingsDialogs_coverRekeyPendingPhotosRekeySucceededErrorAndTurnOff() {
        var managementState by mutableStateOf<SyncManagementState>(SyncManagementState.RekeyPendingPhotos(2))
        var showTurnOff by mutableStateOf(false)
        var downloadedThenRekey = false
        var openedRecoveryPhrase = false
        var turnedOffSync = false
        var dismissedManagementCount = 0

        composeRule.setContent {
            MorselTheme(dynamicColor = false) {
                SyncSettingsDialogs(
                    uiState = SyncSettingsUiState(enabled = true, managementState = managementState),
                    showCadenceDialog = false,
                    onDismissCadenceDialog = {},
                    onCadenceSelected = {},
                    removeDeviceCandidate = null,
                    removeConfirmStep = 0,
                    onAdvanceRemoveConfirm = {},
                    onDismissRemoveConfirm = {},
                    onConfirmRemoveDevice = {},
                    rekeyConfirmStep = 0,
                    onAdvanceRekeyConfirm = {},
                    onDismissRekeyConfirm = {},
                    onConfirmRekeyVault = {},
                    showTurnOffDialog = showTurnOff,
                    onDismissTurnOffDialog = { showTurnOff = false },
                    onConfirmTurnOffSync = { turnedOffSync = true },
                    deleteRemoteConfirmStep = 0,
                    onAdvanceDeleteRemoteConfirm = {},
                    onDismissDeleteRemoteConfirm = {},
                    onConfirmDeleteRemoteData = {},
                    onOpenRecoveryPhrase = { openedRecoveryPhrase = true },
                    onDownloadPendingPhotosThenRekey = { downloadedThenRekey = true },
                    onDismissManagementDialog = {
                        dismissedManagementCount += 1
                        managementState = SyncManagementState.Idle
                    },
                    onWebDavUrlChanged = {},
                    onWebDavUsernameChanged = {},
                    onWebDavPasswordChanged = {},
                    onToggleWebDavPasswordVisibility = {},
                    onSaveWebDavCredentials = {},
                    onDismissWebDavDialog = {}
                )
            }
        }

        // 1. RekeyPendingPhotos dialog.
        composeRule.onNodeWithText("Download photos now").assertIsDisplayed().performClick()
        assertTrue(downloadedThenRekey)

        // 2. RekeySucceeded dialog opens recovery phrase backup.
        composeRule.runOnIdle { managementState = SyncManagementState.RekeySucceeded }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Vault re-keyed").assertIsDisplayed()
        composeRule.onNodeWithText("Back up recovery phrase").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertTrue(openedRecoveryPhrase)

        // 3. Error management dialog.
        composeRule.runOnIdle { managementState = SyncManagementState.Error("Server unreachable") }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Server unreachable").assertIsDisplayed()
        composeRule.onNodeWithText("Done").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertTrue(dismissedManagementCount >= 2)

        // 4. Turn off sync confirmation dialog.
        composeRule.runOnIdle { showTurnOff = true }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Turn off sync on this device?").assertIsDisplayed()
        composeRule.onNodeWithText("Turn off sync").assertIsDisplayed().performClick()
        assertTrue(turnedOffSync)
    }
}
