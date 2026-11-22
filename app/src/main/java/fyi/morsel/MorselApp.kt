package fyi.morsel

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLocale
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import coil3.ImageLoader
import fyi.morsel.data.ItemRepository
import fyi.morsel.data.ItemType
import fyi.morsel.data.LogItem
import fyi.morsel.data.location.DeviceLocationProvider
import fyi.morsel.data.notifications.InMemoryMealReminderStore
import fyi.morsel.data.notifications.MealReminderNotifications
import fyi.morsel.data.notifications.MealReminderScheduler
import fyi.morsel.data.notifications.MealReminderStore
import fyi.morsel.data.osm.OsmGeocodingClient
import fyi.morsel.data.photo.PhotoStore
import fyi.morsel.ui.capture.CaptureScreen
import fyi.morsel.ui.capture.CaptureViewModel
import fyi.morsel.ui.common.SystemTimeChangedEffect
import fyi.morsel.ui.editor.EditorEvent
import fyi.morsel.ui.editor.EditorScreen
import fyi.morsel.ui.editor.EditorViewModel
import fyi.morsel.ui.location.LocationPickerSheet
import fyi.morsel.ui.location.LocationPickerViewModel
import fyi.morsel.ui.log.LogScreen
import fyi.morsel.ui.log.LogViewModel
import fyi.morsel.ui.settings.MealNotificationsScreen
import fyi.morsel.ui.settings.MealNotificationsViewModel
import fyi.morsel.ui.settings.SettingsScreen
import fyi.morsel.ui.settings.openAppNotificationSettings
import fyi.morsel.ui.settings.openExactAlarmSettings
import java.time.Clock
import java.time.ZoneId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable

@Serializable
data object LogRoute

@Serializable
data class CaptureRoute(
    val itemType: ItemType = ItemType.FOOD,
    val maxPhotos: Int = ItemRepository.MAX_PHOTOS_PER_ITEM,
    val returnToEditor: Boolean = false
)

@Serializable
data class EditorRoute(
    val itemId: Long? = null,
    val initialItemType: ItemType = ItemType.FOOD,
    val initialPhotoFileNames: List<String> = emptyList()
)

@Serializable
data object SettingsRoute

@Serializable
data object MealNotificationsRoute

private const val CAPTURED_PHOTOS_RESULT_KEY = "captured_photos_result"

/**
 * Holds the editor → log undo handoff in memory across configuration changes without serializing
 * plaintext item content into Android IPC Bundles.
 */
internal class PendingDeleteViewModel : ViewModel() {
    private val _pendingDeletedItem = MutableStateFlow<LogItem?>(null)
    val pendingDeletedItem: StateFlow<LogItem?> = _pendingDeletedItem.asStateFlow()

    fun setPending(item: LogItem) {
        _pendingDeletedItem.value = item
    }

    fun consume(): LogItem? = _pendingDeletedItem.value.also { _pendingDeletedItem.value = null }
}

@Composable
fun MorselApp(
    itemRepository: ItemRepository,
    modifier: Modifier = Modifier,
    photoStore: PhotoStore? = null,
    imageLoader: ImageLoader? = null,
    // Null hides place search (e.g. in tests); offline-only mode is enforced by the client itself.
    geocodingClient: OsmGeocodingClient? = null,
    deviceLocationProvider: DeviceLocationProvider? = null,
    mealReminderStore: MealReminderStore = remember { InMemoryMealReminderStore() },
    mealReminderScheduler: MealReminderScheduler? = null,
    logFoodTrigger: Int = 0,
    onLogFoodTriggerConsumed: () -> Unit = {},
    clock: Clock = Clock.systemUTC(),
    // Null follows the device time zone, including changes while the app is running.
    fixedZoneId: ZoneId? = null
) {
    val navController = rememberNavController()
    val pendingDeleteViewModel: PendingDeleteViewModel = viewModel()
    val pendingDeletedItem by pendingDeleteViewModel.pendingDeletedItem.collectAsStateWithLifecycle()

    LaunchedEffect(logFoodTrigger) {
        if (logFoodTrigger <= 0) return@LaunchedEffect
        onLogFoodTriggerConsumed()
        val currentDestination = navController.currentBackStackEntry?.destination
        val canOpenLogFood = currentDestination == null ||
            currentDestination.hasRoute<LogRoute>() ||
            currentDestination.hasRoute<SettingsRoute>() ||
            currentDestination.hasRoute<MealNotificationsRoute>()
        if (!canOpenLogFood) return@LaunchedEffect

        if (photoStore != null) {
            navController.navigate(
                CaptureRoute(
                    itemType = ItemType.FOOD,
                    maxPhotos = ItemRepository.MAX_PHOTOS_PER_ITEM,
                    returnToEditor = false
                )
            ) {
                popUpTo<LogRoute> { inclusive = false }
            }
        } else {
            navController.navigate(EditorRoute(itemId = null, initialItemType = ItemType.FOOD)) {
                popUpTo<LogRoute> { inclusive = false }
            }
        }
    }

    var systemZoneId by remember { mutableStateOf(ZoneId.systemDefault()) }
    var timeRevision by remember { mutableIntStateOf(0) }
    if (fixedZoneId == null) {
        SystemTimeChangedEffect {
            systemZoneId = ZoneId.systemDefault()
            timeRevision += 1
        }
    }
    val zoneId = fixedZoneId ?: systemZoneId

    NavHost(
        navController = navController,
        startDestination = LogRoute,
        modifier = modifier
    ) {
        composable<LogRoute> {
            val locale = LocalLocale.current.platformLocale
            val viewModel: LogViewModel = viewModel(
                factory = LogViewModel.factory(
                    itemRepository = itemRepository,
                    clock = clock,
                    zoneId = zoneId,
                    locale = locale,
                    onFinalizeDelete = { deletedItem ->
                        photoStore?.deletePhotos(deletedItem.photos.map { it.fileName })
                    }
                )
            )
            val uiState by viewModel.uiState.collectAsStateWithLifecycle()

            LaunchedEffect(viewModel, zoneId, locale, timeRevision) {
                viewModel.onTimeChanged(zoneId = zoneId, locale = locale)
            }

            LaunchedEffect(pendingDeletedItem) {
                if (pendingDeletedItem == null) return@LaunchedEffect
                val deleted = pendingDeleteViewModel.consume() ?: return@LaunchedEffect
                viewModel.onItemDeletedExternally(deleted)
            }

            LogScreen(
                uiState = uiState,
                zoneId = zoneId,
                imageLoader = imageLoader,
                onAddFood = {
                    if (photoStore != null) {
                        navController.navigate(
                            CaptureRoute(
                                itemType = ItemType.FOOD,
                                maxPhotos = ItemRepository.MAX_PHOTOS_PER_ITEM,
                                returnToEditor = false
                            )
                        )
                    } else {
                        navController.navigate(EditorRoute(itemId = null, initialItemType = ItemType.FOOD))
                    }
                },
                onAddDrink = {
                    navController.navigate(EditorRoute(itemId = null, initialItemType = ItemType.DRINK))
                },
                onFilterChange = viewModel::onFilterChange,
                onZoomLevelChange = { level, focalDate, focalFraction ->
                    viewModel.onZoomLevelChange(level = level, focalDate = focalDate, focalFraction = focalFraction)
                },
                onAnchorDateChange = viewModel::onAnchorDateChange,
                onOpenDateInDayView = viewModel::onOpenDateInDayView,
                onJumpToToday = viewModel::onJumpToToday,
                onOpenSettings = {
                    navController.navigate(SettingsRoute) {
                        launchSingleTop = true
                    }
                },
                onItemClick = { itemId -> navController.navigate(EditorRoute(itemId = itemId)) },
                onDeleteItem = viewModel::deleteItem,
                onUndoDelete = viewModel::undoDelete,
                onDismissUndo = viewModel::dismissUndo
            )
        }

        composable<CaptureRoute> { backStackEntry ->
            val route = backStackEntry.toRoute<CaptureRoute>()
            val store = photoStore
            if (store == null) {
                LaunchedEffect(Unit) { navController.popBackStack() }
                return@composable
            }

            val viewModel: CaptureViewModel = viewModel(
                factory = CaptureViewModel.factory(
                    photoStore = store,
                    maxPhotos = route.maxPhotos
                )
            )
            val uiState by viewModel.uiState.collectAsStateWithLifecycle()

            CaptureScreen(
                uiState = uiState,
                imageLoader = imageLoader,
                returnToEditor = route.returnToEditor,
                itemType = route.itemType,
                onCaptureStarted = viewModel::onCaptureStarted,
                onCapturedJpeg = viewModel::importCapturedJpeg,
                onCaptureFailed = viewModel::onCaptureFailed,
                onImportUris = { uris ->
                    viewModel.importFromPicker(uris)
                },
                onRemovePhoto = viewModel::removePhoto,
                onSkip = {
                    viewModel.discardCapturedPhotos()
                    navController.navigate(EditorRoute(itemId = null, initialItemType = route.itemType)) {
                        popUpTo<CaptureRoute> { inclusive = true }
                    }
                },
                onNext = { fileNames ->
                    if (route.returnToEditor) {
                        navController.previousBackStackEntry
                            ?.savedStateHandle
                            ?.set(CAPTURED_PHOTOS_RESULT_KEY, ArrayList(fileNames))
                        navController.popBackStack()
                    } else {
                        navController.navigate(
                            EditorRoute(
                                itemId = null,
                                initialItemType = route.itemType,
                                initialPhotoFileNames = fileNames
                            )
                        ) {
                            popUpTo<CaptureRoute> { inclusive = true }
                        }
                    }
                },
                onCancel = {
                    viewModel.discardCapturedPhotos()
                    navController.popBackStack()
                }
            )
        }

        composable<EditorRoute> { backStackEntry ->
            val route = backStackEntry.toRoute<EditorRoute>()
            val viewModel: EditorViewModel = viewModel(
                factory = EditorViewModel.factory(
                    itemId = route.itemId,
                    initialItemType = route.initialItemType,
                    itemRepository = itemRepository,
                    photoStore = photoStore,
                    initialPhotoFileNames = route.initialPhotoFileNames,
                    clock = clock
                )
            )
            val uiState by viewModel.uiState.collectAsStateWithLifecycle()
            var showLocationPicker by rememberSaveable { mutableStateOf(false) }

            val returnedPhotosFlow = remember(backStackEntry) {
                backStackEntry.savedStateHandle.getStateFlow<ArrayList<String>?>(
                    CAPTURED_PHOTOS_RESULT_KEY,
                    null
                )
            }
            val returnedPhotos by returnedPhotosFlow.collectAsStateWithLifecycle()
            LaunchedEffect(returnedPhotos) {
                val added = returnedPhotos ?: return@LaunchedEffect
                backStackEntry.savedStateHandle[CAPTURED_PHOTOS_RESULT_KEY] = null
                viewModel.onPhotosAdded(added)
            }

            LaunchedEffect(viewModel) {
                viewModel.events.collect { event ->
                    when (event) {
                        EditorEvent.Saved,
                        EditorEvent.NotFound -> navController.popBackStack()

                        is EditorEvent.Deleted -> {
                            pendingDeleteViewModel.setPending(event.item)
                            navController.popBackStack()
                        }
                    }
                }
            }

            EditorScreen(
                uiState = uiState,
                clock = clock,
                zoneId = zoneId,
                imageLoader = imageLoader,
                canAddFromCamera = photoStore != null,
                onItemTypeChange = viewModel::onItemTypeChange,
                onDescriptionChange = viewModel::onDescriptionChange,
                onConsumedAtChange = viewModel::onConsumedAtChange,
                onAddFromCamera = { remainingSlots ->
                    navController.navigate(
                        CaptureRoute(
                            itemType = uiState.itemType,
                            maxPhotos = remainingSlots,
                            returnToEditor = true
                        )
                    )
                },
                onAddFromGallery = { uris ->
                    viewModel.importPhotosFromPicker(uris)
                },
                onRemovePhoto = viewModel::onRemovePhoto,
                onEditLocation = { showLocationPicker = true },
                onRemoveLocation = { viewModel.onLocationChange(null) },
                onSave = viewModel::save,
                onDelete = viewModel::delete,
                onDiscardAndNavigateBack = {
                    viewModel.discardDraft()
                    navController.popBackStack()
                }
            )

            if (showLocationPicker) {
                // Scoped to this editor entry, so it's created on first open and dropped with the editor.
                val pickerViewModel: LocationPickerViewModel = viewModel(
                    factory = LocationPickerViewModel.factory(
                        itemRepository = itemRepository,
                        geocodingClient = geocodingClient,
                        deviceLocationProvider = deviceLocationProvider
                    )
                )
                val pickerState by pickerViewModel.uiState.collectAsStateWithLifecycle()
                LocationPickerSheet(
                    uiState = pickerState,
                    isChangingLocation = uiState.location != null,
                    onQueryChange = pickerViewModel::onQueryChange,
                    onSearch = pickerViewModel::search,
                    onUseCurrentLocation = pickerViewModel::useCurrentLocation,
                    onLocationPermissionDenied = pickerViewModel::onLocationPermissionDenied,
                    onToggleSaved = pickerViewModel::toggleSaved,
                    onSelect = viewModel::onLocationChange,
                    onDismiss = { showLocationPicker = false }
                )
            }
        }

        composable<SettingsRoute> {
            val context = LocalContext.current
            val lifecycleOwner = LocalLifecycleOwner.current
            val schedule by mealReminderStore.schedule.collectAsStateWithLifecycle()
            var notificationsAllowed by remember(context) {
                mutableStateOf(MealReminderNotifications.areNotificationsEnabled(context))
            }

            LaunchedEffect(mealReminderStore) {
                mealReminderStore.getSchedule()
            }

            DisposableEffect(lifecycleOwner, context) {
                val observer = LifecycleEventObserver { _, event ->
                    if (event == Lifecycle.Event.ON_RESUME) {
                        notificationsAllowed = MealReminderNotifications.areNotificationsEnabled(context)
                    }
                }
                lifecycleOwner.lifecycle.addObserver(observer)
                onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
            }

            SettingsScreen(
                enabledReminderCount = schedule.enabledCount,
                notificationsBlocked = !notificationsAllowed,
                onOpenMealNotifications = {
                    navController.navigate(MealNotificationsRoute) {
                        launchSingleTop = true
                    }
                },
                onNavigateBack = { navController.popBackStack() }
            )
        }

        composable<MealNotificationsRoute> {
            val context = LocalContext.current
            LaunchedEffect(context) {
                withContext(Dispatchers.IO) {
                    MealReminderNotifications.ensureChannel(context)
                }
            }
            val viewModel: MealNotificationsViewModel = viewModel(
                factory = MealNotificationsViewModel.factory(
                    store = mealReminderStore,
                    scheduler = mealReminderScheduler,
                    initialNotificationsAllowed = MealReminderNotifications.areNotificationsEnabled(context),
                    initialExactAlarmsAllowed = mealReminderScheduler?.canScheduleExactAlarms()
                        ?: (
                            context.getSystemService(android.app.AlarmManager::class.java)
                                ?.canScheduleExactAlarms() == true
                            )
                )
            )
            val uiState by viewModel.uiState.collectAsStateWithLifecycle()

            MealNotificationsScreen(
                uiState = uiState,
                onToggleSlot = viewModel::onToggleSlot,
                onPermissionResult = viewModel::onNotificationPermissionResult,
                onChangeTime = viewModel::onChangeTime,
                onRefreshSystemState = viewModel::onSystemStateRefreshed,
                onOpenNotificationSettings = { openAppNotificationSettings(context) },
                onOpenExactAlarmSettings = { openExactAlarmSettings(context) },
                onNavigateBack = { navController.popBackStack() }
            )
        }
    }
}
