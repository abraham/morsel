package fyi.morsel

import android.app.KeyguardManager
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.os.Build
import android.util.Log
import coil3.ImageLoader
import fyi.morsel.data.EncryptedStorage
import fyi.morsel.data.EntryDraftRepository
import fyi.morsel.data.EntryRepository
import fyi.morsel.data.PlannedEntryRepository
import fyi.morsel.data.RoomTransactionRunner
import fyi.morsel.data.SavedPlaceRepository
import fyi.morsel.data.StorageStatus
import fyi.morsel.data.ai.AiPreferencesStore
import fyi.morsel.data.ai.AiPromptStore
import fyi.morsel.data.ai.AndroidDeviceHardwareInfoProvider
import fyi.morsel.data.ai.AndroidDownloadManagerClient
import fyi.morsel.data.ai.AndroidPhotoImagePreparer
import fyi.morsel.data.ai.AssetAiPromptStore
import fyi.morsel.data.ai.DefaultNpuCapabilityDetector
import fyi.morsel.data.ai.GemmaEngineSession
import fyi.morsel.data.ai.GemmaGoalParser
import fyi.morsel.data.ai.GemmaMealBalanceParser
import fyi.morsel.data.ai.GemmaMealPlanParser
import fyi.morsel.data.ai.GemmaModelDownloader
import fyi.morsel.data.ai.GemmaPhotoAnalyzer
import fyi.morsel.data.ai.GemmaShoppingListOrganizer
import fyi.morsel.data.ai.GoalAiParser
import fyi.morsel.data.ai.LiteRtLmPhotoInferenceBackend
import fyi.morsel.data.ai.MealBalanceAiParser
import fyi.morsel.data.ai.MealPlanAiParser
import fyi.morsel.data.ai.NpuCapabilityDetector
import fyi.morsel.data.ai.NpuRuntimeLibraryDirectory
import fyi.morsel.data.ai.PhotoAnalyzer
import fyi.morsel.data.ai.SharedPreferencesAiPreferencesStore
import fyi.morsel.data.ai.ShoppingListAiOrganizer
import fyi.morsel.data.autocomplete.AutocompletePreferencesStore
import fyi.morsel.data.autocomplete.BundledAssetFoodCatalogSource
import fyi.morsel.data.autocomplete.FoodAutocompleteRepository
import fyi.morsel.data.autocomplete.FoodCatalogSource
import fyi.morsel.data.autocomplete.RoomPersonalFoodHistorySource
import fyi.morsel.data.autocomplete.SharedPreferencesAutocompletePreferencesStore
import fyi.morsel.data.balance.MealBalanceEngine
import fyi.morsel.data.balance.MealBalanceOverrideRepository
import fyi.morsel.data.balance.MealBalancePreferencesStore
import fyi.morsel.data.balance.SharedPreferencesMealBalancePreferencesStore
import fyi.morsel.data.db.DatabaseKeyProvider
import fyi.morsel.data.db.MorselDatabase
import fyi.morsel.data.goals.GoalRepository
import fyi.morsel.data.location.AndroidDeviceLocationProvider
import fyi.morsel.data.location.DeviceLocationProvider
import fyi.morsel.data.location.LocationPreferencesStore
import fyi.morsel.data.location.SharedPreferencesLocationPreferencesStore
import fyi.morsel.data.notifications.AndroidMealAlarmClient
import fyi.morsel.data.notifications.MealReminderHandler
import fyi.morsel.data.notifications.MealReminderNotifications
import fyi.morsel.data.notifications.MealReminderScheduler
import fyi.morsel.data.notifications.MealReminderSlot
import fyi.morsel.data.notifications.MealReminderStore
import fyi.morsel.data.notifications.SharedPreferencesMealReminderStore
import fyi.morsel.data.onboarding.OnboardingGateResolver
import fyi.morsel.data.onboarding.OnboardingPreferencesStore
import fyi.morsel.data.onboarding.SharedPreferencesOnboardingPreferencesStore
import fyi.morsel.data.osm.NominatimGeocodingClient
import fyi.morsel.data.osm.OsmGeocodingClient
import fyi.morsel.data.osm.OsmPolicy
import fyi.morsel.data.osm.OsmSettings
import fyi.morsel.data.osm.UrlConnectionOsmTransport
import fyi.morsel.data.parser.FoodCatalogRegistry
import fyi.morsel.data.parser.ItemTextPipeline
import fyi.morsel.data.photo.MorselImageLoader
import fyi.morsel.data.photo.PhotoStore
import fyi.morsel.data.photo.TinkStreamingPhotoCipher
import fyi.morsel.data.photo.WrappedPhotoKeysetSource
import fyi.morsel.data.shopping.ShoppingListRepository
import fyi.morsel.data.signals.DefaultSignalEventCollector
import fyi.morsel.data.signals.SharedPreferencesSignalsPreferencesStore
import fyi.morsel.data.signals.SignalEventCollector
import fyi.morsel.data.signals.SignalEventRepository
import fyi.morsel.data.signals.SignalsPreferencesStore
import fyi.morsel.data.sync.PersistentHlcClock
import fyi.morsel.data.sync.SharedPreferencesSyncPreferencesStore
import fyi.morsel.data.sync.SyncBlobTransferManager
import fyi.morsel.data.sync.SyncEngine
import fyi.morsel.data.sync.SyncGarbageCollector
import fyi.morsel.data.sync.SyncKeyManager
import fyi.morsel.data.sync.SyncPreferencesStore
import fyi.morsel.data.sync.SyncProjector
import fyi.morsel.data.sync.SyncPublisher
import fyi.morsel.data.sync.SyncPuller
import fyi.morsel.data.sync.SyncRecordWriter
import fyi.morsel.data.sync.SyncScheduler
import fyi.morsel.data.sync.SyncSeeder
import fyi.morsel.data.sync.WebDavSyncStorage
import fyi.morsel.data.sync.WorkManagerSyncWorkBackend
import java.time.Clock
import java.time.ZoneId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

class AppContainer(context: Context, val clock: Clock = Clock.systemUTC()) {
    private val appContext = context.applicationContext

    /** Process-lifetime scope for work that must outlive any single screen. */
    val applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val photosDirectory = PhotoStore.photosDirectory(appContext)

    private val databaseKeyProvider: DatabaseKeyProvider by lazy {
        DatabaseKeyProvider.create(appContext)
    }

    private val syncHttpClient by lazy {
        WebDavSyncStorage.createDefaultHttpClient()
    }

    /**
     * All database-bound repositories share one lifecycle with [MorselDatabase] so a storage reset
     * discards and recreates them together, never leaving a stale closed Room connection cached.
     */
    private class DatabaseGraph(
        val database: MorselDatabase,
        val entryRepository: EntryRepository,
        val entryDraftRepository: EntryDraftRepository,
        val savedPlaceRepository: SavedPlaceRepository,
        val plannedEntryRepository: PlannedEntryRepository,
        val signalEventRepository: SignalEventRepository,
        val shoppingListRepository: ShoppingListRepository,
        val goalRepository: GoalRepository,
        val foodAutocompleteRepository: FoodAutocompleteRepository,
        val mealBalanceOverrideRepository: MealBalanceOverrideRepository,
        val syncRecordWriter: SyncRecordWriter,
        val syncProjector: SyncProjector,
        val syncSeeder: SyncSeeder,
        val syncPublisher: SyncPublisher,
        val syncPuller: SyncPuller,
        val syncBlobTransferManager: SyncBlobTransferManager,
        val syncGarbageCollector: SyncGarbageCollector,
        val syncEngine: SyncEngine
    )

    private val databaseLock = Any()
    private var databaseGraphInstance: DatabaseGraph? = null

    private fun getOrCreateDatabaseGraph(): DatabaseGraph = synchronized(databaseLock) {
        databaseGraphInstance ?: createDatabaseGraph().also { databaseGraphInstance = it }
    }

    private fun createDatabaseGraph(): DatabaseGraph {
        val db = MorselDatabase.create(
            context = appContext,
            keyProvider = databaseKeyProvider,
            onMigrationStarted = { storage.notifyMigrationStarted() }
        )
        val transactionRunner = RoomTransactionRunner(db)
        val syncHlcClock = PersistentHlcClock(db.syncLocalStateDao(), clock)
        val syncRecordWriter = SyncRecordWriter(
            syncRecordDao = db.syncRecordDao(),
            syncBucketStateDao = db.syncBucketStateDao(),
            hlcClock = syncHlcClock,
            isSyncEnabled = { syncPreferencesStore.preferences.value.enabled },
            selfDeviceIdProvider = { syncKeyManager.withBundle { it.deviceId } },
            onLocalMutation = { syncScheduler.onLocalMutation() },
            syncBlobQueueDao = db.syncBlobQueueDao()
        )
        val syncBlobTransferManager = SyncBlobTransferManager(
            syncBlobQueueDao = db.syncBlobQueueDao(),
            entryDao = db.entryDao(),
            photoStore = photoStore,
            preferencesStore = syncPreferencesStore,
            transactionRunner = transactionRunner,
            isNetworkMetered = {
                val cm = appContext.getSystemService(ConnectivityManager::class.java)
                cm?.isActiveNetworkMetered ?: true
            },
            clock = clock
        )
        val syncGarbageCollector = SyncGarbageCollector(
            syncOwnSegmentDao = db.syncOwnSegmentDao(),
            syncPeerDao = db.syncPeerDao(),
            syncRecordDao = db.syncRecordDao(),
            syncBlobQueueDao = db.syncBlobQueueDao(),
            preferencesStore = syncPreferencesStore,
            clock = clock
        )
        val syncProjector = SyncProjector(
            syncRecordDao = db.syncRecordDao(),
            entryDao = db.entryDao(),
            plannedEntryDao = db.plannedEntryDao(),
            savedPlaceDao = db.savedPlaceDao(),
            goalDao = db.goalDao(),
            mealBalanceDao = db.mealBalanceDao()
        )
        val syncSeeder = SyncSeeder(
            syncRecordDao = db.syncRecordDao(),
            syncBucketStateDao = db.syncBucketStateDao(),
            syncBlobQueueDao = db.syncBlobQueueDao(),
            hlcClock = syncHlcClock,
            projector = syncProjector,
            entryDao = db.entryDao(),
            savedPlaceDao = db.savedPlaceDao(),
            plannedEntryDao = db.plannedEntryDao(),
            goalDao = db.goalDao(),
            mealBalanceDao = db.mealBalanceDao(),
            isSyncEnabled = { syncPreferencesStore.preferences.value.enabled }
        )
        val syncPublisher = SyncPublisher(
            syncRecordDao = db.syncRecordDao(),
            syncBucketStateDao = db.syncBucketStateDao(),
            syncOwnSegmentDao = db.syncOwnSegmentDao(),
            syncLocalStateDao = db.syncLocalStateDao(),
            syncPeerDao = db.syncPeerDao(),
            transactionRunner = transactionRunner,
            clock = clock
        )
        val syncPuller = SyncPuller(
            syncRecordDao = db.syncRecordDao(),
            syncBucketStateDao = db.syncBucketStateDao(),
            syncPeerDao = db.syncPeerDao(),
            syncBlobQueueDao = db.syncBlobQueueDao(),
            hlcClock = syncHlcClock,
            projector = syncProjector,
            transactionRunner = transactionRunner,
            clock = clock,
            onPhotoFilesRemoved = { fileNames -> photoStore.deletePhotos(fileNames) },
            onDataProjected = {
                applicationScope.launch {
                    try {
                        mealReminderScheduler.rescheduleAll()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Log.w(TAG, "Failed to update meal reminders after sync projection", e)
                    }
                }
            }
        )
        val syncEngine = SyncEngine(
            keyManager = syncKeyManager,
            preferencesStore = syncPreferencesStore,
            seeder = syncSeeder,
            puller = syncPuller,
            publisher = syncPublisher,
            projector = syncProjector,
            syncRecordDao = db.syncRecordDao(),
            syncBucketStateDao = db.syncBucketStateDao(),
            syncOwnSegmentDao = db.syncOwnSegmentDao(),
            syncLocalStateDao = db.syncLocalStateDao(),
            syncPeerDao = db.syncPeerDao(),
            syncBlobQueueDao = db.syncBlobQueueDao(),
            entryDao = db.entryDao(),
            savedPlaceDao = db.savedPlaceDao(),
            plannedEntryDao = db.plannedEntryDao(),
            goalDao = db.goalDao(),
            mealBalanceDao = db.mealBalanceDao(),
            transactionRunner = transactionRunner,
            storageFactory = { credentials -> WebDavSyncStorage.create(credentials, syncHttpClient) },
            deviceDisplayNameProvider = {
                Build.MODEL?.takeIf { it.isNotBlank() } ?: "Android"
            },
            isStorageReady = { storage.status.value == StorageStatus.Ready },
            isDeviceLocked = {
                appContext.getSystemService(KeyguardManager::class.java)?.isDeviceLocked ?: false
            },
            photoBlobIdResolver = { fileName, keys -> syncBlobTransferManager.computeBlobId(fileName, keys) },
            onPhotoFilesRemoved = { fileNames -> photoStore.deletePhotos(fileNames) },
            onDataProjected = {
                applicationScope.launch {
                    try {
                        mealReminderScheduler.rescheduleAll()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Log.w(TAG, "Failed to update meal reminders after sync projection", e)
                    }
                }
            },
            clock = clock,
            postPullHook = { remoteStorage, keys, _ ->
                syncBlobTransferManager.processQueue(remoteStorage, keys)
            },
            postPublishHook = { remoteStorage, keys, pullResult, _ ->
                val selfId = syncKeyManager.withBundle { it.deviceId } ?: return@SyncEngine
                syncGarbageCollector.collect(
                    storage = remoteStorage,
                    keys = keys,
                    selfDeviceId = selfId,
                    pullSucceededForAllPeers = pullResult.allActivePeersFullyMerged,
                    readOnlyMode = pullResult.readOnlyRequired
                )
            },
            singlePhotoDownloader = { remoteStorage, keys, photoUuid ->
                syncBlobTransferManager.downloadPhotoNow(remoteStorage, keys, photoUuid)
            },
            rekeyPhotoUploader = { remoteStorage, keys, photos ->
                syncBlobTransferManager.uploadPhotosForRekey(remoteStorage, keys, photos)
            },
            forcePhotoDownloadRunner = { remoteStorage, keys ->
                syncBlobTransferManager.processQueue(remoteStorage, keys, ignoreWifiOnly = true)
            },
            onSyncDisabled = { syncScheduler.cancelAll() }
        )
        val entries = EntryRepository(
            entryDao = db.entryDao(),
            transactionRunner = transactionRunner,
            clock = clock,
            onFoodItemsChanged = {
                applicationScope.launch {
                    try {
                        mealReminderScheduler.rescheduleAll()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Log.w(TAG, "Failed to update meal reminders after food log change", e)
                    }
                }
            },
            entryDraftDao = db.entryDraftDao(),
            plannedEntryDao = db.plannedEntryDao(),
            onSlotLoggedToday = { slot ->
                applicationScope.launch {
                    try {
                        mealReminderScheduler.dismissNotification(MealReminderSlot.fromEntrySlot(slot))
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Log.w(TAG, "Failed to dismiss meal reminder notification for ${slot.name}", e)
                    }
                }
            },
            syncRecordWriter = syncRecordWriter,
            photoBlobIdResolver = { fileName ->
                val keys = syncKeyManager.withBundle { it.deriveVaultKeys() } ?: return@EntryRepository null
                keys.use { syncBlobTransferManager.computeBlobId(fileName, it) }
            }
        )
        val drafts = EntryDraftRepository(
            entryDraftDao = db.entryDraftDao(),
            transactionRunner = transactionRunner,
            clock = clock,
            externalScope = applicationScope
        )
        val places = SavedPlaceRepository(
            savedPlaceDao = db.savedPlaceDao(),
            transactionRunner = transactionRunner,
            clock = clock,
            syncRecordWriter = syncRecordWriter
        )
        val planned = PlannedEntryRepository(
            plannedEntryDao = db.plannedEntryDao(),
            entryRepository = entries,
            transactionRunner = transactionRunner,
            clock = clock,
            onPlannedSlotLogged = { slot ->
                applicationScope.launch {
                    try {
                        mealReminderScheduler.dismissNotification(MealReminderSlot.fromEntrySlot(slot))
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Log.w(TAG, "Failed to dismiss meal reminder notification for ${slot.name}", e)
                    }
                }
            },
            syncRecordWriter = syncRecordWriter
        )
        val signalEvents = SignalEventRepository(
            signalEventDao = db.signalEventDao(),
            transactionRunner = transactionRunner,
            clock = clock
        )
        val shoppingList = ShoppingListRepository(
            shoppingListDao = db.shoppingListDao(),
            transactionRunner = transactionRunner,
            clock = clock
        )
        val goals = GoalRepository(
            goalDao = db.goalDao(),
            transactionRunner = transactionRunner,
            clock = clock,
            syncRecordWriter = syncRecordWriter
        )
        val foodAutocomplete = FoodAutocompleteRepository(
            personalHistorySource = RoomPersonalFoodHistorySource(
                foodHistoryDao = db.foodHistoryDao(),
                isStorageReady = { storage.status.value == StorageStatus.Ready }
            ),
            catalogRegistry = foodCatalogRegistry,
            preferencesStore = autocompletePreferencesStore,
            clock = clock
        )
        val mealBalanceOverrides = MealBalanceOverrideRepository(
            mealBalanceDao = db.mealBalanceDao(),
            transactionRunner = transactionRunner,
            clock = clock,
            syncRecordWriter = syncRecordWriter,
            itemUuidById = { itemId -> db.entryDao().getItemById(itemId)?.uuid },
            plannedItemUuidById = { plannedItemId -> db.plannedEntryDao().getPlannedEntryItemById(plannedItemId)?.uuid }
        )
        return DatabaseGraph(
            database = db,
            entryRepository = entries,
            entryDraftRepository = drafts,
            savedPlaceRepository = places,
            plannedEntryRepository = planned,
            signalEventRepository = signalEvents,
            shoppingListRepository = shoppingList,
            goalRepository = goals,
            foodAutocompleteRepository = foodAutocomplete,
            mealBalanceOverrideRepository = mealBalanceOverrides,
            syncRecordWriter = syncRecordWriter,
            syncProjector = syncProjector,
            syncSeeder = syncSeeder,
            syncPublisher = syncPublisher,
            syncPuller = syncPuller,
            syncBlobTransferManager = syncBlobTransferManager,
            syncGarbageCollector = syncGarbageCollector,
            syncEngine = syncEngine
        )
    }

    val syncEngine: SyncEngine
        get() = getOrCreateDatabaseGraph().syncEngine

    val database: MorselDatabase
        get() = getOrCreateDatabaseGraph().database

    val entryRepository: EntryRepository
        get() = getOrCreateDatabaseGraph().entryRepository

    val entryDraftRepository: EntryDraftRepository
        get() = getOrCreateDatabaseGraph().entryDraftRepository

    val savedPlaceRepository: SavedPlaceRepository
        get() = getOrCreateDatabaseGraph().savedPlaceRepository

    val plannedEntryRepository: PlannedEntryRepository
        get() = getOrCreateDatabaseGraph().plannedEntryRepository

    val signalEventRepository: SignalEventRepository
        get() = getOrCreateDatabaseGraph().signalEventRepository

    val shoppingListRepository: ShoppingListRepository
        get() = getOrCreateDatabaseGraph().shoppingListRepository

    val goalRepository: GoalRepository
        get() = getOrCreateDatabaseGraph().goalRepository

    val foodAutocompleteRepository: FoodAutocompleteRepository
        get() = getOrCreateDatabaseGraph().foodAutocompleteRepository

    val mealBalanceOverrideRepository: MealBalanceOverrideRepository
        get() = getOrCreateDatabaseGraph().mealBalanceOverrideRepository

    val foodCatalogSource: FoodCatalogSource by lazy {
        BundledAssetFoodCatalogSource(appContext)
    }

    val foodCatalogRegistry: FoodCatalogRegistry by lazy {
        FoodCatalogRegistry(catalogSource = foodCatalogSource)
    }

    val itemTextPipeline: ItemTextPipeline by lazy {
        ItemTextPipeline(foodCatalogRegistry)
    }

    val autocompletePreferencesStore: AutocompletePreferencesStore by lazy {
        SharedPreferencesAutocompletePreferencesStore(appContext)
    }

    val mealBalancePreferencesStore: MealBalancePreferencesStore by lazy {
        SharedPreferencesMealBalancePreferencesStore(appContext)
    }

    val onboardingPreferencesStore: OnboardingPreferencesStore by lazy {
        SharedPreferencesOnboardingPreferencesStore(appContext)
    }

    val onboardingGateResolver: OnboardingGateResolver by lazy {
        OnboardingGateResolver(
            preferencesStore = onboardingPreferencesStore,
            hasExistingUserData = {
                entryRepository.hasAnyEntries() ||
                    plannedEntryRepository.hasAnyPlannedEntries() ||
                    goalRepository.hasAnyGoals() ||
                    mealReminderStore.getSchedule().enabledCount > 0
            },
            clock = clock
        )
    }

    val mealBalanceEngine: MealBalanceEngine by lazy {
        MealBalanceEngine(catalogRegistry = foodCatalogRegistry)
    }

    val signalsPreferencesStore: SignalsPreferencesStore by lazy {
        SharedPreferencesSignalsPreferencesStore(appContext)
    }

    val signalEventCollector: SignalEventCollector by lazy {
        DefaultSignalEventCollector(
            scope = applicationScope,
            preferencesStore = signalsPreferencesStore,
            repositoryProvider = { signalEventRepository },
            isStorageReady = { storage.status.value == StorageStatus.Ready }
        )
    }

    val mealReminderStore: MealReminderStore by lazy {
        SharedPreferencesMealReminderStore(appContext)
    }

    val mealReminderScheduler: MealReminderScheduler by lazy {
        MealReminderScheduler(
            store = mealReminderStore,
            alarmClient = AndroidMealAlarmClient(appContext),
            hasFoodConsumedBetween = { start, end ->
                if (storage.status.value == StorageStatus.Ready) {
                    entryRepository.hasFoodConsumedBetween(start, end)
                } else {
                    null
                }
            },
            clock = clock
        )
    }

    val mealReminderHandler: MealReminderHandler by lazy {
        MealReminderHandler(
            store = mealReminderStore,
            scheduler = mealReminderScheduler,
            hasRecentFoodInWindow = { windowStart, windowEnd ->
                if (storage.status.value != StorageStatus.Ready) {
                    storage.checkIfNeeded()
                }
                if (storage.status.value != StorageStatus.Ready) {
                    false
                } else {
                    entryRepository.hasFoodConsumedBetween(windowStart, windowEnd)
                }
            },
            postReminder = { slot ->
                MealReminderNotifications.postReminder(appContext, slot)
            },
            skipPlannedForSlotToday = { entrySlot ->
                if (storage.status.value != StorageStatus.Ready) {
                    storage.checkIfNeeded()
                }
                if (storage.status.value != StorageStatus.Ready) {
                    0
                } else {
                    val today = clock.instant().atZone(ZoneId.systemDefault()).toLocalDate()
                    plannedEntryRepository.skipPlannedForDateAndSlot(today, entrySlot)
                }
            },
            clock = clock,
            signalEventCollector = signalEventCollector
        )
    }

    private val photoKeysetSource: WrappedPhotoKeysetSource by lazy {
        WrappedPhotoKeysetSource.create(appContext, photosDirectory)
    }

    val photoCipher: TinkStreamingPhotoCipher by lazy {
        TinkStreamingPhotoCipher(photoKeysetSource)
    }

    val photoStore: PhotoStore by lazy {
        PhotoStore.create(appContext, applicationScope, photosDirectory, photoCipher)
    }

    val hasCamera: Boolean by lazy {
        appContext.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY)
    }

    val imageLoader: ImageLoader by lazy {
        MorselImageLoader.create(appContext, photoStore)
    }

    val locationPreferencesStore: LocationPreferencesStore by lazy {
        SharedPreferencesLocationPreferencesStore(appContext)
    }

    val osmSettings: StateFlow<OsmSettings>
        get() = locationPreferencesStore.settings

    val osmGeocodingClient: OsmGeocodingClient by lazy {
        NominatimGeocodingClient(
            transport = UrlConnectionOsmTransport(),
            settings = { locationPreferencesStore.getSettings() },
            userAgent = OsmPolicy.userAgent(
                appContext.packageManager.getPackageInfo(appContext.packageName, 0).versionName ?: "unknown"
            ),
            clock = clock
        )
    }

    val deviceLocationProvider: DeviceLocationProvider by lazy {
        AndroidDeviceLocationProvider(appContext)
    }

    val npuCapabilityDetector: NpuCapabilityDetector by lazy {
        val hardwareInfoProvider = AndroidDeviceHardwareInfoProvider(appContext)
        DefaultNpuCapabilityDetector(hardwareInfoProvider = hardwareInfoProvider::load)
    }

    val aiPreferencesStore: AiPreferencesStore by lazy {
        SharedPreferencesAiPreferencesStore(appContext)
    }

    val gemmaModelDownloader: GemmaModelDownloader by lazy {
        GemmaModelDownloader(
            modelsDirectory = GemmaModelDownloader.modelsDirectory(appContext),
            cacheDirectory = GemmaModelDownloader.cacheDirectory(appContext),
            preferencesStore = aiPreferencesStore,
            downloadClient = AndroidDownloadManagerClient(appContext),
            isMeteredNetwork = { GemmaModelDownloader.isActiveNetworkMetered(appContext) }
        )
    }

    private val npuLibsRootDirectory = NpuRuntimeLibraryDirectory.rootDirectory(appContext)

    private val gemmaEngineSession: GemmaEngineSession by lazy {
        GemmaEngineSession(
            npuCapabilityDetector = npuCapabilityDetector,
            downloader = gemmaModelDownloader,
            cacheDirectory = GemmaModelDownloader.cacheDirectory(appContext),
            backend = LiteRtLmPhotoInferenceBackend(
                nativeLibraryDir = appContext.applicationInfo.nativeLibraryDir.orEmpty(),
                npuLibsRootDirectory = npuLibsRootDirectory
            )
        )
    }

    val aiPromptStore: AiPromptStore by lazy {
        AssetAiPromptStore(appContext)
    }

    val photoAnalyzer: PhotoAnalyzer by lazy {
        GemmaPhotoAnalyzer(
            session = gemmaEngineSession,
            imagePreparer = AndroidPhotoImagePreparer(photoStore),
            promptStore = aiPromptStore
        )
    }

    val mealPlanAiParser: MealPlanAiParser by lazy {
        GemmaMealPlanParser(session = gemmaEngineSession, promptStore = aiPromptStore)
    }

    val shoppingListAiOrganizer: ShoppingListAiOrganizer by lazy {
        GemmaShoppingListOrganizer(session = gemmaEngineSession, promptStore = aiPromptStore)
    }

    val goalAiParser: GoalAiParser by lazy {
        GemmaGoalParser(session = gemmaEngineSession, promptStore = aiPromptStore)
    }

    val mealBalanceAiParser: MealBalanceAiParser by lazy {
        GemmaMealBalanceParser(session = gemmaEngineSession, promptStore = aiPromptStore)
    }

    val syncKeyManager: SyncKeyManager by lazy {
        SyncKeyManager.create(appContext)
    }

    val syncPreferencesStore: SyncPreferencesStore by lazy {
        SharedPreferencesSyncPreferencesStore(appContext)
    }

    val syncScheduler: SyncScheduler by lazy {
        SyncScheduler(
            preferencesStore = syncPreferencesStore,
            workBackend = WorkManagerSyncWorkBackend(appContext),
            runSyncCycle = { syncEngine.runSyncCycle() },
            scope = applicationScope,
            clock = clock
        )
    }

    val storage = EncryptedStorage(
        openDatabase = { database.openHelper.writableDatabase },
        loadPhotoKeys = { photoCipher.warmUp() },
        isDeviceLocked = {
            appContext.getSystemService(KeyguardManager::class.java)?.isDeviceLocked == true
        },
        wipe = {
            // Section 9.1 step 2: cancel all sync work before wiping keys & preferences.
            syncScheduler.cancelAll()
            synchronized(databaseLock) {
                databaseGraphInstance?.database?.close()
                databaseGraphInstance = null
            }
            appContext.deleteDatabase(MorselDatabase.DATABASE_NAME)
            databaseKeyProvider.destroy()
            photoKeysetSource.destroy()
            photoCipher.reset()
            syncKeyManager.destroy()
            syncPreferencesStore.clear()
            photosDirectory.value.deleteRecursively()
            npuLibsRootDirectory.value.deleteRecursively()
            mealReminderScheduler.cancelAllAndClear()
            signalsPreferencesStore.clear()
            autocompletePreferencesStore.clear()
            mealBalancePreferencesStore.clear()
            onboardingGateResolver.reset()
            locationPreferencesStore.clear()
            photoAnalyzer.unloadAndAwait()
            gemmaModelDownloader.clearAll()
        }
    )

    internal val startupCoordinator: AppStartupCoordinator by lazy {
        AppStartupCoordinator(
            ensureNotificationChannel = { MealReminderNotifications.ensureChannel(appContext) },
            hasEnabledReminders = { mealReminderStore.getSchedule().enabledCount > 0 },
            rescheduleReminders = { mealReminderScheduler.rescheduleAll() },
            checkStorage = { storage.check() },
            storageStatus = storage.status,
            resolveOnboardingGate = { onboardingGateResolver.resolve() },
            sweepAbandonedDrafts = { entryDraftRepository.sweepAbandonedDrafts() },
            getReferencedPhotoFileNames = { entryRepository.getAllReferencedPhotoFileNames() },
            sweepOrphanPhotos = { referenced -> photoStore.sweepOrphans(referenced) },
            pruneSignalEvents = { signalEventRepository.pruneIfDue() },
            sweepExpiredShoppingList = { shoppingListRepository.sweepExpiredList() },
            warmUpAutocomplete = {
                foodAutocompleteRepository.warmUp()
                mealBalanceEngine.warmUp()
            },
            initializeSyncSchedule = {
                val prefs = syncPreferencesStore.getPreferences()
                if (prefs.enabled) {
                    syncScheduler.refreshPeriodicSchedule(prefs)
                    syncScheduler.onAppForeground()
                }
            }
        )
    }

    fun toDependencies(): AppDependencies {
        val dbGraph = getOrCreateDatabaseGraph()
        return AppDependencies(
            entryRepository = dbGraph.entryRepository,
            entryDraftRepository = dbGraph.entryDraftRepository,
            savedPlaceRepository = dbGraph.savedPlaceRepository,
            plannedEntryRepository = dbGraph.plannedEntryRepository,
            signalEventRepository = dbGraph.signalEventRepository,
            shoppingListRepository = dbGraph.shoppingListRepository,
            goalRepository = dbGraph.goalRepository,
            foodAutocompleteRepository = dbGraph.foodAutocompleteRepository,
            autocompletePreferencesStore = autocompletePreferencesStore,
            mealBalanceEngine = mealBalanceEngine,
            mealBalancePreferencesStore = mealBalancePreferencesStore,
            mealBalanceOverrideRepository = dbGraph.mealBalanceOverrideRepository,
            onboardingPreferencesStore = onboardingPreferencesStore,
            onboardingGateResolver = onboardingGateResolver,
            signalsPreferencesStore = signalsPreferencesStore,
            signalEventCollector = signalEventCollector,
            photoStore = photoStore,
            hasCamera = hasCamera,
            imageLoader = imageLoader,
            geocodingClient = osmGeocodingClient,
            deviceLocationProvider = deviceLocationProvider,
            locationPreferencesStore = locationPreferencesStore,
            mealReminderStore = mealReminderStore,
            mealReminderScheduler = mealReminderScheduler,
            npuCapabilityDetector = npuCapabilityDetector,
            aiPreferencesStore = aiPreferencesStore,
            gemmaModelDownloader = gemmaModelDownloader,
            photoAnalyzer = photoAnalyzer,
            mealPlanAiParser = mealPlanAiParser,
            shoppingListAiOrganizer = shoppingListAiOrganizer,
            goalAiParser = goalAiParser,
            mealBalanceAiParser = mealBalanceAiParser,
            aiDownloadScope = applicationScope,
            showDeviceSync = (appContext.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0,
            syncPreferencesStore = syncPreferencesStore,
            syncKeyManager = syncKeyManager,
            syncEngine = dbGraph.syncEngine,
            syncScheduler = syncScheduler,
            syncPeerDao = dbGraph.database.syncPeerDao(),
            syncLocalStateDao = dbGraph.database.syncLocalStateDao(),
            syncBlobQueueDao = dbGraph.database.syncBlobQueueDao(),
            syncStorageFactory = { credentials -> WebDavSyncStorage.create(credentials, syncHttpClient) },
            deviceDisplayName = Build.MODEL?.takeIf { it.isNotBlank() } ?: "Android",
            clock = clock
        )
    }

    private companion object {
        const val TAG = "AppContainer"
    }
}
