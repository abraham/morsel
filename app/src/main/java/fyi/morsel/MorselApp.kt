package fyi.morsel

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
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
import fyi.morsel.data.EntryRepository
import fyi.morsel.data.EntrySlot
import fyi.morsel.data.ItemType
import fyi.morsel.data.LogEntry
import fyi.morsel.data.PlannedEntry
import fyi.morsel.data.PlannedEntryRepository
import fyi.morsel.data.PlannedEntryStatus
import fyi.morsel.data.ai.AiModelCatalog
import fyi.morsel.data.ai.AiPreferencesStore
import fyi.morsel.data.ai.GemmaModelDownloader
import fyi.morsel.data.ai.InMemoryAiPreferencesStore
import fyi.morsel.data.ai.MealPlanAiParser
import fyi.morsel.data.ai.ModelDownloadState
import fyi.morsel.data.ai.NpuCapability
import fyi.morsel.data.ai.NpuCapabilityDetector
import fyi.morsel.data.ai.PhotoAnalyzer
import fyi.morsel.data.ai.UnsupportedReason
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
import fyi.morsel.ui.editor.PlannedEntryBannerUiState
import fyi.morsel.ui.location.LocationPickerSheet
import fyi.morsel.ui.location.LocationPickerViewModel
import fyi.morsel.ui.log.LogScreen
import fyi.morsel.ui.log.LogViewModel
import fyi.morsel.ui.plan.PlanMealEvent
import fyi.morsel.ui.plan.PlanMealScreen
import fyi.morsel.ui.plan.PlanMealViewModel
import fyi.morsel.ui.settings.AiSettingsScreen
import fyi.morsel.ui.settings.AiSettingsViewModel
import fyi.morsel.ui.settings.MealNotificationsScreen
import fyi.morsel.ui.settings.MealNotificationsViewModel
import fyi.morsel.ui.settings.SettingsAiStatus
import fyi.morsel.ui.settings.SettingsScreen
import fyi.morsel.ui.settings.openAppNotificationSettings
import fyi.morsel.ui.settings.openExactAlarmSettings
import java.time.Clock
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable

@Serializable
data object LogRoute

@Serializable
data class CaptureRoute(
    val itemType: ItemType = ItemType.FOOD,
    val initialSlot: EntrySlot? = null,
    val plannedEntryId: Long? = null,
    val maxPhotos: Int = EntryRepository.MAX_PHOTOS_PER_ITEM,
    val returnToEditor: Boolean = false,
    val targetItemIndex: Int = 0
)

@Serializable
data class EditorRoute(
    val entryId: Long? = null,
    val initialItemType: ItemType = ItemType.FOOD,
    val initialSlot: EntrySlot? = null,
    val plannedEntryId: Long? = null,
    val initialPhotoFileNames: List<String> = emptyList(),
    val startWithNewItem: Boolean = false
)

@Serializable
data class PlanMealRoute(
    val plannedEntryId: Long? = null,
    val initialDateIso: String? = null,
    val initialSlot: EntrySlot? = null
)

@Serializable
data object SettingsRoute

@Serializable
data object MealNotificationsRoute

@Serializable
data object AiSettingsRoute

private const val CAPTURED_PHOTOS_RESULT_KEY = "captured_photos_result"
private const val CAPTURED_PHOTOS_TARGET_INDEX_KEY = "captured_photos_target_index"

internal sealed interface PendingPlanHandoff {
    data class BatchCreated(val batchId: String, val count: Int) : PendingPlanHandoff
    data class LoggedPlannedEntry(val plannedEntryId: Long) : PendingPlanHandoff
    data class DeletedPlannedEntry(val entry: PlannedEntry) : PendingPlanHandoff
}

/**
 * Holds the editor/planner → log undo handoff in memory across configuration changes without serializing
 * plaintext entry content into Android IPC Bundles.
 */
internal class PendingDeleteViewModel : ViewModel() {
    private val _pendingDeletedEntry = MutableStateFlow<LogEntry?>(null)
    val pendingDeletedEntry: StateFlow<LogEntry?> = _pendingDeletedEntry.asStateFlow()

    private val _pendingPlanHandoff = MutableStateFlow<PendingPlanHandoff?>(null)
    val pendingPlanHandoff: StateFlow<PendingPlanHandoff?> = _pendingPlanHandoff.asStateFlow()

    fun setPending(entry: LogEntry) {
        _pendingDeletedEntry.value = entry
    }

    fun consume(): LogEntry? = _pendingDeletedEntry.value.also { _pendingDeletedEntry.value = null }

    fun setPendingPlan(handoff: PendingPlanHandoff) {
        _pendingPlanHandoff.value = handoff
    }

    fun consumePlan(): PendingPlanHandoff? = _pendingPlanHandoff.value.also { _pendingPlanHandoff.value = null }
}

@Composable
fun MorselApp(
    entryRepository: EntryRepository,
    modifier: Modifier = Modifier,
    plannedEntryRepository: PlannedEntryRepository? = null,
    photoStore: PhotoStore? = null,
    imageLoader: ImageLoader? = null,
    // Null hides place search (e.g. in tests); offline-only mode is enforced by the client itself.
    geocodingClient: OsmGeocodingClient? = null,
    deviceLocationProvider: DeviceLocationProvider? = null,
    mealReminderStore: MealReminderStore = remember { InMemoryMealReminderStore() },
    mealReminderScheduler: MealReminderScheduler? = null,
    npuCapabilityDetector: NpuCapabilityDetector = remember {
        object : NpuCapabilityDetector {
            override suspend fun detect(): NpuCapability =
                NpuCapability.Unsupported(socModel = null, reason = UnsupportedReason.UNSUPPORTED_SOC)
        }
    },
    aiPreferencesStore: AiPreferencesStore = remember { InMemoryAiPreferencesStore() },
    gemmaModelDownloader: GemmaModelDownloader? = null,
    photoAnalyzer: PhotoAnalyzer? = null,
    mealPlanAiParser: MealPlanAiParser? = null,
    aiDownloadScope: CoroutineScope? = null,
    logFoodTrigger: Int = 0,
    logFoodSlot: EntrySlot? = null,
    onLogFoodTriggerConsumed: () -> Unit = {},
    clock: Clock = Clock.systemUTC(),
    // Null follows the device time zone, including changes while the app is running.
    fixedZoneId: ZoneId? = null
) {
    val navController = rememberNavController()
    val pendingDeleteViewModel: PendingDeleteViewModel = viewModel()
    val pendingDeletedEntry by pendingDeleteViewModel.pendingDeletedEntry.collectAsStateWithLifecycle()
    val pendingPlanHandoff by pendingDeleteViewModel.pendingPlanHandoff.collectAsStateWithLifecycle()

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
                    entryRepository = entryRepository,
                    plannedEntryRepository = plannedEntryRepository,
                    clock = clock,
                    zoneId = zoneId,
                    locale = locale,
                    onFinalizeDelete = { deletedEntry ->
                        photoStore?.deletePhotos(deletedEntry.allPhotoFileNames)
                    }
                )
            )
            val uiState by viewModel.uiState.collectAsStateWithLifecycle()

            LaunchedEffect(viewModel, zoneId, locale, timeRevision) {
                viewModel.onTimeChanged(zoneId = zoneId, locale = locale)
            }

            LaunchedEffect(pendingDeletedEntry) {
                if (pendingDeletedEntry == null) return@LaunchedEffect
                val deleted = pendingDeleteViewModel.consume() ?: return@LaunchedEffect
                viewModel.onEntryDeletedExternally(deleted)
            }

            LaunchedEffect(pendingPlanHandoff) {
                if (pendingPlanHandoff == null) return@LaunchedEffect
                when (val handoff = pendingDeleteViewModel.consumePlan()) {
                    is PendingPlanHandoff.BatchCreated -> viewModel.onPlanBatchCreated(handoff.batchId, handoff.count)

                    is PendingPlanHandoff.LoggedPlannedEntry ->
                        viewModel.onPlannedEntryLoggedExternally(handoff.plannedEntryId)

                    is PendingPlanHandoff.DeletedPlannedEntry -> viewModel.onPlannedEntryDeletedExternally(
                        handoff.entry
                    )

                    null -> Unit
                }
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
                                maxPhotos = EntryRepository.MAX_PHOTOS_PER_ITEM,
                                returnToEditor = false
                            )
                        )
                    } else {
                        navController.navigate(EditorRoute(entryId = null, initialItemType = ItemType.FOOD))
                    }
                },
                onAddDrink = {
                    navController.navigate(EditorRoute(entryId = null, initialItemType = ItemType.DRINK))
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
                onEntryClick = { entryId -> navController.navigate(EditorRoute(entryId = entryId)) },
                onAddItemToEntry = { entryId ->
                    navController.navigate(EditorRoute(entryId = entryId, startWithNewItem = true))
                },
                onDeleteEntry = viewModel::deleteEntry,
                onUndoDelete = viewModel::undoDelete,
                onDismissUndo = viewModel::dismissUndo,
                onPlanMeal = if (plannedEntryRepository != null) {
                    { navController.navigate(PlanMealRoute()) }
                } else {
                    null
                },
                onPlanMealForDate = if (plannedEntryRepository != null) {
                    { date -> navController.navigate(PlanMealRoute(initialDateIso = date.toString())) }
                } else {
                    null
                },
                onLogPlannedEntry = viewModel::logPlannedEntry,
                onLogPlannedWithPhoto = { plan ->
                    val primaryType = plan.items.firstOrNull()?.type ?: ItemType.FOOD
                    if (photoStore != null) {
                        navController.navigate(
                            CaptureRoute(
                                itemType = primaryType,
                                initialSlot = plan.slot,
                                plannedEntryId = plan.id,
                                maxPhotos = EntryRepository.MAX_PHOTOS_PER_ITEM,
                                returnToEditor = false
                            )
                        )
                    } else {
                        navController.navigate(
                            EditorRoute(
                                entryId = null,
                                initialItemType = primaryType,
                                initialSlot = plan.slot,
                                plannedEntryId = plan.id
                            )
                        )
                    }
                },
                onEditPlannedEntry = { plannedId ->
                    navController.navigate(PlanMealRoute(plannedEntryId = plannedId))
                },
                onSkipPlannedEntry = viewModel::skipPlannedEntry,
                onDeletePlannedEntry = viewModel::deletePlannedEntry,
                onUndoPlanAction = viewModel::undoPlanAction,
                onDismissPlanUndo = viewModel::dismissPlanUndo
            )
        }

        composable<PlanMealRoute> { backStackEntry ->
            val route = backStackEntry.toRoute<PlanMealRoute>()
            val planRepo = plannedEntryRepository
            if (planRepo == null) {
                LaunchedEffect(Unit) { navController.popBackStack() }
                return@composable
            }

            val initialDate = route.initialDateIso?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
            val viewModel: PlanMealViewModel = viewModel(
                factory = PlanMealViewModel.factory(
                    plannedEntryId = route.plannedEntryId,
                    initialDate = initialDate,
                    initialSlot = route.initialSlot,
                    plannedEntryRepository = planRepo,
                    mealReminderStore = mealReminderStore,
                    mealPlanAiParser = mealPlanAiParser,
                    clock = clock,
                    zoneId = zoneId
                )
            )
            val uiState by viewModel.uiState.collectAsStateWithLifecycle()

            LaunchedEffect(viewModel) {
                viewModel.events.collect { event ->
                    when (event) {
                        is PlanMealEvent.BatchCreated -> {
                            pendingDeleteViewModel.setPendingPlan(
                                PendingPlanHandoff.BatchCreated(batchId = event.batchId, count = event.count)
                            )
                            navController.popBackStack()
                        }

                        PlanMealEvent.Updated,
                        PlanMealEvent.NotFound -> navController.popBackStack()

                        is PlanMealEvent.Deleted -> {
                            pendingDeleteViewModel.setPendingPlan(
                                PendingPlanHandoff.DeletedPlannedEntry(entry = event.entry)
                            )
                            navController.popBackStack()
                        }
                    }
                }
            }

            PlanMealScreen(
                uiState = uiState,
                onQuickInputChange = viewModel::onQuickInputChange,
                onApplyQuickInput = { viewModel.applyQuickInput() },
                onItemFocused = viewModel::onItemFocused,
                onItemTypeChange = viewModel::onItemTypeChange,
                onItemDescriptionChange = viewModel::onItemDescriptionChange,
                onAddItem = { viewModel.onAddItem() },
                onRemoveItem = viewModel::onRemoveItem,
                onSelectRecentSuggestion = viewModel::onSelectRecentSuggestion,
                onSlotChange = viewModel::onSlotChange,
                onTimeChange = viewModel::onTimeChange,
                onScheduleModeChange = viewModel::onScheduleModeChange,
                onStartDateChange = viewModel::onStartDateChange,
                onDayCountChange = viewModel::onDayCountChange,
                onSelectTodayPreset = viewModel::onSelectTodayPreset,
                onSelectTomorrowPreset = viewModel::onSelectTomorrowPreset,
                onSelectNextDaysPreset = viewModel::onSelectNextDaysPreset,
                onToggleWeekday = viewModel::onToggleWeekday,
                onSelectMonFriPreset = viewModel::onSelectMonFriPreset,
                onWeekCountChange = viewModel::onWeekCountChange,
                onSave = viewModel::save,
                onDelete = viewModel::delete,
                onNavigateBack = { navController.popBackStack() },
                onParseWithGemma = viewModel::parseQuickInputWithGemma,
                onCancelGemmaParse = viewModel::cancelGemmaParse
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
            val scope = rememberCoroutineScope()
            var capturePlannedBanner by remember(route.plannedEntryId) {
                mutableStateOf<PlannedEntryBannerUiState?>(null)
            }
            var isLoggingPlannedNow by remember(route.plannedEntryId) { mutableStateOf(false) }

            LaunchedEffect(route.plannedEntryId, plannedEntryRepository) {
                val targetPlanId = route.plannedEntryId
                val planRepo = plannedEntryRepository
                if (targetPlanId == null || planRepo == null || route.returnToEditor) {
                    capturePlannedBanner = null
                    return@LaunchedEffect
                }
                val loaded = withContext(Dispatchers.IO) { planRepo.getPlannedEntry(targetPlanId) }
                    ?.takeIf { it.status == PlannedEntryStatus.PLANNED }
                capturePlannedBanner = loaded?.let { plan ->
                    PlannedEntryBannerUiState(
                        plannedEntryId = plan.id,
                        slot = plan.slot,
                        itemSummaries = plan.items.sortedBy { it.position }.map { it.description }
                    )
                }
            }

            CaptureScreen(
                uiState = uiState,
                imageLoader = imageLoader,
                returnToEditor = route.returnToEditor,
                itemType = route.itemType,
                plannedBanner = capturePlannedBanner,
                onLogPlannedNow = {
                    val targetPlanId = route.plannedEntryId ?: return@CaptureScreen
                    val planRepo = plannedEntryRepository ?: return@CaptureScreen
                    if (isLoggingPlannedNow) return@CaptureScreen
                    isLoggingPlannedNow = true
                    scope.launch {
                        try {
                            viewModel.discardCapturedPhotos()
                            withContext(Dispatchers.IO) {
                                planRepo.logPlannedEntry(plannedEntryId = targetPlanId, zoneId = zoneId)
                            }
                            pendingDeleteViewModel.setPendingPlan(
                                PendingPlanHandoff.LoggedPlannedEntry(plannedEntryId = targetPlanId)
                            )
                            navController.popBackStack()
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            isLoggingPlannedNow = false
                        }
                    }
                },
                onCaptureStarted = viewModel::onCaptureStarted,
                onCapturedJpeg = viewModel::importCapturedJpeg,
                onCaptureFailed = viewModel::onCaptureFailed,
                onImportUris = { uris ->
                    viewModel.importFromPicker(uris)
                },
                onRemovePhoto = viewModel::removePhoto,
                onSkip = {
                    viewModel.discardCapturedPhotos()
                    navController.navigate(
                        EditorRoute(
                            entryId = null,
                            initialItemType = route.itemType,
                            initialSlot = route.initialSlot,
                            plannedEntryId = route.plannedEntryId
                        )
                    ) {
                        popUpTo<CaptureRoute> { inclusive = true }
                    }
                },
                onNext = { fileNames ->
                    if (route.returnToEditor) {
                        navController.previousBackStackEntry?.savedStateHandle?.apply {
                            set(CAPTURED_PHOTOS_TARGET_INDEX_KEY, route.targetItemIndex)
                            set(CAPTURED_PHOTOS_RESULT_KEY, ArrayList(fileNames))
                        }
                        navController.popBackStack()
                    } else {
                        navController.navigate(
                            EditorRoute(
                                entryId = null,
                                initialItemType = route.itemType,
                                initialSlot = route.initialSlot,
                                plannedEntryId = route.plannedEntryId,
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
            val locale = LocalLocale.current.platformLocale
            val viewModel: EditorViewModel = viewModel(
                factory = EditorViewModel.factory(
                    entryId = route.entryId,
                    initialItemType = route.initialItemType,
                    initialSlot = route.initialSlot,
                    startWithNewItem = route.startWithNewItem,
                    entryRepository = entryRepository,
                    photoStore = photoStore,
                    photoAnalyzer = photoAnalyzer,
                    aiPreferencesStore = aiPreferencesStore,
                    locale = locale,
                    initialPhotoFileNames = route.initialPhotoFileNames,
                    clock = clock,
                    plannedEntryId = route.plannedEntryId,
                    plannedEntryRepository = plannedEntryRepository,
                    zoneId = zoneId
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
                val targetIndex = backStackEntry.savedStateHandle.get<Int>(CAPTURED_PHOTOS_TARGET_INDEX_KEY) ?: 0
                backStackEntry.savedStateHandle[CAPTURED_PHOTOS_RESULT_KEY] = null
                viewModel.onPhotosAdded(added, itemIndex = targetIndex)
            }

            LaunchedEffect(viewModel) {
                viewModel.events.collect { event ->
                    when (event) {
                        EditorEvent.Saved,
                        EditorEvent.NotFound -> navController.popBackStack()

                        is EditorEvent.SavedFromPlan -> {
                            pendingDeleteViewModel.setPendingPlan(
                                PendingPlanHandoff.LoggedPlannedEntry(plannedEntryId = event.plannedEntryId)
                            )
                            navController.popBackStack()
                        }

                        is EditorEvent.Deleted -> {
                            pendingDeleteViewModel.setPending(event.entry)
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
                onSlotChange = viewModel::onSlotChange,
                onItemTypeChange = { index, type -> viewModel.onItemTypeChange(type, itemIndex = index) },
                onOriginChange = { index, origin -> viewModel.onOriginChange(origin, itemIndex = index) },
                onDescriptionChange = { index, text -> viewModel.onDescriptionChange(text, itemIndex = index) },
                onConsumedAtChange = viewModel::onConsumedAtChange,
                onAddFromCamera = { itemIndex, remainingSlots ->
                    val targetType = uiState.items.getOrNull(itemIndex)?.itemType ?: ItemType.FOOD
                    navController.navigate(
                        CaptureRoute(
                            itemType = targetType,
                            maxPhotos = remainingSlots,
                            returnToEditor = true,
                            targetItemIndex = itemIndex
                        )
                    )
                },
                onAddFromGallery = { index, uris ->
                    viewModel.importPhotosFromPicker(uris, itemIndex = index)
                },
                onRemovePhoto = { index, fileName -> viewModel.onRemovePhoto(fileName, itemIndex = index) },
                onAddItem = { viewModel.onAddItem() },
                onRemoveItem = viewModel::onRemoveItem,
                onEditLocation = { showLocationPicker = true },
                onRemoveLocation = { viewModel.onLocationChange(null) },
                onSave = viewModel::save,
                onDelete = viewModel::delete,
                onDiscardAndNavigateBack = {
                    viewModel.discardDraft()
                    navController.popBackStack()
                },
                onDescribePhotos = { index -> viewModel.describePhotos(itemIndex = index) },
                onCancelPhotoAnalysis = { index -> viewModel.cancelPhotoAnalysis(itemIndex = index) },
                onAcceptSuggestedItemType = { index -> viewModel.onAcceptSuggestedItemType(itemIndex = index) },
                onDismissSuggestedItemType = { index -> viewModel.onDismissSuggestedItemType(itemIndex = index) },
                onUndoDescriptionReplace = viewModel::undoDescriptionReplace,
                onDismissDescriptionUndo = viewModel::dismissDescriptionUndo,
                onLogPlannedNow = viewModel::logPlannedEntryNow
            )

            if (showLocationPicker) {
                // Scoped to this editor entry, so it's created on first open and dropped with the editor.
                val pickerViewModel: LocationPickerViewModel = viewModel(
                    factory = LocationPickerViewModel.factory(
                        entryRepository = entryRepository,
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
            val aiPrefs by aiPreferencesStore.preferences.collectAsStateWithLifecycle()
            val fallbackDownloadState = remember { MutableStateFlow<ModelDownloadState>(ModelDownloadState.Idle) }
            val downloadState by (gemmaModelDownloader?.state ?: fallbackDownloadState).collectAsStateWithLifecycle()
            var npuCapability by remember(npuCapabilityDetector) { mutableStateOf<NpuCapability?>(null) }
            var notificationsAllowed by remember(context) {
                mutableStateOf(MealReminderNotifications.areNotificationsEnabled(context))
            }

            LaunchedEffect(mealReminderStore, aiPreferencesStore, npuCapabilityDetector, gemmaModelDownloader) {
                mealReminderStore.getSchedule()
                aiPreferencesStore.getPreferences()
                val detected = npuCapabilityDetector.detect()
                npuCapability = detected
                val artifact = (detected as? NpuCapability.Supported)?.let(AiModelCatalog::findForCapability)
                if (artifact != null && gemmaModelDownloader != null) {
                    val current = gemmaModelDownloader.state.value
                    if (current !is ModelDownloadState.Downloading && current !is ModelDownloadState.Verifying) {
                        gemmaModelDownloader.refreshInstalledState(artifact)
                    }
                }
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

            val aiStatus = when (npuCapability) {
                null -> SettingsAiStatus.Checking

                is NpuCapability.Unsupported -> SettingsAiStatus.Unavailable

                is NpuCapability.Supported -> when (val dl = downloadState) {
                    is ModelDownloadState.Downloading -> SettingsAiStatus.Downloading((dl.progress * 100f).toInt())

                    is ModelDownloadState.Verifying -> SettingsAiStatus.Verifying

                    is ModelDownloadState.Ready -> if (aiPrefs.autoDescribePhotos) {
                        SettingsAiStatus.ReadyAuto
                    } else {
                        SettingsAiStatus.ReadyManual
                    }

                    ModelDownloadState.Idle,
                    is ModelDownloadState.Failed -> SettingsAiStatus.NotDownloaded
                }
            }

            SettingsScreen(
                enabledReminderCount = schedule.enabledCount,
                notificationsBlocked = !notificationsAllowed,
                aiStatus = aiStatus,
                onOpenMealNotifications = {
                    navController.navigate(MealNotificationsRoute) {
                        launchSingleTop = true
                    }
                },
                onOpenAiSettings = {
                    navController.navigate(AiSettingsRoute) {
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

        composable<AiSettingsRoute> {
            val viewModel: AiSettingsViewModel = viewModel(
                factory = AiSettingsViewModel.factory(
                    npuCapabilityDetector = npuCapabilityDetector,
                    preferencesStore = aiPreferencesStore,
                    downloader = gemmaModelDownloader,
                    downloadScope = aiDownloadScope,
                    onBeforeDeleteModel = { photoAnalyzer?.unloadAndAwait() }
                )
            )
            val uiState by viewModel.uiState.collectAsStateWithLifecycle()

            AiSettingsScreen(
                uiState = uiState,
                onDownloadClick = { viewModel.onDownloadClick() },
                onConfirmMeteredDownload = viewModel::onConfirmMeteredDownload,
                onDismissMeteredDialog = viewModel::onDismissMeteredDialog,
                onCancelDownload = viewModel::onCancelDownload,
                onWifiOnlyChange = viewModel::onWifiOnlyChange,
                onAutoDescribeChange = viewModel::onAutoDescribeChange,
                onRequestDeleteModel = viewModel::onRequestDeleteModel,
                onConfirmDeleteModel = viewModel::onConfirmDeleteModel,
                onDismissDeleteDialog = viewModel::onDismissDeleteDialog,
                onRefreshStorage = viewModel::onRefreshStorageAvailability,
                onNavigateBack = { navController.popBackStack() }
            )
        }
    }

    LaunchedEffect(logFoodTrigger) {
        if (logFoodTrigger <= 0) return@LaunchedEffect
        val targetSlot = logFoodSlot
        fun canOpenLogFoodNow(): Boolean {
            val currentDestination = navController.currentBackStackEntry?.destination
            return currentDestination == null ||
                currentDestination.hasRoute<LogRoute>() ||
                currentDestination.hasRoute<SettingsRoute>() ||
                currentDestination.hasRoute<MealNotificationsRoute>() ||
                currentDestination.hasRoute<AiSettingsRoute>()
        }
        if (!canOpenLogFoodNow()) {
            onLogFoodTriggerConsumed()
            return@LaunchedEffect
        }

        val today = clock.instant().atZone(zoneId).toLocalDate()
        val matchedPlanId = if (targetSlot != null && plannedEntryRepository != null) {
            try {
                withContext(Dispatchers.IO) {
                    plannedEntryRepository.getNextPlannedForDateAndSlot(today, targetSlot)?.id
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
        } else {
            null
        }
        onLogFoodTriggerConsumed()
        if (!canOpenLogFoodNow()) return@LaunchedEffect

        if (photoStore != null) {
            navController.navigate(
                CaptureRoute(
                    itemType = ItemType.FOOD,
                    initialSlot = targetSlot,
                    plannedEntryId = matchedPlanId,
                    maxPhotos = EntryRepository.MAX_PHOTOS_PER_ITEM,
                    returnToEditor = false
                )
            ) {
                popUpTo<LogRoute> { inclusive = false }
            }
        } else {
            navController.navigate(
                EditorRoute(
                    entryId = null,
                    initialItemType = ItemType.FOOD,
                    initialSlot = targetSlot,
                    plannedEntryId = matchedPlanId
                )
            ) {
                popUpTo<LogRoute> { inclusive = false }
            }
        }
    }
}
