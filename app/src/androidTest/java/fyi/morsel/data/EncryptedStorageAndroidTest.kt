package fyi.morsel.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import fyi.morsel.data.ai.AiPreferences
import fyi.morsel.data.ai.GemmaModelArtifact
import fyi.morsel.data.ai.GemmaModelDownloader
import fyi.morsel.data.ai.ModelDownloadClient
import fyi.morsel.data.ai.PhotoAnalysisResult
import fyi.morsel.data.ai.PhotoAnalyzer
import fyi.morsel.data.ai.SharedPreferencesAiPreferencesStore
import fyi.morsel.data.ai.SystemDownloadProgress
import fyi.morsel.data.ai.SystemDownloadStatus
import fyi.morsel.data.db.DatabaseKeyProvider
import fyi.morsel.data.db.EntryEntity
import fyi.morsel.data.db.MorselDatabase
import fyi.morsel.data.db.PlannedEntryEntity
import fyi.morsel.data.db.PlannedEntryItemEntity
import fyi.morsel.data.db.ShoppingListItemEntity
import fyi.morsel.data.db.ShoppingListStateEntity
import fyi.morsel.data.db.SignalEventEntity
import fyi.morsel.data.photo.TinkStreamingPhotoCipher
import fyi.morsel.data.signals.SharedPreferencesSignalsPreferencesStore
import fyi.morsel.data.signals.SignalEventType
import fyi.morsel.data.signals.SignalsPreferences
import java.io.File
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class EncryptedStorageAndroidTest {
    private lateinit var context: Context
    private lateinit var fixture: EncryptionTestFixture
    private var database: MorselDatabase? = null
    private lateinit var storage: EncryptedStorage

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        fixture = EncryptionTestFixture(context)
        val keyProvider = fixture.databaseKeyProvider()
        val keysets = fixture.photoKeysetSource()
        val cipher = TinkStreamingPhotoCipher(keysets)
        // Mirrors AppContainer's wiring.
        storage = EncryptedStorage(
            openDatabase = { database(keyProvider).openHelper.writableDatabase },
            loadPhotoKeys = { cipher.warmUp() },
            wipe = {
                closeDatabase()
                context.deleteDatabase(fixture.databaseName)
                keyProvider.destroy()
                keysets.destroy()
                cipher.reset()
                fixture.photosDir.deleteRecursively()
            }
        )
    }

    @After
    fun tearDown() {
        closeDatabase()
        fixture.cleanUp()
    }

    private fun database(keyProvider: DatabaseKeyProvider = fixture.databaseKeyProvider()) =
        database ?: MorselDatabase.create(context, keyProvider, fixture.databaseName).also { database = it }

    private fun closeDatabase() {
        database?.close()
        database = null
    }

    @Test
    fun lostDatabaseKek_failsClosedUntilUserResets() = runTest {
        storage.check()
        assertEquals(StorageStatus.Ready, storage.status.value)
        database().entryDao().insertEntry(
            EntryEntity(
                uuid = "00000000-0000-4000-8000-000000000001",
                consumedAt = 1,
                createdAt = 1,
                updatedAt = 1
            )
        )
        val plannedId = database().plannedEntryDao().insertPlannedEntry(
            PlannedEntryEntity(
                uuid = "00000000-0000-4000-a000-000000000001",
                plannedDate = "2026-11-22",
                slot = EntrySlot.BREAKFAST.name,
                createdAt = 1,
                updatedAt = 1
            )
        )
        database().plannedEntryDao().insertPlannedEntryItems(
            listOf(PlannedEntryItemEntity(plannedEntryId = plannedId, position = 0, description = "Oatmeal"))
        )
        database().shoppingListDao().upsertState(
            ShoppingListStateEntity(generatedAt = 1L, updatedAt = 1L)
        )
        database().shoppingListDao().insertItem(
            ShoppingListItemEntity(
                name = "Oatmeal",
                normalizedName = "oatmeal",
                position = 0,
                createdAt = 1L,
                updatedAt = 1L
            )
        )
        // As if the app restarted after the Keystore lost the KEK.
        closeDatabase()

        fixture.databaseKeks.deleteAll()
        storage.check()

        assertEquals(StorageStatus.Failed(unrecoverable = true), storage.status.value)
        assertTrue("Nothing is deleted without the user's say-so", fixture.databaseFile.exists())

        storage.reset()

        assertEquals(StorageStatus.Ready, storage.status.value)
        val dao = database().entryDao()
        assertTrue(dao.observeEntriesWithItemsAndPhotos().first().isEmpty())
        assertTrue(database().plannedEntryDao().observeAllPlannedEntries().first().isEmpty())
        assertEquals(0, database().shoppingListDao().countItems())
        assertEquals(null, database().shoppingListDao().getState())
        dao.insertEntry(
            EntryEntity(
                uuid = "00000000-0000-4000-8000-000000000002",
                consumedAt = 1,
                createdAt = 1,
                updatedAt = 1
            )
        )
        assertEquals(1, dao.observeEntriesWithItemsAndPhotos().first().size)
    }

    @Test
    fun missingPhotoKeysetWithExistingPhotos_isUnrecoverable() = runTest {
        storage.check()
        assertEquals(StorageStatus.Ready, storage.status.value)
        fixture.photosDir.mkdirs()
        File(fixture.photosDir, "photo.enc").writeBytes(byteArrayOf(1))
        fixture.photoKeysetFile.delete()

        val freshCipher = TinkStreamingPhotoCipher(fixture.photoKeysetSource())
        val photoOnlyStorage = EncryptedStorage(openDatabase = {}, loadPhotoKeys = { freshCipher.warmUp() }, wipe = {})
        photoOnlyStorage.check()

        assertEquals(StorageStatus.Failed(unrecoverable = true), photoOnlyStorage.status.value)
        assertTrue(File(fixture.photosDir, "photo.enc").exists())
    }

    @Test
    fun reset_unloadsAnalyzerCancelsPendingDownloadsAndWipesAiArtifactsAndPrefs() = runTest {
        val aiRoot = File(context.cacheDir, "ai_reset_test_${UUID.randomUUID()}").apply { mkdirs() }
        val modelsDir = File(aiRoot, "ai_models").apply { mkdirs() }
        val cacheDir = File(aiRoot, "ai_cache").apply { mkdirs() }
        val npuLibsDir = File(aiRoot, "ai_npu_libs").apply { mkdirs() }
        val prefsName = "ai_reset_prefs_${UUID.randomUUID()}"
        try {
            File(modelsDir, "gemma.litertlm").writeBytes(byteArrayOf(1, 2, 3))
            File(cacheDir, "compiled.cache").writeBytes(byteArrayOf(4, 5, 6))
            File(npuLibsDir, "google_tensor").mkdirs()

            val prefsStore = SharedPreferencesAiPreferencesStore(context, prefsName = prefsName)
            prefsStore.setWifiOnlyDownload(false)
            prefsStore.setAutoDescribePhotos(false)
            prefsStore.setInstalledArtifactId("gemma-4-e2b-it-google-tensor-g5")
            prefsStore.setPendingDownload(123L, "gemma-4-e2b-it-google-tensor-g5")

            val removedDownloadIds = ArrayList<Long>()
            val downloader = GemmaModelDownloader(
                modelsDirectory = lazyOf(modelsDir),
                cacheDirectory = lazyOf(cacheDir),
                preferencesStore = prefsStore,
                downloadClient = object : ModelDownloadClient {
                    override fun enqueue(
                        artifact: GemmaModelArtifact,
                        destinationRelativePath: String,
                        allowMetered: Boolean
                    ): Long = 1L

                    override fun query(downloadId: Long): SystemDownloadProgress =
                        SystemDownloadProgress(downloadId, SystemDownloadStatus.NOT_FOUND, 0L, 0L)

                    override fun remove(downloadId: Long) {
                        removedDownloadIds += downloadId
                    }
                }
            )
            var unloaded = false
            val analyzer = object : PhotoAnalyzer {
                override suspend fun isAvailable(): Boolean = true
                override suspend fun analyze(photoFileNames: List<String>, locale: Locale): PhotoAnalysisResult =
                    PhotoAnalysisResult.Unavailable
                override fun unload() {
                    unloaded = true
                }
                override suspend fun unloadAndAwait() {
                    unloaded = true
                }
            }

            // Mirrors AppContainer.storage.wipe's AI cleanup sequence.
            val aiResetStorage = EncryptedStorage(
                openDatabase = {},
                loadPhotoKeys = {},
                wipe = {
                    npuLibsDir.deleteRecursively()
                    analyzer.unloadAndAwait()
                    downloader.clearAll()
                }
            )

            aiResetStorage.reset()

            assertEquals(StorageStatus.Ready, aiResetStorage.status.value)
            assertTrue(unloaded)
            assertEquals(listOf(123L), removedDownloadIds)
            assertFalse(modelsDir.exists())
            assertFalse(cacheDir.exists())
            assertFalse(npuLibsDir.exists())
            assertEquals(AiPreferences(), prefsStore.getPreferences())
        } finally {
            aiRoot.deleteRecursively()
            context.deleteSharedPreferences(prefsName)
        }
    }

    @Test
    fun reset_wipesSignalEventsAndClearsSignalsPreferences() = runTest {
        val prefsName = "signals_reset_prefs_${UUID.randomUUID()}"
        try {
            val signalsPrefs = SharedPreferencesSignalsPreferencesStore(context, prefsName = prefsName)
            signalsPrefs.setActionCollectionEnabled(false)
            signalsPrefs.setSelectedWindowDays(90)
            signalsPrefs.setLateNightHour(22)

            // Verify only non-sensitive Signals settings keys are stored in SharedPreferences.
            val rawPrefs = context.getSharedPreferences(prefsName, Context.MODE_PRIVATE)
            assertEquals(
                setOf("action_collection_enabled", "selected_window_days", "late_night_hour"),
                rawPrefs.all.keys
            )

            storage.check()
            assertEquals(StorageStatus.Ready, storage.status.value)
            database().signalEventDao().insertEvent(
                SignalEventEntity(
                    eventType = SignalEventType.ENTRY_SAVED.name,
                    occurredAt = 1_795_200_000_000L,
                    utcOffsetMinutes = -360,
                    itemType = ItemType.FOOD.name,
                    entrySource = "CAMERA_FIRST",
                    slotId = EntrySlot.LUNCH.name,
                    durationMs = 60_000L,
                    countValue = 1,
                    boolFlag = true
                )
            )
            assertEquals(1, database().signalEventDao().countEvents())

            // Mirrors AppContainer.storage.wipe's signals cleanup sequence.
            val keyProvider = fixture.databaseKeyProvider()
            val resetStorage = EncryptedStorage(
                openDatabase = { database(keyProvider).openHelper.writableDatabase },
                loadPhotoKeys = {},
                wipe = {
                    closeDatabase()
                    context.deleteDatabase(fixture.databaseName)
                    keyProvider.destroy()
                    signalsPrefs.clear()
                }
            )

            resetStorage.reset()

            assertEquals(StorageStatus.Ready, resetStorage.status.value)
            assertEquals(0, database().signalEventDao().countEvents())
            assertEquals(SignalsPreferences(), signalsPrefs.getPreferences())
            assertTrue(rawPrefs.all.isEmpty())
        } finally {
            context.deleteSharedPreferences(prefsName)
        }
    }
}
