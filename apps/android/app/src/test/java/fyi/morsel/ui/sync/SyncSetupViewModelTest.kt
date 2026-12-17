package fyi.morsel.ui.sync

import fyi.morsel.data.FakeEntryDao
import fyi.morsel.data.FakePlannedEntryDao
import fyi.morsel.data.FakeSavedPlaceDao
import fyi.morsel.data.RecordingTransactionRunner
import fyi.morsel.data.balance.FakeMealBalanceDao
import fyi.morsel.data.crypto.InMemoryKeyEncryptionKeys
import fyi.morsel.data.crypto.WrappedKeyFile
import fyi.morsel.data.goals.FakeGoalDao
import fyi.morsel.data.sync.FakeSyncBlobQueueDao
import fyi.morsel.data.sync.FakeSyncBucketStateDao
import fyi.morsel.data.sync.FakeSyncLocalStateDao
import fyi.morsel.data.sync.FakeSyncOwnSegmentDao
import fyi.morsel.data.sync.FakeSyncPeerDao
import fyi.morsel.data.sync.FakeSyncRecordDao
import fyi.morsel.data.sync.InMemorySyncPreferencesStore
import fyi.morsel.data.sync.InMemorySyncStorage
import fyi.morsel.data.sync.PersistentHlcClock
import fyi.morsel.data.sync.SyncEngine
import fyi.morsel.data.sync.SyncKeyManager
import fyi.morsel.data.sync.SyncProbeFailureReason
import fyi.morsel.data.sync.SyncProbeResult
import fyi.morsel.data.sync.SyncProjector
import fyi.morsel.data.sync.SyncPublisher
import fyi.morsel.data.sync.SyncPuller
import fyi.morsel.data.sync.SyncSeeder
import fyi.morsel.data.sync.SyncStoragePaths
import fyi.morsel.data.sync.SyncVaultKeys
import fyi.morsel.data.sync.SyncVaultPointer
import java.io.File
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class SyncSetupViewModelTest {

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

    private fun createEngine(storage: InMemorySyncStorage): SyncEngine {
        val clock = Clock.fixed(Instant.ofEpochMilli(1_750_000_000_000L), ZoneOffset.UTC)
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
        val prefs = InMemorySyncPreferencesStore()
        val keyManager = SyncKeyManager(
            WrappedKeyFile(
                file = lazyOf(File(tempFolder.root, "morsel_sync.key")),
                domain = "sync-state",
                keks = InMemoryKeyEncryptionKeys()
            )
        )
        val hlc = PersistentHlcClock(localDao, clock)
        val projector = SyncProjector(recordDao, entryDao, plannedEntryDao, savedPlaceDao, goalDao, mealBalanceDao)
        val seeder = SyncSeeder(
            recordDao, bucketDao, blobDao, hlc, projector,
            entryDao, savedPlaceDao, plannedEntryDao, goalDao, mealBalanceDao
        )
        val puller = SyncPuller(recordDao, bucketDao, peerDao, blobDao, hlc, projector, tx, clock)
        val publisher = SyncPublisher(recordDao, bucketDao, ownSegDao, localDao, peerDao, tx, clock)
        return SyncEngine(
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
            deviceDisplayNameProvider = { "Test Phone" },
            clock = clock,
            ioDispatcher = testDispatcher
        )
    }

    @Test
    fun connectAndCreateVault_validatesErrorsThenCreatesVaultAndClearsCredentials() = runTest {
        val storage = InMemorySyncStorage()
        val engine = createEngine(storage)
        val vm = SyncSetupViewModel(storageFactory = { storage }, syncEngine = engine, syncScheduler = null)

        // 1. Cleartext HTTP -> HTTPS_REQUIRED.
        vm.onBaseUrlChanged("http://files.example.com/dav/morsel/")
        vm.onTestConnection()
        assertEquals(SyncSetupError.HTTPS_REQUIRED, vm.uiState.value.error)

        // 2. Embedded credentials -> EMBEDDED_CREDENTIALS.
        vm.onBaseUrlChanged("https://user:pass@files.example.com/dav/morsel/")
        vm.onTestConnection()
        assertEquals(SyncSetupError.EMBEDDED_CREDENTIALS, vm.uiState.value.error)

        // 3. Auth failure from probe -> AUTH_FAILED.
        vm.onBaseUrlChanged("https://files.example.com/dav/morsel/")
        vm.onUsernameChanged("abraham")
        vm.onPasswordChanged("wrong")
        storage.probeFailure = SyncProbeResult.Failure(SyncProbeFailureReason.AUTH_FAILED)
        vm.onTestConnection()
        advanceUntilIdle()
        assertEquals(SyncSetupError.AUTH_FAILED, vm.uiState.value.error)

        // 4. Read-only folder -> READ_ONLY.
        storage.probeFailure = null
        storage.readOnly = true
        vm.onTestConnection()
        advanceUntilIdle()
        assertEquals(SyncSetupError.READ_ONLY, vm.uiState.value.error)

        // 5. Writable empty folder -> CREATE_READY -> CREATED (and password cleared!).
        storage.readOnly = false
        vm.onPasswordChanged("good-app-token")
        vm.onTestConnection()
        advanceUntilIdle()
        assertEquals(SyncSetupStep.CREATE_READY, vm.uiState.value.step)
        assertEquals("files.example.com", vm.uiState.value.connectedHost)
        assertNull(vm.uiState.value.error)

        vm.onCreateVault()
        advanceUntilIdle()
        assertEquals(SyncSetupStep.CREATED, vm.uiState.value.step)
        assertNotNull(vm.uiState.value.createdVaultId)
        assertEquals("", vm.uiState.value.passwordOrToken)

        // 6. onCleared wipes all state.
        vm.onCleared()
        assertEquals(SyncSetupUiState(), vm.uiState.value)
    }

    @Test
    fun testConnection_existingVaultPointerRoutesToJoinInsteadOfOverwrite() = runTest {
        val storage = InMemorySyncStorage()
        val vaultId = "550e8400-e29b-41d4-a716-446655440000"
        val key = ByteArray(32) { 1 }
        SyncVaultKeys.derive(vaultId, key).use { keys ->
            val pointer = SyncVaultPointer(vaultId = vaultId, mac = keys.computeVaultPointerMac())
            storage.put(SyncStoragePaths.VAULT_POINTER_PATH, pointer.toCanonicalBytes())
        }

        val vm = SyncSetupViewModel(storageFactory = { storage }, syncEngine = null, syncScheduler = null)
        vm.onBaseUrlChanged("https://files.example.com/dav/morsel/")
        vm.onTestConnection()
        advanceUntilIdle()

        assertEquals(SyncSetupStep.EXISTING_VAULT_FOUND, vm.uiState.value.step)
        assertEquals("550e8400", vm.uiState.value.existingVaultIdPrefix)
        assertTrue(vm.uiState.value.error == null)
    }
}
