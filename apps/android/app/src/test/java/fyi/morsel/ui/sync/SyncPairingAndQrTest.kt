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
import fyi.morsel.data.sync.SyncJoinMode
import fyi.morsel.data.sync.SyncKeyManager
import fyi.morsel.data.sync.SyncPairingPayload
import fyi.morsel.data.sync.SyncProjector
import fyi.morsel.data.sync.SyncPublisher
import fyi.morsel.data.sync.SyncPuller
import fyi.morsel.data.sync.SyncQrCodec
import fyi.morsel.data.sync.SyncSecretBundle
import fyi.morsel.data.sync.SyncSeeder
import fyi.morsel.data.sync.SyncStoragePaths
import fyi.morsel.data.sync.SyncVaultKeys
import fyi.morsel.data.sync.SyncVaultPointer
import fyi.morsel.data.sync.SyncWebDavCredentials
import fyi.morsel.navigation.SyncPairMode
import java.io.File
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class SyncPairingAndQrTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val testDispatcher = StandardTestDispatcher()
    private val vaultId = "550e8400-e29b-41d4-a716-446655440000"
    private val deviceId = "11111111-1111-4111-8111-111111111111"
    private val vaultKey = ByteArray(32) { (it * 5 + 1).toByte() }

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun pairingPayloadAndZxingQr_roundTripWithAndWithoutPasswordAndZeroBuffers() {
        val withPwd = SyncPairingPayload(
            vaultId = vaultId,
            vaultKey = vaultKey,
            baseUrl = "https://files.example.com/dav/morsel/",
            username = "abraham",
            passwordOrToken = "app-token-xyz".toCharArray()
        )
        val uri = withPwd.encodeUri()
        assertTrue(uri.startsWith(SyncPairingPayload.URI_PREFIX))
        withPwd.close()
        assertTrue(withPwd.secretsZeroed())

        // Encode into ZXing BitMatrix, convert to grayscale YUV luminance, and decode back offline!
        val matrix = SyncQrCodec.encodeMatrix(uri, sizePx = 320)
        val yuv = ByteArray(matrix.width * matrix.height) { idx ->
            val x = idx % matrix.width
            val y = idx / matrix.width
            if (matrix[x, y]) 0x00.toByte() else 0xFF.toByte()
        }
        val scannedUri = SyncQrCodec.decodeFromYuvLuminance(yuv, matrix.width, matrix.height)
        assertEquals(uri, scannedUri)

        SyncPairingPayload.decodeUri(scannedUri!!).use { decoded ->
            assertEquals(vaultId, decoded.vaultId)
            assertArrayEquals(vaultKey, decoded.vaultKeyCopy())
            assertEquals("https://files.example.com/dav/morsel/", decoded.baseUrl)
            assertEquals("abraham", decoded.username)
            assertTrue(decoded.hasPasswordOrToken)
            assertEquals("app-token-xyz", String(decoded.passwordOrTokenCopy()!!))
        }

        // Without password (per-device app password flow).
        SyncPairingPayload(
            vaultId = vaultId,
            vaultKey = vaultKey,
            baseUrl = "https://files.example.com/dav/morsel/",
            username = "abraham",
            passwordOrToken = null
        ).use { noPwd ->
            SyncPairingPayload.decodeUri(noPwd.encodeUri()).use { decoded ->
                assertFalse(decoded.hasPasswordOrToken)
                assertNull(decoded.passwordOrTokenCopy())
            }
        }
    }

    @Test
    fun showQrMode_autoHidesAfter120SecondsAndRegeneratesOnRequest() = runTest(testDispatcher) {
        val keyManager = SyncKeyManager(
            WrappedKeyFile(
                file = lazyOf(File(tempFolder.root, "show.key")),
                domain = "sync-state",
                keks = InMemoryKeyEncryptionKeys()
            )
        )
        SyncWebDavCredentials.fromStrings("https://files.example.com/dav/morsel/", "abraham", "pw").use { creds ->
            SyncSecretBundle(vaultId, vaultKey, deviceId, creds).use { bundle ->
                keyManager.write(bundle)
            }
        }

        val vm = SyncPairDeviceViewModel(
            initialMode = SyncPairMode.SHOW_QR,
            keyManager = keyManager,
            storageFactory = { InMemorySyncStorage() },
            syncEngine = null,
            syncScheduler = null,
            ioDispatcher = testDispatcher
        )
        testScheduler.runCurrent()

        assertEquals(SyncPairStep.SHOW_QR, vm.uiState.value.step)
        assertNotNull(vm.uiState.value.qrMatrix)
        assertEquals(120, vm.uiState.value.remainingSeconds)

        // At 119 s, QR is still visible with 1 s remaining.
        advanceTimeBy(119_001L)
        assertEquals(SyncPairStep.SHOW_QR, vm.uiState.value.step)
        assertEquals(1, vm.uiState.value.remainingSeconds)
        assertNotNull(vm.uiState.value.qrMatrix)

        // At 120 s, QR is cleared from memory and hidden!
        advanceTimeBy(1_000L)
        assertEquals(SyncPairStep.QR_HIDDEN, vm.uiState.value.step)
        assertNull(vm.uiState.value.qrMatrix)
        assertEquals(0, vm.uiState.value.remainingSeconds)

        // "Show new QR code" regenerates and resets timer to 120 s.
        vm.onShowNewQrCode()
        testScheduler.runCurrent()
        assertEquals(SyncPairStep.SHOW_QR, vm.uiState.value.step)
        assertNotNull(vm.uiState.value.qrMatrix)
        assertEquals(120, vm.uiState.value.remainingSeconds)

        vm.onCleared()
    }

    @Test
    fun scanQrMode_promptsPasswordVerifiesMacShowsMergeReplacePromptAndJoins() = runTest(testDispatcher) {
        val storage = InMemorySyncStorage()
        SyncVaultKeys.derive(vaultId, vaultKey).use { keys ->
            val pointer = SyncVaultPointer(vaultId = vaultId, mac = keys.computeVaultPointerMac())
            storage.put(SyncStoragePaths.VAULT_POINTER_PATH, pointer.toCanonicalBytes())
        }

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
        val keyManagerB = SyncKeyManager(
            WrappedKeyFile(
                file = lazyOf(File(tempFolder.root, "join.key")),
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
        val engine = SyncEngine(
            keyManager = keyManagerB,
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
            deviceDisplayNameProvider = { "Device B" },
            clock = clock,
            ioDispatcher = testDispatcher
        )

        val vm = SyncPairDeviceViewModel(
            initialMode = SyncPairMode.SCAN_QR,
            keyManager = keyManagerB,
            storageFactory = { storage },
            syncEngine = engine,
            syncScheduler = null,
            hasExistingUserData = { true }
        )

        // Scan QR with omitted password -> moves to ENTER_PASSWORD.
        val qrUri = SyncPairingPayload(
            vaultId = vaultId,
            vaultKey = vaultKey,
            baseUrl = "https://files.example.com/dav/morsel/",
            username = "abraham",
            passwordOrToken = null
        ).use { it.encodeUri() }
        vm.onQrCodeScanned(qrUri)
        assertEquals(SyncPairStep.ENTER_PASSWORD, vm.uiState.value.step)
        assertEquals("files.example.com", vm.uiState.value.scannedHost)

        // Enter per-device app password -> verifies pointer MAC -> moves to CONFIRM_JOIN with Merge default.
        vm.onPasswordInputChanged("device-b-app-password")
        vm.onSubmitPassword()
        advanceUntilIdle()
        assertEquals(SyncPairStep.CONFIRM_JOIN, vm.uiState.value.step)
        assertEquals("550e8400", vm.uiState.value.scannedVaultIdPrefix)
        assertTrue(vm.uiState.value.hasExistingLocalData)
        assertEquals(SyncJoinMode.MERGE, vm.uiState.value.selectedJoinMode)

        // Confirm join -> joins vault and enables sync!
        vm.onConfirmJoin()
        advanceUntilIdle()
        assertEquals(SyncPairStep.JOINED, vm.uiState.value.step)
        assertTrue(prefs.preferences.value.enabled)
        assertTrue(keyManagerB.hasBundle())
        assertEquals("", vm.uiState.value.passwordInput)
    }
}
