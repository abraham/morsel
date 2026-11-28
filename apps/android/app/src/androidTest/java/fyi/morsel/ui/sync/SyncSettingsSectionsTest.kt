package fyi.morsel.ui.sync

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import fyi.morsel.data.sync.SyncCadence
import fyi.morsel.data.sync.SyncPauseReason
import fyi.morsel.ui.theme.MorselTheme
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SyncSettingsSectionsTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val today = LocalDate.of(2026, 11, 27)
    private val syncedEpochMs = Instant.parse("2026-11-27T12:25:00Z").toEpochMilli()

    @Before
    fun setUp() {
        composeRule.enableAccessibilityChecks()
    }

    @Test
    fun syncStatusCard_showsPendingPhotosNullTimestampAndDeviceRemovedPausedState() {
        var state by mutableStateOf(
            SyncSettingsUiState(
                enabled = true,
                hubStatus = SyncHubStatus.Synced(syncedAtEpochMs = null),
                pendingPhotoCount = 3,
                webDavHost = "cloud.example.com"
            )
        )
        var pairClicked = false
        var joinClicked = false

        composeRule.setContent {
            MorselTheme(dynamicColor = false) {
                Surface(modifier = Modifier.padding(16.dp)) {
                    SyncStatusCard(
                        uiState = state,
                        today = today,
                        zoneId = ZoneOffset.UTC,
                        onSyncNow = {},
                        onPairAnotherDevice = { pairClicked = true },
                        onJoinExistingVault = { joinClicked = true }
                    )
                }
            }
        }

        composeRule.onNodeWithText("Synced").assertIsDisplayed()
        composeRule.onNodeWithText("3 photos", substring = true).assertIsDisplayed()
        composeRule.onNodeWithText("Pair another device").assertIsDisplayed().performClick()
        assertTrue(pairClicked)

        composeRule.runOnIdle {
            state = state.copy(hubStatus = SyncHubStatus.Paused(SyncPauseReason.DEVICE_REMOVED))
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("This device was removed · Pair again").assertIsDisplayed()
        composeRule.onNodeWithText("Sync now").assertDoesNotExist()
        composeRule.onNodeWithText("Join existing vault").assertIsDisplayed().performClick()
        assertTrue(joinClicked)
    }

    @Test
    fun pairedDevicesOptionsAndRecoverySections_dispatchActionsAndHideOptionalRows() {
        var webDavHost by mutableStateOf<String?>("cloud.example.com")
        var backedUp by mutableStateOf(true)
        var openedServer = false
        var openedPhrase = false
        var turnedOff = false
        var requestedRemove: SyncPairedDeviceItem? = null

        val devices = listOf(
            SyncPairedDeviceItem("self", "Pixel 10", isThisDevice = true, lastSyncedAtEpochMs = syncedEpochMs),
            SyncPairedDeviceItem("peer", "Tablet", isThisDevice = false, lastSyncedAtEpochMs = null)
        )

        composeRule.setContent {
            MorselTheme(dynamicColor = false) {
                Surface {
                    Column(
                        modifier = Modifier
                            .verticalScroll(rememberScrollState())
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        PairedDevicesSection(
                            devices = devices,
                            today = today,
                            zoneId = ZoneOffset.UTC,
                            onRequestRemoveDevice = { requestedRemove = it }
                        )
                        SyncOptionsSection(
                            cadence = SyncCadence.HOURLY,
                            wifiOnlyPhotos = true,
                            webDavHost = webDavHost,
                            onOpenCadencePicker = {},
                            onWifiOnlyPhotosChanged = {},
                            onOpenWebDavServer = { openedServer = true }
                        )
                        RecoveryAndSafetySection(
                            recoveryPhraseBackedUp = backedUp,
                            onOpenRecoveryPhrase = { openedPhrase = true },
                            onRekeyVault = {},
                            onTurnOffSync = { turnedOff = true },
                            onDeleteRemoteData = {}
                        )
                    }
                }
            }
        }

        // Current device has no overflow menu; peer device opens Remove menu.
        composeRule.onNodeWithContentDescription("Device options for Pixel 10").assertDoesNotExist()
        composeRule.onNodeWithContentDescription("Device options for Tablet").performScrollTo().performClick()
        composeRule.onNodeWithText("Remove device").performClick()
        assertEquals("peer", requestedRemove?.deviceId)

        // WebDAV server row opens editor when host is present and hides when null.
        composeRule.onNodeWithText("cloud.example.com").performScrollTo().assertIsDisplayed().performClick()
        assertTrue(openedServer)

        composeRule.runOnIdle { webDavHost = null }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("cloud.example.com").assertDoesNotExist()

        // Recovery phrase status & turn off action.
        composeRule.onNodeWithText("Backed up").performScrollTo().assertIsDisplayed().performClick()
        assertTrue(openedPhrase)

        composeRule.runOnIdle { backedUp = false }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Not backed up").performScrollTo().assertIsDisplayed()

        composeRule.onNodeWithText("Turn off sync on this device").performScrollTo().performClick()
        assertTrue(turnedOff)
    }
}
