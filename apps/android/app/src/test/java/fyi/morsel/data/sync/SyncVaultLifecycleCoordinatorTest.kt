package fyi.morsel.data.sync

import fyi.morsel.data.EntrySlot
import fyi.morsel.data.FakeEntryDao
import fyi.morsel.data.FakePlannedEntryDao
import fyi.morsel.data.FakeSavedPlaceDao
import fyi.morsel.data.ItemType
import fyi.morsel.data.RecordingTransactionRunner
import fyi.morsel.data.balance.FakeMealBalanceDao
import fyi.morsel.data.crypto.InMemoryKeyEncryptionKeys
import fyi.morsel.data.crypto.WrappedKeyFile
import fyi.morsel.data.db.EntryEntity
import fyi.morsel.data.db.ItemEntity
import fyi.morsel.data.db.ItemPhotoEntity
import fyi.morsel.data.goals.FakeGoalDao
import java.io.File
import java.nio.file.Files
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class SyncVaultLifecycleCoordinatorTest {
    private lateinit var tempDir: File

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("morsel-sync-lifecycle-test").toFile()
    }

    @After
    fun tearDown() {
        tempDir.deleteRecursively()
    }

    private fun testCredentials(url: String = "https://dav.example.com/morsel/"): SyncWebDavCredentials =
        SyncWebDavCredentials.fromStrings(
            baseUrl = url,
            username = "abraham",
            passwordOrToken = "app-token-123"
        )

    private inner class CoordinatorHarness(
        val name: String,
        val storage: SyncStorage,
        val storageByUrl: Map<String, SyncStorage> = emptyMap(),
        initialWallMs: Long = 1_750_000_000_000L
    ) {
        var nowMs: Long = initialWallMs
        val clock: Clock = object : Clock() {
            override fun getZone() = ZoneOffset.UTC
            override fun withZone(zone: java.time.ZoneId?) = this
            override fun instant(): Instant = Instant.ofEpochMilli(nowMs)
        }

        val keyManager = SyncKeyManager(
            WrappedKeyFile(
                file = lazyOf(File(tempDir, "$name-morsel_sync.key")),
                keks = InMemoryKeyEncryptionKeys(),
                domain = "sync-state"
            )
        )
        val prefsStore = InMemorySyncPreferencesStore()
        val entryDao = FakeEntryDao()
        val savedPlaceDao = FakeSavedPlaceDao()
        val plannedEntryDao = FakePlannedEntryDao()
        val goalDao = FakeGoalDao()
        val mealBalanceDao = FakeMealBalanceDao()
        val syncRecordDao = FakeSyncRecordDao()
        val syncBucketStateDao = FakeSyncBucketStateDao()
        val syncOwnSegmentDao = FakeSyncOwnSegmentDao()
        val syncLocalStateDao = FakeSyncLocalStateDao()
        val syncPeerDao = FakeSyncPeerDao()
        val syncBlobQueueDao = FakeSyncBlobQueueDao()
        val txRunner = RecordingTransactionRunner()
        val hlcClock = PersistentHlcClock(syncLocalStateDao, clock)
        val projector = SyncProjector(
            syncRecordDao = syncRecordDao,
            entryDao = entryDao,
            plannedEntryDao = plannedEntryDao,
            savedPlaceDao = savedPlaceDao,
            goalDao = goalDao,
            mealBalanceDao = mealBalanceDao
        )
        val seeder = SyncSeeder(
            syncRecordDao = syncRecordDao,
            syncBucketStateDao = syncBucketStateDao,
            syncBlobQueueDao = syncBlobQueueDao,
            hlcClock = hlcClock,
            projector = projector,
            entryDao = entryDao,
            savedPlaceDao = savedPlaceDao,
            plannedEntryDao = plannedEntryDao,
            goalDao = goalDao,
            mealBalanceDao = mealBalanceDao,
            isSyncEnabled = { prefsStore.preferences.value.enabled }
        )
        val publisher = SyncPublisher(
            syncRecordDao = syncRecordDao,
            syncBucketStateDao = syncBucketStateDao,
            syncOwnSegmentDao = syncOwnSegmentDao,
            syncLocalStateDao = syncLocalStateDao,
            syncPeerDao = syncPeerDao,
            transactionRunner = txRunner,
            clock = clock
        )
        val removedPhotos = ArrayList<String>()
        var projectedCallbacks = 0
        var disabledCallbacks = 0
        var lastStatus: SyncEngineStatus = SyncEngineStatus.Idle

        val puller = SyncPuller(
            syncRecordDao = syncRecordDao,
            syncBucketStateDao = syncBucketStateDao,
            syncPeerDao = syncPeerDao,
            syncBlobQueueDao = syncBlobQueueDao,
            hlcClock = hlcClock,
            projector = projector,
            transactionRunner = txRunner,
            clock = clock,
            onPhotoFilesRemoved = { removedPhotos += it }
        )

        val coordinator = SyncVaultLifecycleCoordinator(
            keyManager = keyManager,
            preferencesStore = prefsStore,
            seeder = seeder,
            puller = puller,
            publisher = publisher,
            projector = projector,
            syncRecordDao = syncRecordDao,
            syncBucketStateDao = syncBucketStateDao,
            syncOwnSegmentDao = syncOwnSegmentDao,
            syncLocalStateDao = syncLocalStateDao,
            syncPeerDao = syncPeerDao,
            syncBlobQueueDao = syncBlobQueueDao,
            entryDao = entryDao,
            savedPlaceDao = savedPlaceDao,
            plannedEntryDao = plannedEntryDao,
            goalDao = goalDao,
            mealBalanceDao = mealBalanceDao,
            transactionRunner = txRunner,
            storageFactory = { creds -> storageByUrl[creds.baseUrl] ?: storage },
            photoBlobIdResolver = { fileName, keys -> keys.computeBlobId(fileName.toByteArray()) },
            onPhotoFilesRemoved = { removedPhotos += it },
            onDataProjected = { projectedCallbacks += 1 },
            clock = clock,
            uuidGenerator = { UUID.randomUUID().toString() },
            vaultKeyGenerator = { SyncEngine.generateRandomVaultKey() },
            maxSupportedSchemaVersion = SyncDeviceManifest.CURRENT_SCHEMA_VERSION,
            onSyncDisabled = { disabledCallbacks += 1 },
            setStatus = { lastStatus = it }
        )
    }

    @Test
    fun parseSyncVaultPointerOrNull_returnsNullForMalformedBytes() {
        assertNull(parseSyncVaultPointerOrNull("not-json".toByteArray()))
        val vaultId = UUID.randomUUID().toString()
        val key = SyncEngine.generateRandomVaultKey()
        val pointer = SyncVaultKeys.derive(vaultId, key).use { keys ->
            SyncVaultPointer(vaultId = vaultId, mac = keys.computeVaultPointerMac())
        }
        assertEquals(pointer, parseSyncVaultPointerOrNull(pointer.toCanonicalBytes()))
    }

    @Test
    fun createVault_returnsVaultAlreadyExistsWhenPointerPresent() = runTest {
        val storage = InMemorySyncStorage()
        val harness = CoordinatorHarness("dev-a", storage)
        val first = harness.coordinator.createVault(testCredentials(), "Pixel A")
        assertTrue(first is CreateVaultResult.Created)
        assertTrue(harness.prefsStore.getPreferences().enabled)
        assertTrue(harness.lastStatus is SyncEngineStatus.Synced)

        val secondHarness = CoordinatorHarness("dev-b", storage)
        val second = secondHarness.coordinator.createVault(testCredentials(), "Pixel B")
        assertTrue(second is CreateVaultResult.VaultAlreadyExists)
        assertEquals(
            (first as CreateVaultResult.Created).vaultId,
            (second as CreateVaultResult.VaultAlreadyExists).existingPointer?.vaultId
        )
    }

    @Test
    fun joinVault_handlesCancelNotFoundInvalidKeyAndReplace() = runTest {
        val storage = InMemorySyncStorage()
        val alice = CoordinatorHarness("alice", storage)
        val bob = CoordinatorHarness("bob", storage)

        assertEquals(
            JoinVaultResult.Cancelled,
            bob.coordinator.joinVault(
                credentials = testCredentials(),
                vaultKey = SyncEngine.generateRandomVaultKey(),
                mode = SyncJoinMode.CANCEL,
                displayName = "Bob",
                keepExistingSyncRecords = false
            )
        )
        assertEquals(
            JoinVaultResult.VaultNotFound,
            bob.coordinator.joinVault(
                credentials = testCredentials(),
                vaultKey = SyncEngine.generateRandomVaultKey(),
                mode = SyncJoinMode.REPLACE,
                displayName = "Bob",
                keepExistingSyncRecords = false
            )
        )

        val aliceEntryId = alice.entryDao.insertEntry(
            EntryEntity(
                uuid = "550e8400-e29b-41d4-a716-446655440010",
                slot = EntrySlot.LUNCH.name,
                consumedAt = 1_750_000_000_000L,
                localDate = "2026-11-28",
                createdAt = 1_750_000_000_000L,
                updatedAt = 1_750_000_000_000L
            )
        )
        alice.entryDao.insertItem(
            ItemEntity(
                uuid = "550e8400-e29b-41d4-a716-446655440011",
                entryId = aliceEntryId,
                type = ItemType.FOOD.name,
                description = "Alice Soup",
                position = 0,
                createdAt = 1_750_000_000_000L,
                updatedAt = 1_750_000_000_000L
            )
        )
        assertTrue(alice.coordinator.createVault(testCredentials(), "Alice") is CreateVaultResult.Created)
        val vaultKey = alice.keyManager.withBundle { it.vaultKeyCopy() }!!

        assertEquals(
            JoinVaultResult.InvalidVaultKey,
            bob.coordinator.joinVault(
                credentials = testCredentials(),
                vaultKey = SyncEngine.generateRandomVaultKey(),
                mode = SyncJoinMode.REPLACE,
                displayName = "Bob",
                keepExistingSyncRecords = false
            )
        )

        val bobEntryId = bob.entryDao.insertEntry(
            EntryEntity(
                uuid = "550e8400-e29b-41d4-a716-446655440020",
                slot = EntrySlot.DINNER.name,
                consumedAt = 1_750_000_000_000L,
                localDate = "2026-11-28",
                createdAt = 1_750_000_000_000L,
                updatedAt = 1_750_000_000_000L
            )
        )
        val bobItemId = bob.entryDao.insertItem(
            ItemEntity(
                uuid = "550e8400-e29b-41d4-a716-446655440021",
                entryId = bobEntryId,
                type = ItemType.FOOD.name,
                description = "Bob Local",
                position = 0,
                createdAt = 1_750_000_000_000L,
                updatedAt = 1_750_000_000_000L
            )
        )
        bob.entryDao.insertPhotos(
            listOf(
                ItemPhotoEntity(
                    uuid = "550e8400-e29b-41d4-a716-446655440022",
                    itemId = bobItemId,
                    fileName = "bob_old.jpg",
                    position = 0,
                    createdAt = 1_750_000_000_000L
                )
            )
        )

        val joined = bob.coordinator.joinVault(
            credentials = testCredentials(),
            vaultKey = vaultKey,
            mode = SyncJoinMode.REPLACE,
            displayName = "Bob",
            keepExistingSyncRecords = false
        )
        assertTrue(joined is JoinVaultResult.Joined)
        assertEquals(listOf("bob_old.jpg"), bob.removedPhotos)
        assertNull(bob.entryDao.getEntryWithItemsAndPhotosByUuid("550e8400-e29b-41d4-a716-446655440020"))
        assertNotNull(bob.entryDao.getEntryWithItemsAndPhotosByUuid("550e8400-e29b-41d4-a716-446655440010"))
    }

    @Test
    fun updateWebDavCredentials_rejectsVaultMismatchAndUpdatesMatchingEndpoint() = runTest {
        val primaryUrl = "https://dav-primary.example.com/morsel/"
        val otherVaultUrl = "https://dav-other.example.com/morsel/"
        val mirrorUrl = "https://dav-mirror.example.com/morsel/"

        val primaryStorage = InMemorySyncStorage()
        val otherVaultStorage = InMemorySyncStorage()
        val mirrorStorage = InMemorySyncStorage()

        val other = CoordinatorHarness("other", otherVaultStorage)
        assertTrue(other.coordinator.createVault(testCredentials(otherVaultUrl), "Other") is CreateVaultResult.Created)

        val harness = CoordinatorHarness(
            name = "primary",
            storage = primaryStorage,
            storageByUrl = mapOf(
                primaryUrl to primaryStorage,
                otherVaultUrl to otherVaultStorage,
                mirrorUrl to mirrorStorage
            )
        )
        assertTrue(
            harness.coordinator.updateWebDavCredentials(testCredentials(mirrorUrl)) is UpdateCredentialsResult.Failed
        )

        val created = harness.coordinator.createVault(testCredentials(primaryUrl), "Primary")
        assertTrue(created is CreateVaultResult.Created)
        assertEquals(
            UpdateCredentialsResult.VaultMismatch,
            harness.coordinator.updateWebDavCredentials(testCredentials(otherVaultUrl))
        )
        assertEquals(
            UpdateCredentialsResult.Updated,
            harness.coordinator.updateWebDavCredentials(testCredentials(mirrorUrl))
        )
        assertEquals(mirrorUrl, harness.keyManager.withBundle { it.webDav.baseUrl })
    }

    @Test
    fun rekeyVault_blocksOnPendingPhotosThenRotatesVaultAndClearsRecoveryBackup() = runTest {
        val storage = InMemorySyncStorage()
        val harness = CoordinatorHarness("rekey", storage)
        val entryId = harness.entryDao.insertEntry(
            EntryEntity(
                uuid = "550e8400-e29b-41d4-a716-446655440030",
                slot = EntrySlot.BREAKFAST.name,
                consumedAt = 1_750_000_000_000L,
                localDate = "2026-11-28",
                createdAt = 1_750_000_000_000L,
                updatedAt = 1_750_000_000_000L
            )
        )
        val itemId = harness.entryDao.insertItem(
            ItemEntity(
                uuid = "550e8400-e29b-41d4-a716-446655440031",
                entryId = entryId,
                type = ItemType.FOOD.name,
                description = "Oats",
                position = 0,
                createdAt = 1_750_000_000_000L,
                updatedAt = 1_750_000_000_000L
            )
        )
        val created = harness.coordinator.createVault(testCredentials(), "Rekey Device") as CreateVaultResult.Created
        harness.prefsStore.setRecoveryPhraseBackedUp(true)

        harness.entryDao.insertPhotos(
            listOf(
                ItemPhotoEntity(
                    uuid = "550e8400-e29b-41d4-a716-446655440032",
                    itemId = itemId,
                    fileName = null,
                    blobId = "a".repeat(64),
                    position = 0,
                    createdAt = 1_750_000_000_000L
                )
            )
        )
        val blocked = harness.coordinator.rekeyVault("Rekey Device") { _, _, _ -> }
        assertEquals(RekeyVaultResult.PendingPhotosRemaining(1), blocked)

        val photo = checkNotNull(harness.entryDao.getPhotoByUuid("550e8400-e29b-41d4-a716-446655440032"))
        harness.entryDao.updatePhoto(photo.copy(fileName = "oats.jpg"))

        var uploadedCount = 0
        val rekeyed = harness.coordinator.rekeyVault("Rekey Device") { _, _, photos ->
            uploadedCount = photos.size
        }
        assertTrue(rekeyed is RekeyVaultResult.Rekeyed)
        rekeyed as RekeyVaultResult.Rekeyed
        assertEquals(created.vaultId, rekeyed.oldVaultId)
        assertNotEquals(created.vaultId, rekeyed.newVaultId)
        assertEquals(1, uploadedCount)
        assertFalse(harness.prefsStore.getPreferences().recoveryPhraseBackedUp)
        assertNull(storage.head(SyncStoragePaths.vaultRoot(created.vaultId)))
    }

    @Test
    fun removeDeviceAndTurnOffAndDeleteRemoteSyncData_updatePeersAndClearSyncState() = runTest {
        val storage = InMemorySyncStorage()
        val harness = CoordinatorHarness("admin", storage)
        val created = harness.coordinator.createVault(testCredentials(), "Admin") as CreateVaultResult.Created
        val peerId = UUID.randomUUID().toString()

        var forcedPublishCalled = false
        val outcome = harness.coordinator.removeDevice(
            peerDeviceId = peerId,
            displayName = "Admin",
            executeCycle = { _, _, _, _, forcePublish ->
                forcedPublishCalled = forcePublish
                SyncCycleOutcome.Completed(
                    pullResult = SyncPullResult(),
                    publishResult = null,
                    syncedAtEpochMs = harness.nowMs
                )
            }
        )
        assertTrue(outcome is SyncCycleOutcome.Completed)
        assertTrue(forcedPublishCalled)
        assertEquals(listOf(peerId), harness.coordinator.getLocalRemovedDevices())

        harness.coordinator.deleteRemoteSyncData()
        assertNull(storage.get(SyncStoragePaths.VAULT_POINTER_PATH))
        assertNull(storage.head(SyncStoragePaths.vaultRoot(created.vaultId)))
        assertNull(harness.keyManager.read())
        assertFalse(harness.prefsStore.getPreferences().enabled)
        assertEquals(1, harness.disabledCallbacks)
        assertEquals(SyncEngineStatus.Idle, harness.lastStatus)
    }
}
