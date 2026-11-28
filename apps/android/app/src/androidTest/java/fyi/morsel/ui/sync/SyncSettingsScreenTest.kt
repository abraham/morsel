package fyi.morsel.ui.sync

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import fyi.morsel.data.sync.SyncCadence
import fyi.morsel.data.sync.SyncPauseReason
import fyi.morsel.ui.theme.MorselTheme
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SyncSettingsScreenTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val today = LocalDate.of(2026, 11, 27)
    private val syncedEpochMs = Instant.parse("2026-11-27T12:25:00Z").toEpochMilli()

    @Before
    fun setUp() {
        composeRule.enableAccessibilityChecks()
    }

    @Test
    fun syncHub_coversOffSyncedSyncingErrorAndUpdateRequiredWithAccessibilityChecks() {
        var state by mutableStateOf(SyncSettingsUiState(enabled = false, hubStatus = SyncHubStatus.Off))
        var syncNowClicked = 0
        var chosenCadence: SyncCadence? = null
        var wifiOnlyValue = true

        composeRule.setContent {
            MorselTheme(dynamicColor = false) {
                SyncSettingsScreen(
                    uiState = state,
                    today = today,
                    zoneId = ZoneOffset.UTC,
                    onSetUpWebDav = {},
                    onJoinExistingVault = {},
                    onSyncNow = { syncNowClicked += 1 },
                    onPairAnotherDevice = {},
                    onCadenceSelected = {
                        chosenCadence = it
                        state = state.copy(cadence = it)
                    },
                    onWifiOnlyPhotosChanged = {
                        wifiOnlyValue = it
                        state = state.copy(wifiOnlyPhotos = it)
                    },
                    onOpenWebDavServer = {},
                    onOpenRecoveryPhrase = {},
                    onRekeyVault = {},
                    onTurnOffSync = {},
                    onDeleteRemoteData = {},
                    onNavigateBack = {}
                )
            }
        }

        // 1. Sync Off state.
        composeRule.onNodeWithText("Set up WebDAV sync").assertIsDisplayed()
        composeRule.onNodeWithText("Join existing vault").assertIsDisplayed()

        // 2. Synced state with 2 paired devices, clock warnings, cadence dialog, Wi-Fi toggle, and Sync now.
        state = SyncSettingsUiState(
            enabled = true,
            hubStatus = SyncHubStatus.Synced(syncedEpochMs),
            webDavHost = "files.example.com",
            cadence = SyncCadence.EVERY_6_HOURS,
            wifiOnlyPhotos = true,
            recoveryPhraseBackedUp = false,
            checkDeviceClockWarning = true,
            peerClockAheadWarning = true,
            pairedDevices = listOf(
                SyncPairedDeviceItem("self", "Pixel 10", isThisDevice = true, lastSyncedAtEpochMs = syncedEpochMs),
                SyncPairedDeviceItem("peer", "Pixel Tablet", isThisDevice = false, lastSyncedAtEpochMs = syncedEpochMs)
            )
        )
        composeRule.onNodeWithText("WebDAV · files.example.com").assertIsDisplayed()
        composeRule.onNodeWithText("Check device clock").assertIsDisplayed()
        composeRule.onNodeWithText("Another device’s clock is ahead").assertIsDisplayed()
        composeRule.onNodeWithText("PAIRED DEVICES (2)").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Pixel 10 (This device)").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Pixel Tablet").performScrollTo().assertIsDisplayed()

        composeRule.onNodeWithText("Sync now").performScrollTo().performClick()
        assertEquals(1, syncNowClicked)

        // Cadence picker dialog.
        composeRule.onNodeWithText("Background sync").performScrollTo().performClick()
        composeRule.onNodeWithText("Daily").performClick()
        assertEquals(SyncCadence.DAILY, chosenCadence)

        // Wi-Fi-only toggle.
        composeRule.onNodeWithText("Sync photos on Wi-Fi only").performScrollTo().performClick()
        assertFalse(wifiOnlyValue)

        // 3. Syncing state disables Sync now.
        state = state.copy(hubStatus = SyncHubStatus.Syncing)
        composeRule.onNodeWithText("Syncing…").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Sync now").assertIsNotEnabled()

        // 4. Error & re-keyed paused states.
        state = state.copy(hubStatus = SyncHubStatus.Error("Connection timed out"))
        composeRule.onNodeWithText("Sync paused · Check storage connection").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Connection timed out").assertIsDisplayed()

        state = state.copy(hubStatus = SyncHubStatus.Paused(SyncPauseReason.VAULT_REKEYED))
        composeRule.onNodeWithText("Sync vault was re-keyed · Pair again").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Join existing vault").assertIsDisplayed()

        // 5. Update-required read-only state.
        state = state.copy(hubStatus = SyncHubStatus.UpdateRequired)
        composeRule.onNodeWithText("Update Morsel to keep syncing").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Pair another device").assertIsNotEnabled()
        assertTrue(syncNowClicked == 1)
    }

    @Test
    fun syncHub_doubleConfirmsRemoveDeviceRekeyAndDeleteRemote() {
        var removedPeerId: String? = null
        var rekeyed = false
        var deletedRemote = false
        val state = SyncSettingsUiState(
            enabled = true,
            hubStatus = SyncHubStatus.Synced(syncedEpochMs),
            webDavHost = "files.example.com",
            pairedDevices = listOf(
                SyncPairedDeviceItem("self", "Pixel 10", isThisDevice = true, lastSyncedAtEpochMs = syncedEpochMs),
                SyncPairedDeviceItem(
                    "peer-1",
                    "Pixel Tablet",
                    isThisDevice = false,
                    lastSyncedAtEpochMs = syncedEpochMs
                )
            )
        )

        composeRule.setContent {
            MorselTheme(dynamicColor = false) {
                SyncSettingsScreen(
                    uiState = state,
                    today = today,
                    zoneId = ZoneOffset.UTC,
                    onSetUpWebDav = {},
                    onJoinExistingVault = {},
                    onSyncNow = {},
                    onPairAnotherDevice = {},
                    onCadenceSelected = {},
                    onWifiOnlyPhotosChanged = {},
                    onOpenWebDavServer = {},
                    onOpenRecoveryPhrase = {},
                    onRekeyVault = { rekeyed = true },
                    onTurnOffSync = {},
                    onDeleteRemoteData = { deletedRemote = true },
                    onRemoveDevice = { removedPeerId = it },
                    onNavigateBack = {}
                )
            }
        }

        // Remove device via peer overflow menu (double-confirmed with app password reminder).
        composeRule.onNodeWithContentDescription("Device options for Pixel Tablet").performScrollTo().performClick()
        composeRule.onNodeWithText("Remove device").performClick()
        composeRule.onNodeWithText("Remove Pixel Tablet?").assertIsDisplayed()
        composeRule.onNodeWithText("Continue").performClick()
        composeRule.onNodeWithText("Confirm removing Pixel Tablet").assertIsDisplayed()
        composeRule.onNodeWithText("Remove device").performClick()
        assertEquals("peer-1", removedPeerId)

        // Reset & re-key vault double-confirmation.
        composeRule.onNodeWithText("Reset & re-key vault").performScrollTo().performClick()
        composeRule.onNodeWithText("Reset & re-key vault?").assertIsDisplayed()
        composeRule.onNodeWithText("Continue").performClick()
        composeRule.onNodeWithText("Confirm vault re-key").assertIsDisplayed()
        composeRule.onNodeWithText("Re-key vault").performClick()
        assertTrue(rekeyed)

        // Delete remote sync data double-confirmation.
        composeRule.onNodeWithText("Delete remote sync data").performScrollTo().performClick()
        composeRule.onNodeWithText("Delete remote sync data?").assertIsDisplayed()
        composeRule.onNodeWithText("Continue").performClick()
        composeRule.onNodeWithText("Confirm deleting remote data").assertIsDisplayed()
        composeRule.onNodeWithText("Delete remote data").performClick()
        assertTrue(deletedRemote)
    }
}
