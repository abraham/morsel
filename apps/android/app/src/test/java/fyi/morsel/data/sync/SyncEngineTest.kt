package fyi.morsel.data.sync

import fyi.morsel.data.EntryRepository
import fyi.morsel.data.EntrySlot
import fyi.morsel.data.FakeEntryDao
import fyi.morsel.data.FakePlannedEntryDao
import fyi.morsel.data.FakeSavedPlaceDao
import fyi.morsel.data.ItemType
import fyi.morsel.data.NewItemInput
import fyi.morsel.data.PlannedEntryRepository
import fyi.morsel.data.Preparation
import fyi.morsel.data.RecordingTransactionRunner
import fyi.morsel.data.SavedPlaceRepository
import fyi.morsel.data.balance.FakeMealBalanceDao
import fyi.morsel.data.crypto.InMemoryKeyEncryptionKeys
import fyi.morsel.data.crypto.WrappedKeyFile
import fyi.morsel.data.db.ItemPhotoEntity
import fyi.morsel.data.goals.FakeGoalDao
import fyi.morsel.data.goals.GoalCategory
import fyi.morsel.data.goals.GoalInput
import fyi.morsel.data.goals.GoalOperator
import fyi.morsel.data.goals.GoalPeriod
import fyi.morsel.data.goals.GoalRepository
import fyi.morsel.data.goals.GoalTargetUnit
import java.io.File
import java.nio.file.Files
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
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

class SyncEngineTest {

    private lateinit var tempDir: File

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("morsel-sync-engine-test").toFile()
    }

    @After
    fun tearDown() {
        tempDir.deleteRecursively()
    }

    private fun testCredentials(): SyncWebDavCredentials = SyncWebDavCredentials.fromStrings(
        baseUrl = "https://dav.example.com/morsel/",
        username = "abraham",
        passwordOrToken = "app-token-123"
    )

    private inner class DeviceHarness(
        val name: String,
        val storage: SyncStorage,
        initialWallMs: Long = 1_750_000_000_000L,
        maxSupportedSchemaVersion: Int = SyncDeviceManifest.CURRENT_SCHEMA_VERSION,
        ioDispatcher: CoroutineDispatcher = Dispatchers.IO
    ) {
        var nowMs: Long = initialWallMs
        var storageReady: Boolean = true
        var deviceLocked: Boolean = false
        val clock: Clock = object : Clock() {
            override fun getZone() = ZoneOffset.UTC
            override fun withZone(zone: java.time.ZoneId?) = this
            override fun instant(): Instant = Instant.ofEpochMilli(nowMs)
        }

        val keyFile = WrappedKeyFile(
            file = lazyOf(File(tempDir, "$name-morsel_sync.key")),
            keks = InMemoryKeyEncryptionKeys(),
            domain = "sync-state"
        )
        val keyManager = SyncKeyManager(keyFile)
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
        val writer = SyncRecordWriter(
            syncRecordDao = syncRecordDao,
            syncBucketStateDao = syncBucketStateDao,
            hlcClock = hlcClock,
            isSyncEnabled = { prefsStore.preferences.value.enabled },
            selfDeviceIdProvider = { keyManager.withBundle { it.deviceId } }
        )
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
        val engine = SyncEngine(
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
            storageFactory = { storage },
            deviceDisplayNameProvider = { name },
            isStorageReady = { storageReady },
            isDeviceLocked = { deviceLocked },
            photoBlobIdResolver = { fileName, keys -> keys.computeBlobId(fileName.toByteArray()) },
            onPhotoFilesRemoved = { removedPhotos += it },
            clock = clock,
            maxSupportedSchemaVersion = maxSupportedSchemaVersion,
            ioDispatcher = ioDispatcher
        )

        val entryRepo = EntryRepository(
            entryDao = entryDao,
            transactionRunner = txRunner,
            clock = clock,
            plannedEntryDao = plannedEntryDao,
            syncRecordWriter = writer
        )
        val savedPlaceRepo = SavedPlaceRepository(
            savedPlaceDao = savedPlaceDao,
            transactionRunner = txRunner,
            clock = clock,
            syncRecordWriter = writer
        )
        val plannedRepo = PlannedEntryRepository(
            plannedEntryDao = plannedEntryDao,
            entryRepository = entryRepo,
            transactionRunner = txRunner,
            clock = clock,
            syncRecordWriter = writer
        )
        val goalRepo = GoalRepository(
            goalDao = goalDao,
            transactionRunner = txRunner,
            clock = clock,
            syncRecordWriter = writer
        )

        fun vaultKeyCopy(): ByteArray = keyManager.withBundle { it.vaultKeyCopy() }!!
    }

    @Test
    fun runSyncCycle_enforcesPreconditionsAndSerializesConcurrentCalls() = runTest {
        val baseStorage = InMemorySyncStorage()
        val inFlight = AtomicInteger(0)
        val maxConcurrent = AtomicInteger(0)
        val slowStorage = object : SyncStorage by baseStorage {
            override suspend fun get(relativePath: String): ByteArray? {
                val now = inFlight.incrementAndGet()
                maxConcurrent.accumulateAndGet(now, ::maxOf)
                delay(20)
                try {
                    return baseStorage.get(relativePath)
                } finally {
                    inFlight.decrementAndGet()
                }
            }
        }
        val dev = DeviceHarness("device-a", slowStorage)

        // Disabled -> Skipped(SYNC_DISABLED).
        assertEquals(SyncCycleOutcome.Skipped(SyncSkipReason.SYNC_DISABLED), dev.engine.runSyncCycle())

        // Create vault so sync is enabled.
        testCredentials().use { creds ->
            assertTrue(dev.engine.createVault(creds) is CreateVaultResult.Created)
        }

        // Storage not ready -> Skipped(STORAGE_NOT_READY).
        dev.storageReady = false
        assertEquals(SyncCycleOutcome.Skipped(SyncSkipReason.STORAGE_NOT_READY), dev.engine.runSyncCycle())
        dev.storageReady = true

        // Device locked -> Skipped(DEVICE_LOCKED).
        dev.deviceLocked = true
        assertEquals(SyncCycleOutcome.Skipped(SyncSkipReason.DEVICE_LOCKED), dev.engine.runSyncCycle())
        dev.deviceLocked = false

        // Two concurrent sync cycles serialize through cycleMutex (maxConcurrent == 1).
        val c1 = async { dev.engine.runSyncCycle() }
        val c2 = async { dev.engine.runSyncCycle() }
        assertTrue(c1.await() is SyncCycleOutcome.Completed)
        assertTrue(c2.await() is SyncCycleOutcome.Completed)
        assertEquals(1, maxConcurrent.get())
    }

    @Test
    fun runSyncCycle_repairsMissingPointerWhenVaultExistsAndDetectsClockSkew() = runTest {
        val storage = InMemorySyncStorage()
        val dev = DeviceHarness("device-a", storage, initialWallMs = 1_750_000_000_000L)

        testCredentials().use { creds ->
            assertTrue(dev.engine.createVault(creds) is CreateVaultResult.Created)
        }

        // Delete morsel-vault.json while vaults/<vaultId>/ still exists, and skew server Date by 10 minutes.
        val originalPointer = storage.rawBytes(SyncStoragePaths.VAULT_POINTER_PATH)!!
        storage.delete(SyncStoragePaths.VAULT_POINTER_PATH)
        assertNull(storage.get(SyncStoragePaths.VAULT_POINTER_PATH))
        storage.serverDateOverrideEpochMs = dev.nowMs + 10L * 60L * 1000L

        val outcome = dev.engine.runSyncCycle()
        assertTrue("Expected Completed, got $outcome", outcome is SyncCycleOutcome.Completed)
        val completed = outcome as SyncCycleOutcome.Completed
        assertTrue(completed.pointerRepaired)
        assertTrue(completed.checkDeviceClockWarning)
        // Pointer was rewritten with the exact identical MAC-authenticated JSON!
        assertEquals(
            originalPointer.toString(Charsets.UTF_8),
            storage.rawBytes(SyncStoragePaths.VAULT_POINTER_PATH)!!.toString(Charsets.UTF_8)
        )
    }

    @Test
    fun createVault_concurrentCreationResolvesToSingleWinningVaultEvenWithoutIfNoneMatch() = runTest {
        val sharedStorage = InMemorySyncStorage().apply {
            // Simulate a WebDAV server that ignores If-None-Match: *!
            honorIfNoneMatch = false
        }
        val devA = DeviceHarness("device-a", sharedStorage)
        val devB = DeviceHarness("device-b", sharedStorage)

        // Device A starts creating; right when A writes the pointer, Device B wins the pointer!
        var raced = false
        val racingStorageForA = object : SyncStorage by sharedStorage {
            override suspend fun put(relativePath: String, content: ByteArray, ifNoneMatch: Boolean): PutResult {
                val res = sharedStorage.put(relativePath, content, ifNoneMatch)
                if (!raced && relativePath == SyncStoragePaths.VAULT_POINTER_PATH) {
                    raced = true
                    // Device B overwrites the pointer right after A wrote it (simulating race where B lands last).
                    sharedStorage.delete(SyncStoragePaths.VAULT_POINTER_PATH)
                    testCredentials().use { credsB ->
                        val bRes = devB.engine.createVault(credsB)
                        assertTrue("Expected B to create vault, got $bRes", bRes is CreateVaultResult.Created)
                    }
                }
                return res
            }
        }
        val devARacing = DeviceHarness("device-a-racing", racingStorageForA)

        testCredentials().use { credsA ->
            val aRes = devARacing.engine.createVault(credsA)
            assertTrue("Expected ConcurrentCreationLost, got $aRes", aRes is CreateVaultResult.ConcurrentCreationLost)
        }

        // Device A cleaned up its provisional vault, did NOT write morsel_sync.key, and did NOT enable sync.
        assertFalse(devARacing.keyManager.hasBundle())
        assertFalse(devARacing.prefsStore.preferences.value.enabled)
        assertTrue(devARacing.syncRecordDao.getAllRecords().isEmpty())

        // Only Device B's vault folder remains on the server!
        val remoteVaults = sharedStorage.list("vaults")
        assertEquals(1, remoteVaults.size)
        val bVaultId = devB.keyManager.withBundle { it.vaultId }!!
        assertEquals(bVaultId, remoteVaults.single().name)

        // Calling createVault again on a folder with an existing pointer returns VaultAlreadyExists.
        testCredentials().use { creds ->
            assertTrue(devA.engine.createVault(creds) is CreateVaultResult.VaultAlreadyExists)
        }
    }

    @Test
    fun joinVault_mergeDeduplicatesPlaceKeyCombinesSameSlotAndConverges() = runTest {
        val storage = InMemorySyncStorage()
        val devA = DeviceHarness("device-a", storage, initialWallMs = 1_750_000_000_000L)
        val devB = DeviceHarness("device-b", storage, initialWallMs = 1_750_000_010_000L)
        val sharedDate = LocalDate.of(2026, 7, 10)

        // Pre-populate Device A locally BEFORE creating vault.
        devA.savedPlaceRepo.savePlace(label = "Tartine Bakery", latitude = 37.7614, longitude = -122.4241)
        devA.entryRepo.createEntry(
            slot = EntrySlot.LUNCH,
            consumedAt = sharedDate.atTime(12, 0).toInstant(ZoneOffset.UTC),
            items = listOf(NewItemInput(type = ItemType.FOOD, description = "Soup from A"))
        )
        devA.goalRepo.createGoal(
            GoalInput(
                title = "Goal from A",
                category = GoalCategory.PREPARATION,
                operator = GoalOperator.AT_LEAST,
                targetCount = 4,
                targetUnit = GoalTargetUnit.ENTRIES,
                period = GoalPeriod.WEEKLY,
                preparations = setOf(Preparation.HOMEMADE),
                startDate = sharedDate
            )
        )

        testCredentials().use { creds ->
            assertTrue(devA.engine.createVault(creds) is CreateVaultResult.Created)
        }
        val vaultKey = devA.vaultKeyCopy()
        val aPlaceUuid = devA.savedPlaceDao.getAllSavedPlaces().single().uuid

        // Pre-populate Device B locally with a matching PlaceKey saved place (different UUID!) + same-slot Lunch + local Goal.
        devB.savedPlaceRepo.savePlace(label = "  tartine bakery ", latitude = 37.7614, longitude = -122.4241)
        devB.entryRepo.createEntry(
            slot = EntrySlot.LUNCH,
            consumedAt = sharedDate.atTime(12, 5).toInstant(ZoneOffset.UTC),
            items = listOf(NewItemInput(type = ItemType.FOOD, description = "Salad from B"))
        )
        devB.goalRepo.createGoal(
            GoalInput(
                title = "Goal from B",
                category = GoalCategory.PREPARATION,
                operator = GoalOperator.AT_LEAST,
                targetCount = 2,
                targetUnit = GoalTargetUnit.ENTRIES,
                period = GoalPeriod.WEEKLY,
                preparations = setOf(Preparation.HOMEMADE),
                startDate = sharedDate
            )
        )

        // Wrong key fails closed without modifying B!
        val wrongKey = ByteArray(32) { 0x55 }
        testCredentials().use { creds ->
            assertEquals(JoinVaultResult.InvalidVaultKey, devB.engine.joinVault(creds, wrongKey, SyncJoinMode.MERGE))
            assertEquals(JoinVaultResult.Cancelled, devB.engine.joinVault(creds, vaultKey, SyncJoinMode.CANCEL))
        }
        assertFalse(devB.keyManager.hasBundle())
        assertEquals(1, devB.goalDao.getAllGoals().size)

        // Merge join succeeds!
        testCredentials().use { creds ->
            val joined = devB.engine.joinVault(creds, vaultKey, SyncJoinMode.MERGE)
            assertTrue("Expected Joined, got $joined", joined is JoinVaultResult.Joined)
        }

        // B adopted A's saved place UUID (zero duplicates!), combined both Lunch items, and has both Goals!
        val bPlaces = devB.savedPlaceDao.getAllSavedPlaces()
        assertEquals(1, bPlaces.size)
        assertEquals(aPlaceUuid, bPlaces.single().uuid)
        val bLunchItems = devB.entryDao.getAllEntriesWithItemsAndPhotos().single().items.map { it.item.description }
        assertEquals(setOf("Soup from A", "Salad from B"), bLunchItems.toSet())
        assertEquals(setOf("Goal from A", "Goal from B"), devB.goalDao.getAllGoals().map { it.title }.toSet())

        // Device A syncs and converges with B!
        assertTrue(devA.engine.runSyncCycle() is SyncCycleOutcome.Completed)
        val aLunchItems = devA.entryDao.getAllEntriesWithItemsAndPhotos().single().items.map { it.item.description }
        assertEquals(bLunchItems, aLunchItems)
        assertEquals(1, devA.savedPlaceDao.getAllSavedPlaces().size)
        assertEquals(2, devA.goalDao.getAllGoals().size)
    }

    @Test
    fun joinVault_replaceDeletesLocalDataAndOldPhotosAndProjectsVaultOnly() = runTest {
        val storage = InMemorySyncStorage()
        val devA = DeviceHarness("device-a", storage)
        val devB = DeviceHarness("device-b", storage)

        devA.savedPlaceRepo.savePlace(label = "Vault Place")
        testCredentials().use { creds ->
            assertTrue(devA.engine.createVault(creds) is CreateVaultResult.Created)
        }
        val vaultKey = devA.vaultKeyCopy()

        // Device B has pre-existing local data + local photo file.
        devB.savedPlaceRepo.savePlace(label = "Local Only Place")
        val localEntryId = devB.entryRepo.createEntry(
            slot = EntrySlot.DINNER,
            consumedAt = Instant.ofEpochMilli(devB.nowMs),
            items = listOf(NewItemInput(type = ItemType.FOOD, description = "Local Dinner"))
        )
        val localItemId = devB.entryDao.getEntryWithItemsAndPhotos(localEntryId)!!.items.single().item.id
        devB.entryDao.insertPhotos(
            listOf(
                ItemPhotoEntity(
                    uuid = "cccccccc-cccc-4ccc-8ccc-ccccccccccc1",
                    itemId = localItemId,
                    fileName = "old_local_photo.enc",
                    position = 0,
                    createdAt = devB.nowMs
                )
            )
        )

        testCredentials().use { creds ->
            val joined = devB.engine.joinVault(creds, vaultKey, SyncJoinMode.REPLACE)
            assertTrue(joined is JoinVaultResult.Joined)
        }

        // Old local photo file deletion callback was invoked, local data wiped, only Vault Place exists!
        assertEquals(listOf("old_local_photo.enc"), devB.removedPhotos)
        assertTrue(devB.entryDao.getAllEntriesWithItemsAndPhotos().isEmpty())
        assertEquals(listOf("Vault Place"), devB.savedPlaceDao.getAllSavedPlaces().map { it.label })
    }

    @Test
    fun runSyncCycle_enforcesMinWriterSchemaVersionReadOnlyGate() = runTest {
        val storage = InMemorySyncStorage()
        val devA = DeviceHarness("device-a", storage)
        val devB = DeviceHarness("device-b", storage)

        testCredentials().use { creds ->
            assertTrue(devA.engine.createVault(creds) is CreateVaultResult.Created)
            assertTrue(
                devB.engine.joinVault(creds, devA.vaultKeyCopy(), SyncJoinMode.REPLACE) is JoinVaultResult.Joined
            )
        }

        // Overwrite A's manifest with minWriterSchemaVersion = 2.
        val (pathA, futureCipher) = devA.keyManager.withBundle { bundle ->
            bundle.deriveVaultKeys().use { keys ->
                val hashA = keys.computeDeviceHash(bundle.deviceId)
                val path = SyncStoragePaths.deviceManifestPath(bundle.vaultId, hashA)
                val futureManifest = SyncDeviceManifest(
                    schemaVersion = 2,
                    minWriterSchemaVersion = 2,
                    deviceId = bundle.deviceId,
                    displayName = "Newer Morsel",
                    manifestSeq = 10L,
                    publishedAtMs = devA.nowMs
                )
                val (cipher, _) = MsyncContainerCodec.encryptBytes(
                    keys = keys,
                    fileType = SyncFileType.MANIFEST,
                    relativePath = SyncStoragePaths.vaultRelativeManifestPath(hashA),
                    plaintext = SyncWireCompression.gzip(futureManifest.toCanonicalBytes())
                )
                path to cipher
            }
        }!!
        storage.put(pathA, futureCipher)

        // Device B creates a local edit, then syncs -> enters readOnlyMode and makes ZERO PUTs!
        devB.savedPlaceRepo.savePlace(label = "Local Pending Edit")
        storage.clearRecordedOperations()

        val outcome = devB.engine.runSyncCycle() as SyncCycleOutcome.Completed
        assertTrue(outcome.readOnlyMode)
        assertNull(outcome.publishResult)
        assertEquals(0, storage.operationCount(InMemorySyncStorage.Operation.PUT))
    }

    @Test
    fun removeDevice_pausesReturningRemovedDeviceAndBlocksPublish() = runTest {
        val storage = InMemorySyncStorage()
        val devA = DeviceHarness("device-a", storage)
        val devB = DeviceHarness("device-b", storage)

        testCredentials().use { creds ->
            assertTrue(devA.engine.createVault(creds) is CreateVaultResult.Created)
            assertTrue(
                devB.engine.joinVault(creds, devA.vaultKeyCopy(), SyncJoinMode.REPLACE) is JoinVaultResult.Joined
            )
        }
        val deviceBId = devB.keyManager.withBundle { it.deviceId }!!

        // Device A removes Device B.
        val removeOutcome = devA.engine.removeDevice(deviceBId)
        assertTrue(removeOutcome is SyncCycleOutcome.Completed)

        // Device B makes an edit and tries to sync -> paused with DEVICE_REMOVED and does NOT publish!
        devB.savedPlaceRepo.savePlace(label = "Should Not Publish")
        storage.clearRecordedOperations()

        val bOutcome = devB.engine.runSyncCycle()
        assertTrue("Expected Paused, got $bOutcome", bOutcome is SyncCycleOutcome.Paused)
        assertEquals(SyncPauseReason.DEVICE_REMOVED, (bOutcome as SyncCycleOutcome.Paused).reason)
        assertEquals(0, storage.operationCount(InMemorySyncStorage.Operation.PUT))
    }

    @Test
    fun rekeyVault_blocksWithPendingPhotosThenSwitchesVaultPausesStaleDeviceAndMergesRePair() = runTest {
        val storage = InMemorySyncStorage()
        val devA = DeviceHarness("device-a", storage, initialWallMs = 1_750_000_000_000L)
        val devB = DeviceHarness("device-b", storage, initialWallMs = 1_750_000_005_000L)

        devA.savedPlaceRepo.savePlace(label = "Before Rekey")
        testCredentials().use { creds ->
            assertTrue(devA.engine.createVault(creds) is CreateVaultResult.Created)
            assertTrue(
                devB.engine.joinVault(creds, devA.vaultKeyCopy(), SyncJoinMode.REPLACE) is JoinVaultResult.Joined
            )
        }
        devA.prefsStore.setRecoveryPhraseBackedUp(true)

        // Plant a pending photo (fileName = null) on A -> rekey MUST refuse until downloaded!
        val entryId = devA.entryRepo.createEntry(
            slot = EntrySlot.BREAKFAST,
            consumedAt = Instant.ofEpochMilli(devA.nowMs),
            items = listOf(NewItemInput(type = ItemType.FOOD, description = "Toast"))
        )
        val itemId = devA.entryDao.getEntryWithItemsAndPhotos(entryId)!!.items.single().item.id
        val photoUuid = "cccccccc-cccc-4ccc-8ccc-ccccccccccc9"
        val pendingPhoto = ItemPhotoEntity(
            uuid = photoUuid,
            itemId = itemId,
            fileName = null,
            blobId = "a".repeat(64),
            position = 0,
            createdAt = devA.nowMs
        )
        devA.entryDao.insertPhotos(listOf(pendingPhoto))
        assertEquals(RekeyVaultResult.PendingPhotosRemaining(1), devA.engine.rekeyVault())

        // Mark photo downloaded locally -> rekey succeeds!
        val persistedPhoto = devA.entryDao.getPhotoByUuid(photoUuid)!!
        devA.entryDao.updatePhoto(persistedPhoto.copy(fileName = "toast.enc"))
        val oldVaultId = devA.keyManager.withBundle { it.vaultId }!!
        var uploadedPhotoCount = 0
        val rekeyed = devA.engine.rekeyVault(
            uploadLocalPhotos = { _, _, photos -> uploadedPhotoCount = photos.size }
        )
        assertTrue("Expected Rekeyed, got $rekeyed", rekeyed is RekeyVaultResult.Rekeyed)
        val newVaultId = (rekeyed as RekeyVaultResult.Rekeyed).newVaultId
        assertNotEquals(oldVaultId, newVaultId)
        assertEquals(1, uploadedPhotoCount)
        assertFalse(devA.prefsStore.preferences.value.recoveryPhraseBackedUp)
        // Old vault folder was deleted remotely.
        assertTrue(storage.list(SyncStoragePaths.vaultRoot(oldVaultId)).isEmpty())

        // Device B makes an offline edit, then tries to sync against old key -> pauses with VAULT_REKEYED!
        devB.nowMs += 20_000L
        devB.savedPlaceRepo.savePlace(label = "Offline Edit On B")
        val staleOutcome = devB.engine.runSyncCycle()
        assertTrue(staleOutcome is SyncCycleOutcome.Paused)
        assertEquals(SyncPauseReason.VAULT_REKEYED, (staleOutcome as SyncCycleOutcome.Paused).reason)

        // Device B re-pairs with new vaultKey using MERGE + keepExistingSyncRecords = true!
        val newKey = devA.vaultKeyCopy()
        testCredentials().use { creds ->
            val repair = devB.engine.joinVault(
                credentials = creds,
                vaultKey = newKey,
                mode = SyncJoinMode.MERGE,
                keepExistingSyncRecords = true
            )
            assertTrue("Expected Joined, got $repair", repair is JoinVaultResult.Joined)
        }
        assertTrue(devA.engine.runSyncCycle() is SyncCycleOutcome.Completed)
        assertEquals(
            setOf("Before Rekey", "Offline Edit On B"),
            devA.savedPlaceDao.getAllSavedPlaces().map { it.label }.toSet()
        )
        assertEquals(
            setOf("Before Rekey", "Offline Edit On B"),
            devB.savedPlaceDao.getAllSavedPlaces().map { it.label }.toSet()
        )
    }

    @Test
    fun turnOffSyncAndDeleteRemoteSyncData_keepLocalUserDataIntact() = runTest {
        val storage = InMemorySyncStorage()
        val devA = DeviceHarness("device-a", storage)
        val devB = DeviceHarness("device-b", storage)

        devA.savedPlaceRepo.savePlace(label = "Keep Me")
        testCredentials().use { creds ->
            assertTrue(devA.engine.createVault(creds) is CreateVaultResult.Created)
            assertTrue(
                devB.engine.joinVault(creds, devA.vaultKeyCopy(), SyncJoinMode.REPLACE) is JoinVaultResult.Joined
            )
        }
        val bDeviceId = devB.keyManager.withBundle { it.deviceId }!!

        // Device B turns off sync -> publishes LEFT manifest, clears local sync state, keeps local place!
        devB.engine.turnOffSync()
        assertFalse(devB.keyManager.hasBundle())
        assertFalse(devB.prefsStore.preferences.value.enabled)
        assertTrue(devB.syncRecordDao.getAllRecords().isEmpty())
        assertEquals(listOf("Keep Me"), devB.savedPlaceDao.getAllSavedPlaces().map { it.label })

        // Device A sees B's LEFT status on next sync.
        assertTrue(devA.engine.runSyncCycle() is SyncCycleOutcome.Completed)
        assertEquals(SyncPeerStatuses.LEFT, devA.syncPeerDao.getPeer(bDeviceId)?.status)

        // Device A deletes remote sync data -> remote storage empty, local place still intact!
        devA.engine.deleteRemoteSyncData()
        assertFalse(devA.keyManager.hasBundle())
        assertFalse(devA.prefsStore.preferences.value.enabled)
        assertTrue(storage.snapshotFilePaths().isEmpty())
        assertEquals(listOf("Keep Me"), devA.savedPlaceDao.getAllSavedPlaces().map { it.label })
    }

    @Test
    fun runSyncCycle_catchesUnexpectedRuntimeExceptionAndSetsErrorStatus() = runTest {
        val storage = InMemorySyncStorage()
        var failList = false
        val flakyStorage = object : SyncStorage by storage {
            override suspend fun list(relativeCollection: String): List<RemoteObjectMeta> {
                if (failList) throw UnsupportedOperationException("Android DOM parser failure")
                return storage.list(relativeCollection)
            }
        }
        val devA = DeviceHarness("devA", flakyStorage)
        testCredentials().use { creds ->
            assertTrue(devA.engine.createVault(creds) is CreateVaultResult.Created)
        }

        failList = true
        val outcome = devA.engine.runSyncCycle()
        assertTrue("Expected Failed outcome, got $outcome", outcome is SyncCycleOutcome.Failed)
        val failed = outcome as SyncCycleOutcome.Failed
        assertNull(failed.errorKind)
        assertTrue(failed.message.contains("Android DOM parser failure"))
        assertTrue(devA.engine.status.value is SyncEngineStatus.Error)
    }

    @Test
    fun lifecycleOperations_executeOffCallerThreadOnIoDispatcher() = runTest {
        val callerThread = Thread.currentThread().name
        val observedThreads = mutableListOf<String>()
        val ioExecutor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "sync-engine-io-test")
        }
        val ioDispatcher = ioExecutor.asCoroutineDispatcher()
        try {
            val storage = InMemorySyncStorage()
            val recordingStorage = object : SyncStorage by storage {
                override suspend fun probe(): SyncProbeResult {
                    observedThreads += Thread.currentThread().name
                    return storage.probe()
                }
            }
            val dev = DeviceHarness("io-check", recordingStorage, ioDispatcher = ioDispatcher)
            testCredentials().use { creds ->
                assertTrue(dev.engine.createVault(creds) is CreateVaultResult.Created)
                assertEquals(UpdateCredentialsResult.Updated, dev.engine.updateWebDavCredentials(creds))
            }
            dev.engine.turnOffSync()
            assertTrue("Expected storage/key operations to execute on ioDispatcher", observedThreads.isNotEmpty())
            assertTrue(
                "Expected all operations on sync-engine-io-test (caller=$callerThread, observed=$observedThreads)",
                observedThreads.all { it == "sync-engine-io-test" && it != callerThread }
            )
        } finally {
            ioDispatcher.close()
            ioExecutor.shutdownNow()
        }
    }
}
