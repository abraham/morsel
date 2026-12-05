package fyi.morsel

import android.util.Log
import fyi.morsel.data.EntryDraftRepository
import fyi.morsel.data.EntryRepository
import fyi.morsel.data.PlannedEntryRepository
import fyi.morsel.data.RoomTransactionRunner
import fyi.morsel.data.SavedPlaceRepository
import fyi.morsel.data.TransactionRunner
import fyi.morsel.data.autocomplete.AutocompletePreferencesStore
import fyi.morsel.data.autocomplete.FoodAutocompleteRepository
import fyi.morsel.data.autocomplete.RoomPersonalFoodHistorySource
import fyi.morsel.data.balance.MealBalanceOverrideRepository
import fyi.morsel.data.db.EntryDao
import fyi.morsel.data.db.GoalDao
import fyi.morsel.data.db.MealBalanceDao
import fyi.morsel.data.db.MorselDatabase
import fyi.morsel.data.db.PlannedEntryDao
import fyi.morsel.data.db.SavedMealDao
import fyi.morsel.data.db.SavedPlaceDao
import fyi.morsel.data.db.SyncBlobQueueDao
import fyi.morsel.data.db.SyncBucketStateDao
import fyi.morsel.data.db.SyncLocalStateDao
import fyi.morsel.data.db.SyncOwnSegmentDao
import fyi.morsel.data.db.SyncPeerDao
import fyi.morsel.data.db.SyncRecordDao
import fyi.morsel.data.goals.GoalRepository
import fyi.morsel.data.meals.SavedMealRepository
import fyi.morsel.data.notifications.MealReminderSlot
import fyi.morsel.data.parser.FoodCatalogRegistry
import fyi.morsel.data.photo.PhotoStore
import fyi.morsel.data.shopping.ShoppingListRepository
import fyi.morsel.data.signals.SignalEventRepository
import fyi.morsel.data.sync.PersistentHlcClock
import fyi.morsel.data.sync.SyncBlobTransferManager
import fyi.morsel.data.sync.SyncEngine
import fyi.morsel.data.sync.SyncGarbageCollector
import fyi.morsel.data.sync.SyncKeyManager
import fyi.morsel.data.sync.SyncPreferencesStore
import fyi.morsel.data.sync.SyncProjector
import fyi.morsel.data.sync.SyncPublisher
import fyi.morsel.data.sync.SyncPuller
import fyi.morsel.data.sync.SyncRecordWriter
import fyi.morsel.data.sync.SyncSeeder
import fyi.morsel.data.sync.SyncStorage
import fyi.morsel.data.sync.SyncWebDavCredentials
import java.time.Clock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

internal class SyncGraph(
    val syncRecordWriter: SyncRecordWriter,
    val syncProjector: SyncProjector,
    val syncSeeder: SyncSeeder,
    val syncPublisher: SyncPublisher,
    val syncPuller: SyncPuller,
    val syncBlobTransferManager: SyncBlobTransferManager,
    val syncGarbageCollector: SyncGarbageCollector,
    val syncEngine: SyncEngine
)

/**
 * All database-bound repositories share one lifecycle with [MorselDatabase] so a storage reset
 * discards and recreates them together, never leaving a stale closed Room connection cached.
 */
internal class DatabaseGraph(
    val database: MorselDatabase,
    val entryRepository: EntryRepository,
    val entryDraftRepository: EntryDraftRepository,
    val savedPlaceRepository: SavedPlaceRepository,
    val savedMealRepository: SavedMealRepository,
    val plannedEntryRepository: PlannedEntryRepository,
    val signalEventRepository: SignalEventRepository,
    val shoppingListRepository: ShoppingListRepository,
    val goalRepository: GoalRepository,
    val foodAutocompleteRepository: FoodAutocompleteRepository,
    val mealBalanceOverrideRepository: MealBalanceOverrideRepository,
    val syncGraph: SyncGraph
) {
    val syncEngine: SyncEngine
        get() = syncGraph.syncEngine
}

@Suppress("LongParameterList")
internal class DatabaseGraphFactory(
    private val databaseFactory: () -> MorselDatabase,
    private val applicationScope: CoroutineScope,
    private val clock: Clock,
    private val photoStoreProvider: () -> PhotoStore,
    private val foodCatalogRegistryProvider: () -> FoodCatalogRegistry,
    private val autocompletePreferencesStoreProvider: () -> AutocompletePreferencesStore,
    private val syncKeyManagerProvider: () -> SyncKeyManager,
    private val syncPreferencesStoreProvider: () -> SyncPreferencesStore,
    private val storageFactory: (SyncWebDavCredentials) -> SyncStorage,
    private val deviceDisplayNameProvider: () -> String,
    private val isStorageReady: () -> Boolean,
    private val isDeviceLocked: () -> Boolean,
    private val isNetworkMetered: () -> Boolean,
    private val onLocalSyncMutation: () -> Unit,
    private val onSyncDisabled: () -> Unit,
    private val rescheduleReminders: suspend () -> Unit,
    private val dismissReminderNotification: suspend (MealReminderSlot) -> Unit,
    private val revokeOAuthGrant: suspend (SyncWebDavCredentials) -> Unit = {},
    private val logWarning: (String, Exception) -> Unit = { msg, e -> Log.w(TAG, msg, e) }
) {
    fun create(): DatabaseGraph {
        val db = databaseFactory()
        val transactionRunner = RoomTransactionRunner(db)
        val syncGraph = createSyncGraph(
            syncRecordDao = db.syncRecordDao(),
            syncBucketStateDao = db.syncBucketStateDao(),
            syncOwnSegmentDao = db.syncOwnSegmentDao(),
            syncLocalStateDao = db.syncLocalStateDao(),
            syncPeerDao = db.syncPeerDao(),
            syncBlobQueueDao = db.syncBlobQueueDao(),
            entryDao = db.entryDao(),
            plannedEntryDao = db.plannedEntryDao(),
            savedPlaceDao = db.savedPlaceDao(),
            goalDao = db.goalDao(),
            mealBalanceDao = db.mealBalanceDao(),
            transactionRunner = transactionRunner,
            savedMealDao = db.savedMealDao()
        )

        val entries = EntryRepository(
            entryDao = db.entryDao(),
            transactionRunner = transactionRunner,
            clock = clock,
            onFoodItemsChanged = {
                launchReminderUpdate("Failed to update meal reminders after food log change") {
                    rescheduleReminders()
                }
            },
            entryDraftDao = db.entryDraftDao(),
            plannedEntryDao = db.plannedEntryDao(),
            onSlotLoggedToday = { slot ->
                launchReminderUpdate("Failed to dismiss meal reminder notification for ${slot.name}") {
                    dismissReminderNotification(MealReminderSlot.fromEntrySlot(slot))
                }
            },
            syncRecordWriter = syncGraph.syncRecordWriter,
            photoBlobIdResolver = { fileName ->
                val keys = syncKeyManagerProvider().withBundle { it.deriveVaultKeys() }
                    ?: return@EntryRepository null
                keys.use { syncGraph.syncBlobTransferManager.computeBlobId(fileName, it) }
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
            syncRecordWriter = syncGraph.syncRecordWriter
        )
        val savedMeals = SavedMealRepository(
            savedMealDao = db.savedMealDao(),
            foodHistoryDao = db.foodHistoryDao(),
            transactionRunner = transactionRunner,
            clock = clock,
            syncRecordWriter = syncGraph.syncRecordWriter
        )
        val planned = PlannedEntryRepository(
            plannedEntryDao = db.plannedEntryDao(),
            entryRepository = entries,
            transactionRunner = transactionRunner,
            clock = clock,
            onPlannedSlotLogged = { slot ->
                launchReminderUpdate("Failed to dismiss meal reminder notification for ${slot.name}") {
                    dismissReminderNotification(MealReminderSlot.fromEntrySlot(slot))
                }
            },
            syncRecordWriter = syncGraph.syncRecordWriter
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
            syncRecordWriter = syncGraph.syncRecordWriter
        )
        val foodAutocomplete = FoodAutocompleteRepository(
            personalHistorySource = RoomPersonalFoodHistorySource(
                foodHistoryDao = db.foodHistoryDao(),
                isStorageReady = isStorageReady
            ),
            catalogRegistry = foodCatalogRegistryProvider(),
            preferencesStore = autocompletePreferencesStoreProvider(),
            clock = clock,
            savedMealsProvider = {
                if (isStorageReady()) savedMeals.observeSavedMeals() else kotlinx.coroutines.flow.flowOf(emptyList())
            }
        )
        val mealBalanceOverrides = MealBalanceOverrideRepository(
            mealBalanceDao = db.mealBalanceDao(),
            transactionRunner = transactionRunner,
            clock = clock,
            syncRecordWriter = syncGraph.syncRecordWriter,
            itemUuidById = { itemId -> db.entryDao().getItemById(itemId)?.uuid },
            plannedItemUuidById = { plannedItemId -> db.plannedEntryDao().getPlannedEntryItemById(plannedItemId)?.uuid }
        )
        return DatabaseGraph(
            database = db,
            entryRepository = entries,
            entryDraftRepository = drafts,
            savedPlaceRepository = places,
            savedMealRepository = savedMeals,
            plannedEntryRepository = planned,
            signalEventRepository = signalEvents,
            shoppingListRepository = shoppingList,
            goalRepository = goals,
            foodAutocompleteRepository = foodAutocomplete,
            mealBalanceOverrideRepository = mealBalanceOverrides,
            syncGraph = syncGraph
        )
    }

    @Suppress("LongParameterList")
    internal fun createSyncGraph(
        syncRecordDao: SyncRecordDao,
        syncBucketStateDao: SyncBucketStateDao,
        syncOwnSegmentDao: SyncOwnSegmentDao,
        syncLocalStateDao: SyncLocalStateDao,
        syncPeerDao: SyncPeerDao,
        syncBlobQueueDao: SyncBlobQueueDao,
        entryDao: EntryDao,
        plannedEntryDao: PlannedEntryDao,
        savedPlaceDao: SavedPlaceDao,
        goalDao: GoalDao,
        mealBalanceDao: MealBalanceDao,
        transactionRunner: TransactionRunner,
        savedMealDao: SavedMealDao? = null
    ): SyncGraph {
        val syncPreferencesStore = syncPreferencesStoreProvider()
        val syncKeyManager = syncKeyManagerProvider()
        val photoStore = photoStoreProvider()
        val syncHlcClock = PersistentHlcClock(syncLocalStateDao, clock)

        val syncRecordWriter = SyncRecordWriter(
            syncRecordDao = syncRecordDao,
            syncBucketStateDao = syncBucketStateDao,
            hlcClock = syncHlcClock,
            isSyncEnabled = { syncPreferencesStore.preferences.value.enabled },
            selfDeviceIdProvider = { syncKeyManager.withBundle { it.deviceId } },
            onLocalMutation = onLocalSyncMutation,
            syncBlobQueueDao = syncBlobQueueDao
        )
        val syncBlobTransferManager = SyncBlobTransferManager(
            syncBlobQueueDao = syncBlobQueueDao,
            entryDao = entryDao,
            photoStore = photoStore,
            preferencesStore = syncPreferencesStore,
            transactionRunner = transactionRunner,
            isNetworkMetered = isNetworkMetered,
            clock = clock
        )
        val syncGarbageCollector = SyncGarbageCollector(
            syncOwnSegmentDao = syncOwnSegmentDao,
            syncPeerDao = syncPeerDao,
            syncRecordDao = syncRecordDao,
            syncBlobQueueDao = syncBlobQueueDao,
            preferencesStore = syncPreferencesStore,
            clock = clock
        )
        val syncProjector = SyncProjector(
            syncRecordDao = syncRecordDao,
            entryDao = entryDao,
            plannedEntryDao = plannedEntryDao,
            savedPlaceDao = savedPlaceDao,
            goalDao = goalDao,
            mealBalanceDao = mealBalanceDao,
            savedMealDao = savedMealDao
        )
        val syncSeeder = SyncSeeder(
            syncRecordDao = syncRecordDao,
            syncBucketStateDao = syncBucketStateDao,
            syncBlobQueueDao = syncBlobQueueDao,
            hlcClock = syncHlcClock,
            projector = syncProjector,
            entryDao = entryDao,
            savedPlaceDao = savedPlaceDao,
            plannedEntryDao = plannedEntryDao,
            goalDao = goalDao,
            mealBalanceDao = mealBalanceDao,
            isSyncEnabled = { syncPreferencesStore.preferences.value.enabled },
            savedMealDao = savedMealDao
        )
        val syncPublisher = SyncPublisher(
            syncRecordDao = syncRecordDao,
            syncBucketStateDao = syncBucketStateDao,
            syncOwnSegmentDao = syncOwnSegmentDao,
            syncLocalStateDao = syncLocalStateDao,
            syncPeerDao = syncPeerDao,
            transactionRunner = transactionRunner,
            clock = clock
        )
        val onDataProjected: () -> Unit = {
            launchReminderUpdate("Failed to update meal reminders after sync projection") {
                rescheduleReminders()
            }
        }
        val syncPuller = SyncPuller(
            syncRecordDao = syncRecordDao,
            syncBucketStateDao = syncBucketStateDao,
            syncPeerDao = syncPeerDao,
            syncBlobQueueDao = syncBlobQueueDao,
            hlcClock = syncHlcClock,
            projector = syncProjector,
            transactionRunner = transactionRunner,
            clock = clock,
            onPhotoFilesRemoved = { fileNames -> photoStore.deletePhotos(fileNames) },
            onDataProjected = onDataProjected
        )
        val syncEngine = SyncEngine(
            keyManager = syncKeyManager,
            preferencesStore = syncPreferencesStore,
            seeder = syncSeeder,
            puller = syncPuller,
            publisher = syncPublisher,
            projector = syncProjector,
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
            transactionRunner = transactionRunner,
            storageFactory = storageFactory,
            deviceDisplayNameProvider = deviceDisplayNameProvider,
            isStorageReady = isStorageReady,
            isDeviceLocked = isDeviceLocked,
            photoBlobIdResolver = { fileName, keys -> syncBlobTransferManager.computeBlobId(fileName, keys) },
            onPhotoFilesRemoved = { fileNames -> photoStore.deletePhotos(fileNames) },
            onDataProjected = onDataProjected,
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
            onSyncDisabled = onSyncDisabled,
            savedMealDao = savedMealDao,
            revokeOAuthGrant = revokeOAuthGrant
        )
        return SyncGraph(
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

    private fun launchReminderUpdate(failureMessage: String, block: suspend () -> Unit) {
        applicationScope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logWarning(failureMessage, e)
            }
        }
    }

    private companion object {
        const val TAG = "DatabaseGraphFactory"
    }
}
