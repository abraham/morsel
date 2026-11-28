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
import fyi.morsel.data.autocomplete.AutocompletePreferences
import fyi.morsel.data.autocomplete.RoomPersonalFoodHistorySource
import fyi.morsel.data.autocomplete.SharedPreferencesAutocompletePreferencesStore
import fyi.morsel.data.db.DatabaseKeyProvider
import fyi.morsel.data.db.EntryEntity
import fyi.morsel.data.db.GoalEntity
import fyi.morsel.data.db.MorselDatabase
import fyi.morsel.data.db.PlannedEntryEntity
import fyi.morsel.data.db.PlannedEntryItemEntity
import fyi.morsel.data.db.ShoppingListItemEntity
import fyi.morsel.data.db.ShoppingListStateEntity
import fyi.morsel.data.db.SignalEventEntity
import fyi.morsel.data.location.SharedPreferencesLocationPreferencesStore
import fyi.morsel.data.osm.OsmSettings
import fyi.morsel.data.photo.TinkStreamingPhotoCipher
import fyi.morsel.data.signals.SharedPreferencesSignalsPreferencesStore
import fyi.morsel.data.signals.SignalEventType
import fyi.morsel.data.signals.SignalsPreferences
import fyi.morsel.data.sync.SharedPreferencesSyncPreferencesStore
import fyi.morsel.data.sync.SyncCadence
import fyi.morsel.data.sync.SyncPreferences
import fyi.morsel.data.sync.SyncSecretBundle
import fyi.morsel.data.sync.SyncWebDavCredentials
import java.io.File
import java.security.KeyStore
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
                localDate = "1970-01-01",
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
        database().goalDao().insertGoal(
            GoalEntity(
                uuid = "00000000-0000-4000-b000-000000000001",
                title = "Eat out at most twice per week",
                category = "ORIGIN",
                operator = "AT_MOST",
                targetCount = 2,
                targetUnit = "ENTRIES",
                period = "WEEKLY",
                originsCsv = "DINING_OUT,TAKEOUT",
                startDate = "2026-11-22",
                status = "ACTIVE",
                pinnedToHome = true,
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
        assertTrue(database().goalDao().observeAllGoals().first().isEmpty())
        dao.insertEntry(
            EntryEntity(
                uuid = "00000000-0000-4000-8000-000000000002",
                consumedAt = 1,
                localDate = "1970-01-01",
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

    @Test
    fun goals_leaveNoPlaintextOutsideEncryptedDatabase() = runTest {
        storage.check()
        assertEquals(StorageStatus.Ready, storage.status.value)

        val secretTitle = "SaffronCardamomGoalTitle99"
        val secretKeyword = "cardamomsecret"
        val secretMotivation = "PrivateMotivationPhrase77"
        database().goalDao().insertGoal(
            GoalEntity(
                uuid = "00000000-0000-4000-b000-000000000077",
                title = secretTitle,
                motivationNote = secretMotivation,
                category = "KEYWORD_FREQUENCY",
                operator = "AT_MOST",
                targetCount = 2,
                targetUnit = "ITEMS",
                period = "WEEKLY",
                keyword = secretKeyword,
                startDate = "2026-11-22",
                status = "ACTIVE",
                pinnedToHome = false,
                createdAt = 1L,
                updatedAt = 1L
            )
        )
        closeDatabase()

        val secrets = listOf(secretTitle, secretKeyword, secretMotivation)
        // Encrypted database file on disk must not contain plaintext goal strings.
        val dbBytes = fixture.databaseFile.readBytes().toString(Charsets.ISO_8859_1)
        secrets.forEach { secret ->
            assertFalse("Plaintext '$secret' leaked into morsel.db", dbBytes.contains(secret))
        }

        // No file in shared_prefs or filesDir may contain plaintext goal strings.
        val sharedPrefsDir = File(context.applicationInfo.dataDir, "shared_prefs")
        val filesToScan = sharedPrefsDir.listFiles().orEmpty().toList() +
            context.filesDir.walkTopDown().filter { it.isFile }.toList()
        filesToScan.forEach { file ->
            val content = file.readBytes().toString(Charsets.ISO_8859_1)
            secrets.forEach { secret ->
                assertFalse("Plaintext '$secret' leaked into ${file.name}", content.contains(secret))
            }
        }
    }

    @Test
    fun autocomplete_resetClearsPrefsAndHistoryWithZeroPlaintextLeak() = runTest {
        val prefsName = "autocomplete_reset_prefs_${UUID.randomUUID()}"
        try {
            val prefsStore = SharedPreferencesAutocompletePreferencesStore(context, prefsName = prefsName)
            prefsStore.setBundledCatalogEnabled(false)

            val rawPrefs = context.getSharedPreferences(prefsName, Context.MODE_PRIVATE)
            assertEquals(setOf("bundled_catalog_enabled"), rawPrefs.all.keys)

            storage.check()
            assertEquals(StorageStatus.Ready, storage.status.value)

            val secretFood = "CardamomPistachioPorridge42"
            val entryRepo = EntryRepository(database().entryDao(), RoomTransactionRunner(database()))
            entryRepo.createEntry(items = listOf(NewItemInput(ItemType.FOOD, description = secretFood)))

            val historySource = RoomPersonalFoodHistorySource(database().foodHistoryDao())
            assertEquals(listOf(secretFood), historySource.observePersonalHistory().first().map { it.description })

            // Verify zero plaintext personal food leaks outside encrypted morsel.db.
            val sharedPrefsDir = File(context.applicationInfo.dataDir, "shared_prefs")
            val filesToScan = sharedPrefsDir.listFiles().orEmpty().toList() +
                context.filesDir.walkTopDown().filter { it.isFile }.toList()
            filesToScan.forEach { file ->
                val content = file.readBytes().toString(Charsets.ISO_8859_1)
                assertFalse("Plaintext '$secretFood' leaked into ${file.name}", content.contains(secretFood))
            }

            val keyProvider = fixture.databaseKeyProvider()
            val resetStorage = EncryptedStorage(
                openDatabase = { database(keyProvider).openHelper.writableDatabase },
                loadPhotoKeys = {},
                wipe = {
                    closeDatabase()
                    context.deleteDatabase(fixture.databaseName)
                    keyProvider.destroy()
                    prefsStore.clear()
                }
            )
            resetStorage.reset()

            assertEquals(StorageStatus.Ready, resetStorage.status.value)
            val freshHistory = RoomPersonalFoodHistorySource(database().foodHistoryDao())
            assertTrue(freshHistory.observePersonalHistory().first().isEmpty())
            assertEquals(AutocompletePreferences(bundledCatalogEnabled = true), prefsStore.getPreferences())
            assertTrue(rawPrefs.all.isEmpty())
        } finally {
            context.deleteSharedPreferences(prefsName)
        }
    }

    @Test
    fun locations_resetClearsPrefsAndSavedPlacesWithZeroPlaintextLeak() = runTest {
        val prefsName = "location_reset_prefs_${UUID.randomUUID()}"
        try {
            val prefsStore = SharedPreferencesLocationPreferencesStore(context, prefsName = prefsName)
            prefsStore.setOfflineOnly(true)
            prefsStore.setGeocodingBaseUrl("https://osm.example.org/nominatim")

            val rawPrefs = context.getSharedPreferences(prefsName, Context.MODE_PRIVATE)
            assertEquals(setOf("offline_only", "geocoding_base_url"), rawPrefs.all.keys)

            storage.check()
            assertEquals(StorageStatus.Ready, storage.status.value)

            val secretLabel = "SecretHideoutBistro99"
            val secretAddress = "742 Evergreen Terrace"
            val placeRepo = SavedPlaceRepository(database().savedPlaceDao(), RoomTransactionRunner(database()))
            placeRepo.savePlace(label = secretLabel, address = secretAddress)
            assertEquals(listOf(secretLabel), placeRepo.observeSavedPlaces().first().map { it.label })

            // Verify zero plaintext saved place labels or addresses leak into morsel.db, shared_prefs, or filesDir.
            val dbBytes = fixture.databaseFile.readBytes().toString(Charsets.ISO_8859_1)
            assertFalse("Plaintext '$secretLabel' leaked into morsel.db", dbBytes.contains(secretLabel))
            assertFalse("Plaintext '$secretAddress' leaked into morsel.db", dbBytes.contains(secretAddress))

            val sharedPrefsDir = File(context.applicationInfo.dataDir, "shared_prefs")
            val filesToScan = sharedPrefsDir.listFiles().orEmpty().toList() +
                context.filesDir.walkTopDown().filter { it.isFile }.toList()
            filesToScan.forEach { file ->
                val content = file.readBytes().toString(Charsets.ISO_8859_1)
                assertFalse("Plaintext '$secretLabel' leaked into ${file.name}", content.contains(secretLabel))
                assertFalse("Plaintext '$secretAddress' leaked into ${file.name}", content.contains(secretAddress))
            }

            val keyProvider = fixture.databaseKeyProvider()
            val resetStorage = EncryptedStorage(
                openDatabase = { database(keyProvider).openHelper.writableDatabase },
                loadPhotoKeys = {},
                wipe = {
                    closeDatabase()
                    context.deleteDatabase(fixture.databaseName)
                    keyProvider.destroy()
                    prefsStore.clear()
                }
            )
            resetStorage.reset()

            assertEquals(StorageStatus.Ready, resetStorage.status.value)
            val freshPlaceRepo = SavedPlaceRepository(database().savedPlaceDao(), RoomTransactionRunner(database()))
            assertTrue(freshPlaceRepo.observeSavedPlaces().first().isEmpty())
            assertEquals(OsmSettings(), prefsStore.getSettings())
            assertTrue(rawPrefs.all.isEmpty())
        } finally {
            context.deleteSharedPreferences(prefsName)
        }
    }

    @Test
    fun reset_destroysSyncKeyFileKeystoreAliasesAndSyncPreferences() = runTest {
        val prefsName = "sync_reset_prefs_${UUID.randomUUID()}"
        try {
            val syncKeyManager = fixture.syncKeyManager()
            val syncPrefs = SharedPreferencesSyncPreferencesStore(context, prefsName = prefsName)
            val secretUrl = "https://private-dav.example.com/morsel/"
            val secretUser = "secretSyncUser42"
            val secretPass = "secretSyncAppToken99"
            val vaultKey = ByteArray(32) { (it + 7).toByte() }

            SyncWebDavCredentials.fromStrings(secretUrl, secretUser, secretPass).use { creds ->
                SyncSecretBundle(
                    vaultId = "550e8400-e29b-41d4-a716-446655440000",
                    vaultKey = vaultKey,
                    deviceId = "9f8c2a1b-4d3e-4f6a-9b8c-1a2b3c4d5e6f",
                    webDav = creds
                ).use { syncKeyManager.write(it) }
            }
            syncPrefs.setEnabled(true)
            syncPrefs.setCadence(SyncCadence.HOURLY)
            syncPrefs.setWifiOnlyPhotos(false)
            syncPrefs.setRecoveryPhraseBackedUp(true)
            syncPrefs.setLastStatusSummary("Synced")

            // SharedPreferences holds only non-sensitive toggles; never credentials or URLs.
            val rawPrefs = context.getSharedPreferences(prefsName, Context.MODE_PRIVATE)
            assertEquals(
                setOf(
                    "sync_enabled",
                    "sync_cadence",
                    "wifi_only_photos",
                    "recovery_phrase_backed_up",
                    "last_status_summary"
                ),
                rawPrefs.all.keys
            )
            val prefsDump = rawPrefs.all.values.joinToString(" ")
            assertFalse(prefsDump.contains(secretUrl))
            assertFalse(prefsDump.contains(secretUser))
            assertFalse(prefsDump.contains(secretPass))

            val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            assertTrue(fixture.syncKeyFile.exists())
            assertTrue(keyStore.containsAlias("${fixture.syncKekPrefix}.v1"))

            // Mirrors AppContainer.storage.wipe's sync cleanup sequence.
            val keyProvider = fixture.databaseKeyProvider()
            val resetStorage = EncryptedStorage(
                openDatabase = { database(keyProvider).openHelper.writableDatabase },
                loadPhotoKeys = {},
                wipe = {
                    closeDatabase()
                    context.deleteDatabase(fixture.databaseName)
                    keyProvider.destroy()
                    syncKeyManager.destroy()
                    syncPrefs.clear()
                }
            )

            resetStorage.reset()

            assertEquals(StorageStatus.Ready, resetStorage.status.value)
            assertFalse(fixture.syncKeyFile.exists())
            assertFalse(keyStore.containsAlias("${fixture.syncKekPrefix}.v1"))
            assertFalse(syncKeyManager.hasBundle())
            assertEquals(SyncPreferences(), syncPrefs.getPreferences())
            assertTrue(rawPrefs.all.isEmpty())
        } finally {
            context.deleteSharedPreferences(prefsName)
        }
    }
}
