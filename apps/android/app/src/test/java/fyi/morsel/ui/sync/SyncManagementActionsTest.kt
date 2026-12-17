package fyi.morsel.ui.sync

import fyi.morsel.data.FakeEntryDao
import fyi.morsel.data.FakePlannedEntryDao
import fyi.morsel.data.FakeSavedPlaceDao
import fyi.morsel.data.RecordingTransactionRunner
import fyi.morsel.data.SavedPlaceRepository
import fyi.morsel.data.balance.FakeMealBalanceDao
import fyi.morsel.data.crypto.InMemoryKeyEncryptionKeys
import fyi.morsel.data.crypto.WrappedKeyFile
import fyi.morsel.data.goals.FakeGoalDao
import fyi.morsel.data.sync.CreateVaultResult
import fyi.morsel.data.sync.FakeSyncBlobQueueDao
import fyi.morsel.data.sync.FakeSyncBucketStateDao
import fyi.morsel.data.sync.FakeSyncLocalStateDao
import fyi.morsel.data.sync.FakeSyncOwnSegmentDao
import fyi.morsel.data.sync.FakeSyncPeerDao
import fyi.morsel.data.sync.FakeSyncRecordDao
import fyi.morsel.data.sync.InMemorySyncPreferencesStore
import fyi.morsel.data.sync.InMemorySyncStorage
import fyi.morsel.data.sync.JoinVaultResult
import fyi.morsel.data.sync.PersistentHlcClock
import fyi.morsel.data.sync.SyncCycleOutcome
import fyi.morsel.data.sync.SyncEngine
import fyi.morsel.data.sync.SyncJoinMode
import fyi.morsel.data.sync.SyncKeyManager
import fyi.morsel.data.sync.SyncPauseReason
import fyi.morsel.data.sync.SyncProbeFailureReason
import fyi.morsel.data.sync.SyncProbeResult
import fyi.morsel.data.sync.SyncProjector
import fyi.morsel.data.sync.SyncPublisher
import fyi.morsel.data.sync.SyncPuller
import fyi.morsel.data.sync.SyncRecordWriter
import fyi.morsel.data.sync.SyncSeeder
import fyi.morsel.data.sync.SyncWebDavCredentials
import java.io.File
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * End-to-end ViewModel + [SyncEngine] verification of all 5 Phase 4.7 management actions:
 * update WebDAV credentials, remove device (with returning removed-device pause), reset & re-key vault
 * (with stale-device pause), turn off sync, and delete remote sync data.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SyncManagementActionsTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val testDispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private inner class DeviceNode(val name: String, val storage: InMemorySyncStorage) {
        val clock = Clock.fixed(Instant.ofEpochMilli(1_750_000_000_000L), ZoneOffset.UTC)
        val keyManager = SyncKeyManager(
            WrappedKeyFile(
                file = lazyOf(File(tempFolder.root, "$name.key")),
                domain = "sync-state",
                keks = InMemoryKeyEncryptionKeys()
            )
        )
        val prefs = InMemorySyncPreferencesStore()
        val entryDao = FakeEntryDao()
        val savedPlaceDao = FakeSavedPlaceDao()
        val plannedEntryDao = FakePlannedEntryDao()
        val goalDao = FakeGoalDao()
        val mealBalanceDao = FakeMealBalanceDao()
        val recordDao = FakeSyncRecordDao()
        val bucketDao = FakeSyncBucketStateDao()
        val ownSegDao = FakeSyncOwnSegmentDao()
        val localDao = FakeSyncLocalStateDao()
        val peerDao = FakeSyncPeerDao()
        val blobDao = FakeSyncBlobQueueDao()
        val tx = RecordingTransactionRunner()
        val hlc = PersistentHlcClock(localDao, clock)
        val writer = SyncRecordWriter(
            syncRecordDao = recordDao,
            syncBucketStateDao = bucketDao,
            hlcClock = hlc,
            isSyncEnabled = { prefs.preferences.value.enabled },
            selfDeviceIdProvider = { keyManager.withBundle { it.deviceId } }
        )
        val projector = SyncProjector(recordDao, entryDao, plannedEntryDao, savedPlaceDao, goalDao, mealBalanceDao)
        val seeder = SyncSeeder(
            recordDao, bucketDao, blobDao, hlc, projector,
            entryDao, savedPlaceDao, plannedEntryDao, goalDao, mealBalanceDao
        )
        val puller = SyncPuller(recordDao, bucketDao, peerDao, blobDao, hlc, projector, tx, clock)
        val publisher = SyncPublisher(recordDao, bucketDao, ownSegDao, localDao, peerDao, tx, clock)
        var disabledCallbackCount = 0
        val engine = SyncEngine(
            keyManager = keyManager,
            preferencesStore = prefs,
            seeder = seeder,
            puller = puller,
            publisher = publisher,
            projector = projector,
            syncRecordDao = recordDao,
            syncBucketStateDao = bucketDao,
            syncOwnSegmentDao = ownSegDao,
            syncLocalStateDao = localDao,
            syncPeerDao = peerDao,
            syncBlobQueueDao = blobDao,
            entryDao = entryDao,
            savedPlaceDao = savedPlaceDao,
            plannedEntryDao = plannedEntryDao,
            goalDao = goalDao,
            mealBalanceDao = mealBalanceDao,
            transactionRunner = tx,
            storageFactory = { storage },
            deviceDisplayNameProvider = { name },
            clock = clock,
            onSyncDisabled = { disabledCallbackCount += 1 },
            ioDispatcher = testDispatcher
        )
        val savedPlaceRepo = SavedPlaceRepository(savedPlaceDao, tx, clock, writer)
        val viewModel = SyncSettingsViewModel(
            preferencesStore = prefs,
            syncEngine = engine,
            syncScheduler = null,
            syncKeyManager = keyManager,
            syncPeerDao = peerDao,
            syncLocalStateDao = localDao,
            syncBlobQueueDao = blobDao,
            deviceDisplayName = name,
            ioDispatcher = testDispatcher
        )
    }

    @Test
    fun managementActions_updateCredsRemoveDeviceRekeyTurnOffAndDeleteRemote() = runTest(testDispatcher) {
        val storage = InMemorySyncStorage()
        val devA = DeviceNode("Pixel 10", storage)
        val devB = DeviceNode("Pixel Tablet", storage)
        val collectorA = backgroundScope.launch { devA.viewModel.uiState.collect() }

        devA.savedPlaceRepo.savePlace("Tartine")
        SyncWebDavCredentials.fromStrings("https://dav1.example.com/morsel/", "abraham", "pw1").use { creds ->
            assertTrue(devA.engine.createVault(creds) is CreateVaultResult.Created)
            val key = devA.keyManager.withBundle { it.vaultKeyCopy() }!!
            assertTrue(devB.engine.joinVault(creds, key, SyncJoinMode.REPLACE) is JoinVaultResult.Joined)
        }
        assertTrue(devA.engine.runSyncCycle() is SyncCycleOutcome.Completed)
        devA.viewModel.onRefreshMetadata()
        advanceUntilIdle()
        assertEquals("dav1.example.com", devA.viewModel.uiState.value.webDavHost)

        // 1. Update WebDAV credentials: probe failure rejects without overwriting; valid credentials update host!
        devA.viewModel.onOpenWebDavDialog()
        advanceUntilIdle()
        devA.viewModel.onWebDavUrlChanged("https://dav2.example.com/morsel/")
        devA.viewModel.onWebDavPasswordChanged("bad-pw")
        storage.probeFailure = SyncProbeResult.Failure(SyncProbeFailureReason.AUTH_FAILED)
        devA.viewModel.onSaveWebDavCredentials()
        advanceUntilIdle()
        assertEquals(SyncSetupError.AUTH_FAILED, devA.viewModel.uiState.value.webDavDialog.setupError)
        assertEquals("dav1.example.com", devA.viewModel.uiState.value.webDavHost)

        storage.probeFailure = null
        devA.viewModel.onWebDavPasswordChanged("rotated-token-2")
        devA.viewModel.onSaveWebDavCredentials()
        advanceUntilIdle()
        assertFalse(devA.viewModel.uiState.value.webDavDialog.visible)
        assertEquals("dav2.example.com", devA.viewModel.uiState.value.webDavHost)

        // 2. Remove device -> returning Device B pauses with DEVICE_REMOVED!
        val bDeviceId = devB.keyManager.withBundle { it.deviceId }!!
        devA.viewModel.onRemoveDevice(bDeviceId)
        advanceUntilIdle()
        val removedOutcome = devB.engine.runSyncCycle()
        assertTrue(removedOutcome is SyncCycleOutcome.Paused)
        assertEquals(SyncPauseReason.DEVICE_REMOVED, (removedOutcome as SyncCycleOutcome.Paused).reason)

        // 3. Reset & re-key vault -> new vaultId, RekeySucceeded dialog, and stale Device B pauses with VAULT_REKEYED!
        val oldVaultId = devA.keyManager.withBundle { it.vaultId }!!
        devA.viewModel.onRekeyVault()
        advanceUntilIdle()
        assertEquals(SyncManagementState.RekeySucceeded, devA.viewModel.uiState.value.managementState)
        val newVaultId = devA.keyManager.withBundle { it.vaultId }!!
        assertNotEquals(oldVaultId, newVaultId)
        val staleOutcome = devB.engine.runSyncCycle()
        assertTrue(staleOutcome is SyncCycleOutcome.Paused)
        assertEquals(SyncPauseReason.VAULT_REKEYED, (staleOutcome as SyncCycleOutcome.Paused).reason)

        // 4. Delete remote sync data -> server emptied, local data intact, sync disabled + WorkManager cancelled!
        devA.viewModel.onDeleteRemoteSyncData()
        advanceUntilIdle()
        assertFalse(devA.prefs.preferences.value.enabled)
        assertFalse(devA.keyManager.hasBundle())
        assertTrue(storage.snapshotFilePaths().isEmpty())
        assertEquals(1, devA.disabledCallbackCount)
        assertEquals(listOf("Tartine"), devA.savedPlaceDao.getAllSavedPlaces().map { it.label })

        // 5. Recreate + Turn off sync -> local data intact, sync disabled + WorkManager cancelled!
        SyncWebDavCredentials.fromStrings("https://dav2.example.com/morsel/", "abraham", "pw").use { creds ->
            assertTrue(devA.engine.createVault(creds) is CreateVaultResult.Created)
        }
        devA.viewModel.onTurnOffSync()
        advanceUntilIdle()
        assertFalse(devA.prefs.preferences.value.enabled)
        assertEquals(2, devA.disabledCallbackCount)
        assertEquals(listOf("Tartine"), devA.savedPlaceDao.getAllSavedPlaces().map { it.label })

        collectorA.cancel()
    }
}
