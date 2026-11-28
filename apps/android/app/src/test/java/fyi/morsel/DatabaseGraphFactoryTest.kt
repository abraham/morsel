package fyi.morsel

import fyi.morsel.data.EntrySlot
import fyi.morsel.data.FakeEntryDao
import fyi.morsel.data.FakePlannedEntryDao
import fyi.morsel.data.FakeSavedPlaceDao
import fyi.morsel.data.RecordingTransactionRunner
import fyi.morsel.data.autocomplete.InMemoryAutocompletePreferencesStore
import fyi.morsel.data.balance.FakeMealBalanceDao
import fyi.morsel.data.crypto.InMemoryKeyEncryptionKeys
import fyi.morsel.data.crypto.WrappedKeyFile
import fyi.morsel.data.db.EntryEntity
import fyi.morsel.data.goals.FakeGoalDao
import fyi.morsel.data.parser.FoodCatalogRegistry
import fyi.morsel.data.photo.PhotoProcessor
import fyi.morsel.data.photo.PhotoStore
import fyi.morsel.data.photo.ProcessedPhoto
import fyi.morsel.data.photo.TinkStreamingPhotoCipher
import fyi.morsel.data.photo.WrappedPhotoKeysetSource
import fyi.morsel.data.sync.CreateVaultResult
import fyi.morsel.data.sync.FakeSyncBlobQueueDao
import fyi.morsel.data.sync.FakeSyncBucketStateDao
import fyi.morsel.data.sync.FakeSyncLocalStateDao
import fyi.morsel.data.sync.FakeSyncOwnSegmentDao
import fyi.morsel.data.sync.FakeSyncPeerDao
import fyi.morsel.data.sync.FakeSyncRecordDao
import fyi.morsel.data.sync.InMemorySyncPreferencesStore
import fyi.morsel.data.sync.InMemorySyncStorage
import fyi.morsel.data.sync.SyncCycleOutcome
import fyi.morsel.data.sync.SyncKeyManager
import fyi.morsel.data.sync.SyncSkipReason
import fyi.morsel.data.sync.SyncWebDavCredentials
import java.io.File
import java.io.InputStream
import java.nio.file.Files
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class DatabaseGraphFactoryTest {
    private lateinit var tempDir: File

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("morsel-db-graph-test").toFile()
    }

    @After
    fun tearDown() {
        tempDir.deleteRecursively()
    }

    @Test
    fun createSyncGraph_wiresMutationCallbacksStorageGatesAndTurnOffCancellation() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val clock = Clock.fixed(Instant.ofEpochMilli(1_750_000_000_000L), ZoneOffset.UTC)
        val photoCipher = TinkStreamingPhotoCipher(
            WrappedPhotoKeysetSource(
                WrappedKeyFile(
                    file = lazyOf(File(tempDir, WrappedPhotoKeysetSource.KEYSET_FILE_NAME)),
                    domain = WrappedPhotoKeysetSource.KEY_DOMAIN,
                    keks = InMemoryKeyEncryptionKeys()
                ),
                hasEncryptedPhotos = { false }
            )
        )
        val photoStore = PhotoStore(
            photosDirectory = lazyOf(File(tempDir, PhotoStore.PHOTOS_DIR_NAME)),
            photoCipher = photoCipher,
            photoProcessor = object : PhotoProcessor {
                override fun process(openStream: () -> InputStream?, extraRotationDegrees: Int): ProcessedPhoto {
                    val bytes = openStream()?.use { it.readBytes() } ?: ByteArray(0)
                    return ProcessedPhoto(fullJpeg = bytes, thumbnailJpeg = bytes)
                }
            },
            ioDispatcher = dispatcher,
            clock = clock
        )
        val keyManager = SyncKeyManager(
            WrappedKeyFile(
                file = lazyOf(File(tempDir, "morsel_sync.key")),
                keks = InMemoryKeyEncryptionKeys(),
                domain = "sync-state"
            )
        )
        val prefsStore = InMemorySyncPreferencesStore()
        val remoteStorage = InMemorySyncStorage(clock)

        var storageReady = false
        var deviceLocked = false
        var localMutationCount = 0
        var syncDisabledCount = 0
        var rescheduleCount = 0
        val loggedWarnings = mutableListOf<String>()

        val factory = DatabaseGraphFactory(
            databaseFactory = { error("Not used in createSyncGraph unit test") },
            applicationScope = backgroundScope,
            clock = clock,
            photoStoreProvider = { photoStore },
            foodCatalogRegistryProvider = { FoodCatalogRegistry() },
            autocompletePreferencesStoreProvider = { InMemoryAutocompletePreferencesStore() },
            syncKeyManagerProvider = { keyManager },
            syncPreferencesStoreProvider = { prefsStore },
            storageFactory = { remoteStorage },
            deviceDisplayNameProvider = { "Test Pixel" },
            isStorageReady = { storageReady },
            isDeviceLocked = { deviceLocked },
            isNetworkMetered = { false },
            onLocalSyncMutation = { localMutationCount += 1 },
            onSyncDisabled = { syncDisabledCount += 1 },
            rescheduleReminders = { rescheduleCount += 1 },
            dismissReminderNotification = {},
            logWarning = { msg, _ -> loggedWarnings += msg }
        )

        val entryDao = FakeEntryDao()
        val syncGraph = factory.createSyncGraph(
            syncRecordDao = FakeSyncRecordDao(),
            syncBucketStateDao = FakeSyncBucketStateDao(),
            syncOwnSegmentDao = FakeSyncOwnSegmentDao(),
            syncLocalStateDao = FakeSyncLocalStateDao(),
            syncPeerDao = FakeSyncPeerDao(),
            syncBlobQueueDao = FakeSyncBlobQueueDao(),
            entryDao = entryDao,
            plannedEntryDao = FakePlannedEntryDao(entryDao),
            savedPlaceDao = FakeSavedPlaceDao(entryDao),
            goalDao = FakeGoalDao(),
            mealBalanceDao = FakeMealBalanceDao(),
            transactionRunner = RecordingTransactionRunner()
        )

        // Storage gate blocks sync cycle until ready.
        assertEquals(
            SyncCycleOutcome.Skipped(SyncSkipReason.STORAGE_NOT_READY),
            syncGraph.syncEngine.runSyncCycle()
        )

        storageReady = true
        deviceLocked = true
        assertEquals(
            SyncCycleOutcome.Skipped(SyncSkipReason.DEVICE_LOCKED),
            syncGraph.syncEngine.runSyncCycle()
        )

        deviceLocked = false
        val credentials = SyncWebDavCredentials.fromStrings(
            baseUrl = "https://dav.example.com/morsel/",
            username = "abraham",
            passwordOrToken = "secret-token"
        )
        assertTrue(syncGraph.syncEngine.createVault(credentials) is CreateVaultResult.Created)

        // Capturing an entry through the wired SyncRecordWriter triggers onLocalSyncMutation.
        syncGraph.syncRecordWriter.captureEntry(
            EntryEntity(
                uuid = "550e8400-e29b-41d4-a716-446655440001",
                slot = EntrySlot.LUNCH.name,
                consumedAt = 1_750_000_000_000L,
                localDate = "2026-11-28",
                createdAt = 1_750_000_000_000L,
                updatedAt = 1_750_000_000_000L
            )
        )
        assertEquals(1, localMutationCount)

        // Turning off sync triggers onSyncDisabled callback.
        syncGraph.syncEngine.turnOffSync()
        assertEquals(1, syncDisabledCount)
        assertEquals(0, rescheduleCount)
        assertTrue(loggedWarnings.isEmpty())
    }
}
