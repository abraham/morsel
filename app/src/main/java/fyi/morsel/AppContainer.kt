package fyi.morsel

import android.content.Context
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
import fyi.morsel.data.ai.AndroidDeviceHardwareInfoProvider
import fyi.morsel.data.ai.AndroidDownloadManagerClient
import fyi.morsel.data.ai.AndroidPhotoImagePreparer
import fyi.morsel.data.ai.DefaultNpuCapabilityDetector
import fyi.morsel.data.ai.GemmaEngineSession
import fyi.morsel.data.ai.GemmaMealPlanParser
import fyi.morsel.data.ai.GemmaModelDownloader
import fyi.morsel.data.ai.GemmaPhotoAnalyzer
import fyi.morsel.data.ai.LiteRtLmPhotoInferenceBackend
import fyi.morsel.data.ai.MealPlanAiParser
import fyi.morsel.data.ai.NpuCapabilityDetector
import fyi.morsel.data.ai.NpuRuntimeLibraryDirectory
import fyi.morsel.data.ai.PhotoAnalyzer
import fyi.morsel.data.ai.SharedPreferencesAiPreferencesStore
import fyi.morsel.data.db.DatabaseKeyProvider
import fyi.morsel.data.db.MorselDatabase
import fyi.morsel.data.location.AndroidDeviceLocationProvider
import fyi.morsel.data.location.DeviceLocationProvider
import fyi.morsel.data.notifications.AndroidMealAlarmClient
import fyi.morsel.data.notifications.MealReminderScheduler
import fyi.morsel.data.notifications.MealReminderStore
import fyi.morsel.data.notifications.SharedPreferencesMealReminderStore
import fyi.morsel.data.osm.NominatimGeocodingClient
import fyi.morsel.data.osm.OsmGeocodingClient
import fyi.morsel.data.osm.OsmPolicy
import fyi.morsel.data.osm.OsmSettings
import fyi.morsel.data.osm.UrlConnectionOsmTransport
import fyi.morsel.data.photo.MorselImageLoader
import fyi.morsel.data.photo.PhotoStore
import fyi.morsel.data.photo.TinkStreamingPhotoCipher
import fyi.morsel.data.photo.WrappedPhotoKeysetSource
import java.time.Clock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

class AppContainer(context: Context, val clock: Clock = Clock.systemUTC()) {
    private val appContext = context.applicationContext

    /** Process-lifetime scope for work that must outlive any single screen. */
    val applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val photosDirectory = PhotoStore.photosDirectory(appContext)

    private val databaseKeyProvider: DatabaseKeyProvider by lazy {
        DatabaseKeyProvider.create(appContext)
    }

    private val databaseLock = Any()
    private var databaseInstance: MorselDatabase? = null

    // Recreated after a storage reset: Room can't keep using a connection that was closed underneath it.
    val database: MorselDatabase
        get() = synchronized(databaseLock) {
            databaseInstance ?: MorselDatabase.create(appContext, databaseKeyProvider).also { databaseInstance = it }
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

    val entryRepository: EntryRepository by lazy {
        EntryRepository(
            entryDao = database.entryDao(),
            transactionRunner = RoomTransactionRunner(database),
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
            entryDraftDao = database.entryDraftDao()
        )
    }

    val entryDraftRepository: EntryDraftRepository by lazy {
        EntryDraftRepository(
            entryDraftDao = database.entryDraftDao(),
            transactionRunner = RoomTransactionRunner(database),
            clock = clock,
            externalScope = applicationScope
        )
    }

    val savedPlaceRepository: SavedPlaceRepository by lazy {
        SavedPlaceRepository(
            savedPlaceDao = database.savedPlaceDao(),
            transactionRunner = RoomTransactionRunner(database),
            clock = clock
        )
    }

    val plannedEntryRepository: PlannedEntryRepository by lazy {
        PlannedEntryRepository(
            plannedEntryDao = database.plannedEntryDao(),
            entryRepository = entryRepository,
            transactionRunner = RoomTransactionRunner(database),
            clock = clock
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

    val imageLoader: ImageLoader by lazy {
        MorselImageLoader.create(appContext, photoStore)
    }

    // In memory until there's a settings screen; defaults allow lookups against public Nominatim.
    val osmSettings = MutableStateFlow(OsmSettings())

    val osmGeocodingClient: OsmGeocodingClient by lazy {
        NominatimGeocodingClient(
            transport = UrlConnectionOsmTransport(),
            settings = { osmSettings.value },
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

    val photoAnalyzer: PhotoAnalyzer by lazy {
        GemmaPhotoAnalyzer(
            session = gemmaEngineSession,
            imagePreparer = AndroidPhotoImagePreparer(photoStore)
        )
    }

    val mealPlanAiParser: MealPlanAiParser by lazy {
        GemmaMealPlanParser(session = gemmaEngineSession)
    }

    val storage = EncryptedStorage(
        openDatabase = { database.openHelper.writableDatabase },
        loadPhotoKeys = { photoCipher.warmUp() },
        // Nothing else has used the database or photos yet: screens and cleanup only start once storage is Ready.
        wipe = {
            synchronized(databaseLock) {
                databaseInstance?.close()
                databaseInstance = null
            }
            appContext.deleteDatabase(MorselDatabase.DATABASE_NAME)
            databaseKeyProvider.destroy()
            photoKeysetSource.destroy()
            photoCipher.reset()
            photosDirectory.value.deleteRecursively()
            npuLibsRootDirectory.value.deleteRecursively()
            runBlocking {
                mealReminderScheduler.cancelAllAndClear()
                photoAnalyzer.unloadAndAwait()
                gemmaModelDownloader.clearAll()
            }
        }
    )

    fun toDependencies(): AppDependencies = AppDependencies(
        entryRepository = entryRepository,
        entryDraftRepository = entryDraftRepository,
        savedPlaceRepository = savedPlaceRepository,
        plannedEntryRepository = plannedEntryRepository,
        photoStore = photoStore,
        imageLoader = imageLoader,
        geocodingClient = osmGeocodingClient,
        deviceLocationProvider = deviceLocationProvider,
        mealReminderStore = mealReminderStore,
        mealReminderScheduler = mealReminderScheduler,
        npuCapabilityDetector = npuCapabilityDetector,
        aiPreferencesStore = aiPreferencesStore,
        gemmaModelDownloader = gemmaModelDownloader,
        photoAnalyzer = photoAnalyzer,
        mealPlanAiParser = mealPlanAiParser,
        aiDownloadScope = applicationScope,
        clock = clock
    )

    private companion object {
        const val TAG = "AppContainer"
    }
}
