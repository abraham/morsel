package fyi.morsel.ui.sync

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import fyi.morsel.ui.settings.SettingsAiStatus
import fyi.morsel.ui.settings.SettingsScreen
import fyi.morsel.ui.settings.SettingsSyncStatus
import fyi.morsel.ui.theme.MorselTheme
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SyncSetupScreenTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Before
    fun setUp() {
        composeRule.enableAccessibilityChecks()
    }

    @Test
    fun settingsScreen_hidesDeviceSyncWhenDisabledAndShowsStatusesWhenEnabled() {
        var showSync by mutableStateOf(false)
        var syncStatus by mutableStateOf<SettingsSyncStatus>(SettingsSyncStatus.Disabled)
        var opened = false

        composeRule.setContent {
            MorselTheme(dynamicColor = false) {
                SettingsScreen(
                    enabledReminderCount = 0,
                    notificationsBlocked = false,
                    aiStatus = SettingsAiStatus.Unavailable,
                    onOpenMealNotifications = {},
                    onOpenAiSettings = {},
                    onNavigateBack = {},
                    syncStatus = syncStatus,
                    onOpenDeviceSync = if (showSync) {
                        { opened = true }
                    } else {
                        null
                    }
                )
            }
        }

        // Hidden in release builds (onOpenDeviceSync == null).
        composeRule.onNodeWithText("Device sync").assertDoesNotExist()

        // Shown in debug builds with Disabled summary.
        showSync = true
        composeRule.onNodeWithText("Device sync").assertIsDisplayed()
        composeRule.onNodeWithText("Off · Data stays on this device only").assertIsDisplayed()

        // Synced summary with locale-aware relative minutes & pluralized device count.
        syncStatus = SettingsSyncStatus.Synced(
            syncedAtEpochMs = 1_750_000_000_000L,
            deviceCount = 2,
            nowEpochMs = 1_750_000_240_000L
        )
        composeRule.onNodeWithText("Synced 4 min ago · 2 devices").assertIsDisplayed()

        // Error summary renders cleanly.
        syncStatus = SettingsSyncStatus.ErrorRekeyed
        composeRule.onNodeWithText("Sync vault was re-keyed · Pair again").assertIsDisplayed()

        composeRule.onNodeWithText("Device sync").performClick()
        assertTrue(opened)
    }

    @Test
    fun syncSetupScreen_accessibilityAndErrorToCreateSuccessFlow() {
        var state by mutableStateOf(SyncSetupUiState())

        composeRule.setContent {
            MorselTheme(dynamicColor = false) {
                SyncSetupScreen(
                    uiState = state,
                    onBaseUrlChanged = { state = state.copy(baseUrl = it, error = null) },
                    onUsernameChanged = { state = state.copy(username = it, error = null) },
                    onPasswordChanged = { state = state.copy(passwordOrToken = it, error = null) },
                    onTogglePasswordVisibility = { state = state.copy(passwordVisible = !state.passwordVisible) },
                    onTestConnection = {
                        state = when {
                            state.baseUrl.startsWith("http://") -> state.copy(error = SyncSetupError.HTTPS_REQUIRED)

                            state.passwordOrToken == "bad" -> state.copy(error = SyncSetupError.AUTH_FAILED)

                            else -> state.copy(
                                step = SyncSetupStep.CREATE_READY,
                                connectedHost = "files.example.com",
                                error = null
                            )
                        }
                    },
                    onCreateVault = {
                        state = state.copy(
                            step = SyncSetupStep.CREATED,
                            createdVaultId = "550e8400-e29b-41d4-a716-446655440000",
                            passwordOrToken = ""
                        )
                    },
                    onChangeServer = { state = state.copy(step = SyncSetupStep.CONNECT, error = null) },
                    onBackupRecoveryPhrase = {},
                    onPairAnotherDevice = {},
                    onJoinWithRecoveryPhrase = {},
                    onJoinWithQrCode = {},
                    onDone = {},
                    onNavigateBack = {}
                )
            }
        }

        // Step 1: HTTP URL shows actionable HTTPS error.
        composeRule.onNodeWithText("WebDAV folder URL").performTextInput("http://files.example.com/dav/")
        composeRule.onNodeWithText("Test connection").performClick()
        composeRule.onNodeWithText("HTTPS is required").assertIsDisplayed()

        // Toggle password visibility and show auth failure.
        state = state.copy(baseUrl = "https://files.example.com/dav/morsel/", passwordOrToken = "bad", error = null)
        composeRule.onNodeWithContentDescription("Show password").performClick()
        composeRule.onNodeWithContentDescription("Hide password").assertIsDisplayed()
        composeRule.onNodeWithText("Test connection").performClick()
        composeRule.onNodeWithText("Authentication failed").assertIsDisplayed()

        // Valid credentials advance to Create Ready -> Created!
        state = state.copy(passwordOrToken = "good-token", error = null)
        composeRule.onNodeWithText("Test connection").performClick()
        composeRule.onNodeWithText("Connected to files.example.com").assertIsDisplayed()
        composeRule.onNodeWithText("Create encrypted vault").performClick()

        composeRule.onNodeWithText("Encrypted vault created").assertIsDisplayed()
        composeRule.onNodeWithText("Back up recovery phrase").assertIsDisplayed()
        composeRule.onNodeWithText("Pair another device").assertIsDisplayed()
    }
}
