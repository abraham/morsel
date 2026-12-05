package fyi.morsel.ui.editor

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalLocale
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import fyi.morsel.AppDependencies
import fyi.morsel.data.ItemType
import fyi.morsel.navigation.CaptureRoute
import fyi.morsel.navigation.CapturedPhotosNavResult
import fyi.morsel.navigation.EditorRoute
import fyi.morsel.navigation.LogHandoffViewModel
import fyi.morsel.navigation.PendingPlanHandoff
import fyi.morsel.ui.location.LocationPickerSheet
import fyi.morsel.ui.location.LocationPickerViewModel
import java.time.ZoneId

@Composable
internal fun EditorDestination(
    route: EditorRoute,
    savedStateHandle: SavedStateHandle,
    dependencies: AppDependencies,
    zoneId: ZoneId,
    handoffViewModel: LogHandoffViewModel,
    onNavigateToCapture: (CaptureRoute) -> Unit,
    onNavigateBack: () -> Unit
) {
    val locale = LocalLocale.current.platformLocale
    val mealPrefill = remember(route.entryId, route.plannedEntryId, route.savedMealId) {
        if (route.entryId == null && route.plannedEntryId == null && route.savedMealId == null) {
            handoffViewModel.consumeMealPrefill()
        } else {
            null
        }
    }
    val viewModel: EditorViewModel = viewModel(
        factory = EditorViewModel.factory(
            entryId = route.entryId,
            initialItemType = route.initialItemType,
            initialSlot = route.initialSlot ?: mealPrefill?.defaultSlot,
            startWithNewItem = route.startWithNewItem,
            entryRepository = dependencies.entryRepository,
            entryDraftRepository = dependencies.entryDraftRepository,
            photoStore = dependencies.photoStore,
            photoAnalyzer = dependencies.photoAnalyzer,
            aiPreferencesStore = dependencies.aiPreferencesStore,
            locale = locale,
            initialPhotoFileNames = route.initialPhotoFileNames,
            clock = dependencies.clock,
            plannedEntryId = route.plannedEntryId,
            plannedEntryRepository = dependencies.plannedEntryRepository,
            zoneId = zoneId,
            entrySource = route.entrySource,
            signalEventCollector = dependencies.signalEventCollector,
            foodAutocompleteRepository = dependencies.foodAutocompleteRepository,
            mealBalanceEngine = dependencies.mealBalanceEngine,
            mealBalancePreferencesStore = dependencies.mealBalancePreferencesStore,
            mealBalanceOverrideRepository = dependencies.mealBalanceOverrideRepository,
            syncEngine = dependencies.syncEngine,
            savedMealRepository = dependencies.savedMealRepository,
            savedMealId = route.savedMealId,
            prefillDescription = mealPrefill?.description,
            prefillPreparation = mealPrefill?.defaultPreparation
        )
    )
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    var showLocationPicker by rememberSaveable { mutableStateOf(false) }

    val returnedPhotosFlow = remember(savedStateHandle) {
        CapturedPhotosNavResult.photosFlow(savedStateHandle)
    }
    val returnedPhotos by returnedPhotosFlow.collectAsStateWithLifecycle()
    SideEffect(returnedPhotos) {
        val added = returnedPhotos ?: return@SideEffect
        val targetIndex = CapturedPhotosNavResult.consumeTargetItemIndex(savedStateHandle)
        viewModel.onPhotosAdded(added, itemIndex = targetIndex)
    }

    LaunchedEffect(viewModel) {
        viewModel.events.collect { event ->
            when (event) {
                EditorEvent.Saved,
                EditorEvent.NotFound -> onNavigateBack()

                is EditorEvent.SavedFromPlan -> {
                    handoffViewModel.setPendingPlan(
                        PendingPlanHandoff.LoggedPlannedEntry(plannedEntryId = event.plannedEntryId)
                    )
                    onNavigateBack()
                }

                is EditorEvent.Deleted -> {
                    handoffViewModel.setPendingDelete(event.entry)
                    onNavigateBack()
                }
            }
        }
    }

    EditorScreen(
        uiState = uiState,
        clock = dependencies.clock,
        zoneId = zoneId,
        imageLoader = dependencies.imageLoader,
        canAddFromCamera = dependencies.photoStore != null && dependencies.hasCamera,
        callbacks = EditorCallbacks(
            onSlotChange = viewModel::onSlotChange,
            onItemTypeChange = { index, type -> viewModel.onItemTypeChange(type, itemIndex = index) },
            onPreparationChange = { index, preparation ->
                viewModel.onPreparationChange(preparation, itemIndex = index)
            },
            onDescriptionChange = { index, text -> viewModel.onDescriptionChange(text, itemIndex = index) },
            onItemFocusChanged = viewModel::onItemFocusChanged,
            onSelectAutocompleteSuggestion = viewModel::onSelectAutocompleteSuggestion,
            onSelectSavedMeal = viewModel::onSelectSavedMeal,
            onConsumedAtChange = viewModel::onConsumedAtChange,
            onAddFromCamera = { itemIndex, remainingSlots ->
                val targetType = uiState.items.getOrNull(itemIndex)?.itemType ?: ItemType.FOOD
                onNavigateToCapture(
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
            onDownloadPendingPhoto = { index, uuid -> viewModel.onDownloadPendingPhoto(index, uuid) },
            onRemovePendingPhoto = { index, uuid -> viewModel.onRemovePendingPhoto(index, uuid) },
            onAddItem = { viewModel.onAddItem() },
            onRemoveItem = viewModel::onRemoveItem,
            onEditLocation = { showLocationPicker = true },
            onRemoveLocation = { viewModel.onLocationChange(null) },
            onSave = viewModel::save,
            onDelete = viewModel::delete,
            onDiscardAndNavigateBack = {
                viewModel.discardDraft()
                onNavigateBack()
            },
            onDescribePhotos = { index -> viewModel.describePhotos(itemIndex = index) },
            onCancelPhotoAnalysis = { index -> viewModel.cancelPhotoAnalysis(itemIndex = index) },
            onAcceptSuggestedItemType = { index -> viewModel.onAcceptSuggestedItemType(itemIndex = index) },
            onDismissSuggestedItemType = { index -> viewModel.onDismissSuggestedItemType(itemIndex = index) },
            onUndoDescriptionReplace = viewModel::undoDescriptionReplace,
            onDismissDescriptionUndo = viewModel::dismissDescriptionUndo,
            onLogPlannedNow = viewModel::logPlannedEntryNow,
            onRetryLoad = viewModel::retryLoad
        )
    )

    if (showLocationPicker) {
        // Scoped to this editor entry, so it's created on first open and dropped with the editor.
        val pickerViewModel: LocationPickerViewModel = viewModel(
            factory = LocationPickerViewModel.factory(
                savedPlaceRepository = dependencies.savedPlaceRepository,
                geocodingClient = dependencies.geocodingClient,
                deviceLocationProvider = dependencies.deviceLocationProvider,
                locationPreferencesStore = dependencies.locationPreferencesStore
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
            onRemove = { viewModel.onLocationChange(null) },
            onDismiss = { showLocationPicker = false }
        )
    }
}
