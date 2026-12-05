package fyi.morsel.ui.editor

import android.net.Uri
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import fyi.morsel.data.EntryDraftRepository
import fyi.morsel.data.EntryLocation
import fyi.morsel.data.EntryRepository
import fyi.morsel.data.EntrySlot
import fyi.morsel.data.ItemType
import fyi.morsel.data.PlannedEntryRepository
import fyi.morsel.data.Preparation
import fyi.morsel.data.ai.AiPreferencesStore
import fyi.morsel.data.ai.PhotoAnalyzer
import fyi.morsel.data.autocomplete.ActiveClauseParser
import fyi.morsel.data.autocomplete.FoodAutocompleteRepository
import fyi.morsel.data.autocomplete.FoodAutocompleteSuggestion
import fyi.morsel.data.balance.InMemoryMealBalancePreferencesStore
import fyi.morsel.data.balance.MealBalanceEngine
import fyi.morsel.data.balance.MealBalanceOverrideRepository
import fyi.morsel.data.balance.MealBalancePreferencesStore
import fyi.morsel.data.meals.SavedMeal
import fyi.morsel.data.meals.SavedMealRepository
import fyi.morsel.data.photo.PhotoStore
import fyi.morsel.data.photo.fitPhotos
import fyi.morsel.data.signals.NoOpSignalEventCollector
import fyi.morsel.data.signals.SignalEntrySource
import fyi.morsel.data.signals.SignalEventCollector
import fyi.morsel.data.signals.SignalEventDraft
import fyi.morsel.data.sync.SyncEngine
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

class EditorViewModel(
    private val entryId: Long?,
    private val initialItemType: ItemType = ItemType.FOOD,
    private val initialSlot: EntrySlot? = null,
    private val startWithNewItem: Boolean = false,
    private val entryRepository: EntryRepository,
    private val entryDraftRepository: EntryDraftRepository? = null,
    private val photoStore: PhotoStore? = null,
    private val photoAnalyzer: PhotoAnalyzer? = null,
    private val aiPreferencesStore: AiPreferencesStore? = null,
    private val locale: Locale = Locale.getDefault(),
    initialPhotoFileNames: List<String> = emptyList(),
    private val clock: Clock = Clock.systemUTC(),
    savedStateHandle: SavedStateHandle,
    private val plannedEntryId: Long? = null,
    private val plannedEntryRepository: PlannedEntryRepository? = null,
    private val zoneId: ZoneId = ZoneId.systemDefault(),
    private val entrySource: SignalEntrySource = SignalEntrySource.TEXT_FIRST,
    private val signalEventCollector: SignalEventCollector = NoOpSignalEventCollector,
    private val foodAutocompleteRepository: FoodAutocompleteRepository? = null,
    private val mealBalanceEngine: MealBalanceEngine? = null,
    private val mealBalancePreferencesStore: MealBalancePreferencesStore = InMemoryMealBalancePreferencesStore(),
    private val mealBalanceOverrideRepository: MealBalanceOverrideRepository? = null,
    private val syncEngine: SyncEngine? = null,
    private val savedMealRepository: SavedMealRepository? = null,
    private val savedMealId: Long? = null,
    private val prefillDescription: String? = null,
    private val prefillPreparation: Preparation? = null,
    private val computationDispatcher: CoroutineDispatcher = Dispatchers.Default
) : ViewModel() {
    private val draftController = EditorDraftController(
        entryId = entryId,
        entryDraftRepository = entryDraftRepository,
        savedStateHandle = savedStateHandle,
        initialPhotoFileNames = initialPhotoFileNames,
        scope = viewModelScope
    )

    private var activePlannedEntryId: Long? = null
    private var nextLocalItemId = 0
    private var loadJob: Job? = null
    private var baseline: EditorBaseline = EditorBaseline(
        slot = initialSlot,
        consumedAt = clock.instant().truncatedTo(ChronoUnit.MILLIS),
        location = null,
        items = listOf(
            BaselineItemSnapshot(
                existingItemId = null,
                type = initialItemType,
                preparation = null,
                description = "",
                photoFileNames = emptyList()
            )
        )
    )

    // Photos returned from the camera while loadEntry/restoreDraft is still in flight.
    private val pendingCameraAdditions = mutableListOf<Pair<Int, List<String>>>()

    private val shouldLoadPlannedEntry = entryId == null && plannedEntryId != null && plannedEntryRepository != null

    private val _uiState = MutableStateFlow(
        if (entryId == null && !draftController.isRestoredSession && !shouldLoadPlannedEntry) {
            val firstItem = EditorItemUiState(
                localId = nextLocalItemId++,
                itemType = initialItemType,
                photoFileNames = draftController.initialUncommittedPhotos
            )
            val initialItems = listOf(firstItem)
            EditorUiState(
                isEditMode = false,
                isLoading = false,
                slot = initialSlot,
                consumedAt = baseline.consumedAt,
                items = initialItems,
                hasUnsavedChanges = hasChanges(
                    slot = initialSlot,
                    consumedAt = baseline.consumedAt,
                    location = null,
                    items = initialItems
                )
            )
        } else {
            EditorUiState(
                isEditMode = entryId != null,
                isLoading = true,
                slot = initialSlot,
                consumedAt = baseline.consumedAt,
                items = emptyList()
            )
        }
    )
    val uiState: StateFlow<EditorUiState> = _uiState.asStateFlow()

    private val _events = Channel<EditorEvent>(Channel.BUFFERED)
    val events: Flow<EditorEvent> = _events.receiveAsFlow()

    private val focusedItemIndex = MutableStateFlow<Int?>(null)
    private val suppressedAutocomplete = MutableStateFlow<Pair<Int, String>?>(null)

    private val photoAnalysisCoordinator = EditorPhotoAnalysisCoordinator(
        scope = viewModelScope,
        photoAnalyzer = photoAnalyzer,
        aiPreferencesStore = aiPreferencesStore,
        locale = locale,
        savedStateHandle = savedStateHandle,
        isEditMode = entryId != null,
        currentState = { _uiState.value },
        updateState = { transform -> _uiState.update(transform) },
        withUnsavedChanges = { state ->
            state.copy(
                hasUnsavedChanges = hasChanges(
                    slot = state.slot,
                    consumedAt = state.consumedAt,
                    location = state.location,
                    items = state.items
                )
            )
        },
        onDraftDirty = ::persistDraft,
        clock = clock,
        signalEventCollector = signalEventCollector
    )

    private val loader = EditorLoader(
        entryRepository = entryRepository,
        plannedEntryRepository = plannedEntryRepository,
        initialItemType = initialItemType,
        initialSlot = initialSlot,
        startWithNewItem = startWithNewItem,
        clock = clock,
        zoneId = zoneId,
        loadRestoredDraft = { draftController.loadRestoredDraft() },
        initialUncommittedPhotos = { draftController.initialUncommittedPhotos },
        nextLocalId = { nextLocalItemId++ },
        canAnalyzePhotos = photoAnalysisCoordinator::canAnalyze
    )

    private val pendingPhotoController = EditorPendingPhotoController(
        scope = viewModelScope,
        downloadPhotoNow = syncEngine?.let { engine -> { uuid -> engine.downloadPhotoNow(uuid) } },
        deletePendingPhoto = { uuid -> entryRepository.deletePendingPhoto(uuid) },
        canAnalyzePhotos = photoAnalysisCoordinator::canAnalyze,
        currentState = { _uiState.value },
        updateState = { transform -> _uiState.update(transform) }
    )

    private val saveCoordinator = EditorSaveCoordinator(
        entryId = entryId,
        entryRepository = entryRepository,
        plannedEntryRepository = plannedEntryRepository,
        photoStore = photoStore,
        draftController = draftController,
        photoAnalysisCoordinator = photoAnalysisCoordinator,
        clock = clock,
        zoneId = zoneId,
        entrySource = entrySource,
        signalEventCollector = signalEventCollector,
        scope = viewModelScope,
        currentState = { _uiState.value },
        activePlannedEntryId = { activePlannedEntryId },
        baselineConsumedAt = { baseline.consumedAt },
        updateState = { transform -> _uiState.update(transform) },
        sendEvent = { event -> _events.send(event) }
    )

    private val savedMealsCoordinator = EditorSavedMealsCoordinator(
        savedMealRepository = savedMealRepository,
        foodAutocompleteRepository = foodAutocompleteRepository,
        mealBalanceEngine = mealBalanceEngine,
        mealBalancePreferencesStore = mealBalancePreferencesStore,
        mealBalanceOverrideRepository = mealBalanceOverrideRepository,
        scope = viewModelScope,
        uiStateFlow = _uiState,
        focusedItemIndex = focusedItemIndex,
        suppressedAutocomplete = suppressedAutocomplete,
        updateState = { transform -> _uiState.update(transform) },
        onApplyPrefill = { desc, slot, prep -> applyMealPrefill(0, desc, slot, prep) },
        computationDispatcher = computationDispatcher
    )

    init {
        startInitialLoad()
        photoAnalysisCoordinator.initialize()
        savedMealsCoordinator.startAll()
    }

    fun retryLoad() {
        if (!_uiState.value.loadError) return
        _uiState.update { it.copy(isLoading = true, loadError = false) }
        startInitialLoad()
    }

    private fun startInitialLoad() {
        if (entryId != null) {
            launchLoad { loader.loadEntry(entryId, drainPendingCameraAdditions()) }
        } else if (shouldLoadPlannedEntry && plannedEntryId != null) {
            launchLoad { loader.loadPlannedEntry(plannedEntryId, baseline, drainPendingCameraAdditions()) }
        } else if (draftController.isRestoredSession) {
            launchLoad { loader.restoreNewEntryDraft(baseline, drainPendingCameraAdditions()) }
        } else {
            savedMealsCoordinator.applyInitialPrefill(savedMealId, prefillDescription, initialSlot, prefillPreparation)
        }
    }

    fun onItemFocusChanged(itemIndex: Int, focused: Boolean) {
        if (focused) {
            if (focusedItemIndex.value != itemIndex) {
                suppressedAutocomplete.value = null
            }
            focusedItemIndex.value = itemIndex
        } else if (focusedItemIndex.value == itemIndex) {
            focusedItemIndex.value = null
        }
    }

    fun onSelectAutocompleteSuggestion(itemIndex: Int, suggestion: FoodAutocompleteSuggestion) {
        val targetItem = _uiState.value.items.getOrNull(itemIndex) ?: return
        suppressedAutocomplete.value = itemIndex to suggestion.insertText
        photoAnalysisCoordinator.onUserTypedDescription(targetItem.localId, suggestion.insertText)
        val isSingleClause = ActiveClauseParser.parse(targetItem.description).preservedPrefix.isEmpty()
        val nextType = if (isSingleClause) suggestion.type else targetItem.itemType
        _uiState.update { state ->
            if (itemIndex !in state.items.indices) return@update state
            val updatedItems = state.items.mapIndexed { idx, item ->
                if (idx == itemIndex) {
                    item.copy(
                        itemType = nextType,
                        preparation = item.preparation ?: suggestion.defaultPreparation,
                        description = suggestion.insertText,
                        photoAnalysisError = null,
                        suggestedItemType = null
                    )
                } else {
                    item
                }
            }
            val nextSlot = state.slot ?: suggestion.defaultSlot
            state.copy(
                slot = nextSlot,
                items = updatedItems,
                autocompleteSuggestions = emptyList(),
                hasUnsavedChanges = hasChanges(
                    slot = nextSlot,
                    consumedAt = state.consumedAt,
                    location = state.location,
                    items = updatedItems
                ),
                actionError = null,
                pendingDescriptionUndo = null
            )
        }
        persistDraft()
    }

    fun onSelectSavedMeal(itemIndex: Int, meal: SavedMeal) {
        applyMealPrefill(itemIndex, meal.description, meal.defaultSlot, meal.defaultPreparation)
    }

    private fun applyMealPrefill(
        itemIndex: Int,
        description: String,
        defaultSlot: EntrySlot?,
        defaultPreparation: Preparation?
    ) {
        val targetItem = _uiState.value.items.getOrNull(itemIndex) ?: return
        suppressedAutocomplete.value = itemIndex to description
        photoAnalysisCoordinator.onUserTypedDescription(targetItem.localId, description)
        _uiState.update { state ->
            if (itemIndex !in state.items.indices) return@update state
            val nextSlot = state.slot ?: defaultSlot
            val updatedItems = state.items.mapIndexed { idx, item ->
                if (idx == itemIndex) {
                    item.copy(
                        itemType = ItemType.FOOD,
                        preparation = item.preparation ?: defaultPreparation,
                        description = description,
                        photoAnalysisError = null,
                        suggestedItemType = null
                    )
                } else {
                    item
                }
            }
            state.copy(
                slot = nextSlot,
                items = updatedItems,
                autocompleteSuggestions = emptyList(),
                hasUnsavedChanges = hasChanges(
                    slot = nextSlot,
                    consumedAt = state.consumedAt,
                    location = state.location,
                    items = updatedItems
                ),
                actionError = null,
                pendingDescriptionUndo = null
            )
        }
        persistDraft()
    }

    fun onSlotChange(slot: EntrySlot?) {
        _uiState.update { state ->
            state.copy(
                slot = slot,
                hasUnsavedChanges = hasChanges(
                    slot = slot,
                    consumedAt = state.consumedAt,
                    location = state.location,
                    items = state.items
                )
            )
        }
        persistDraft()
    }

    fun onConsumedAtChange(consumedAt: Instant) {
        _uiState.update { state ->
            state.copy(
                consumedAt = consumedAt,
                hasUnsavedChanges = hasChanges(
                    slot = state.slot,
                    consumedAt = consumedAt,
                    location = state.location,
                    items = state.items
                )
            )
        }
        persistDraft()
    }

    fun onLocationChange(location: EntryLocation?) {
        _uiState.update { state ->
            state.copy(
                location = location,
                hasUnsavedChanges = hasChanges(
                    slot = state.slot,
                    consumedAt = state.consumedAt,
                    location = location,
                    items = state.items
                )
            )
        }
        persistDraft()
    }

    fun onAddItem(itemType: ItemType = ItemType.FOOD) {
        _uiState.update { state ->
            val updatedItems = state.items + EditorItemUiState(
                localId = nextLocalItemId++,
                itemType = itemType
            )
            state.copy(
                items = updatedItems,
                hasUnsavedChanges = hasChanges(
                    slot = state.slot,
                    consumedAt = state.consumedAt,
                    location = state.location,
                    items = updatedItems
                )
            )
        }
        persistDraft()
    }

    fun onRemoveItem(itemIndex: Int) {
        val currentState = _uiState.value
        if (currentState.items.size <= 1 || itemIndex !in currentState.items.indices) return
        val removed = currentState.items[itemIndex]
        photoAnalysisCoordinator.cancelByLocalId(removed.localId)

        val photosToDelete = draftController.removeUncommittedPhotos(removed.photoFileNames)
        _uiState.update { state ->
            val updatedItems = state.items.filterIndexed { index, _ -> index != itemIndex }
            val nextUndo = state.pendingDescriptionUndo?.takeUnless { it.itemIndex == itemIndex }?.let { undo ->
                if (undo.itemIndex > itemIndex) undo.copy(itemIndex = undo.itemIndex - 1) else undo
            }
            state.copy(
                items = updatedItems,
                pendingDescriptionUndo = nextUndo,
                hasUnsavedChanges = hasChanges(
                    slot = state.slot,
                    consumedAt = state.consumedAt,
                    location = state.location,
                    items = updatedItems
                )
            )
        }
        if (photosToDelete.isNotEmpty()) {
            photoStore?.deletePhotos(photosToDelete)
        }
        persistDraft()
    }

    fun onItemTypeChange(itemType: ItemType, itemIndex: Int = 0) {
        updateItemAt(itemIndex) { item ->
            item.copy(
                itemType = itemType,
                suggestedItemType = null
            )
        }
    }

    fun onPreparationChange(preparation: Preparation?, itemIndex: Int = 0) {
        updateItemAt(itemIndex) { item ->
            item.copy(preparation = preparation)
        }
    }

    fun onDescriptionChange(description: String, itemIndex: Int = 0) {
        val targetItem = _uiState.value.items.getOrNull(itemIndex) ?: return
        if (suppressedAutocomplete.value != (itemIndex to description)) {
            suppressedAutocomplete.value = null
        }
        focusedItemIndex.value = itemIndex
        photoAnalysisCoordinator.onUserTypedDescription(targetItem.localId, description)
        _uiState.update { state ->
            if (itemIndex !in state.items.indices) return@update state
            val updatedItems = state.items.mapIndexed { idx, item ->
                if (idx == itemIndex) {
                    item.copy(
                        description = description,
                        photoAnalysisError = null
                    )
                } else {
                    item
                }
            }
            state.copy(
                items = updatedItems,
                pendingDescriptionUndo = state.pendingDescriptionUndo?.takeUnless { it.itemIndex == itemIndex },
                hasUnsavedChanges = hasChanges(
                    slot = state.slot,
                    consumedAt = state.consumedAt,
                    location = state.location,
                    items = updatedItems
                )
            )
        }
        persistDraft()
    }

    fun onPhotosAdded(fileNames: List<String>, itemIndex: Int = 0) {
        if (fileNames.isEmpty()) return
        if (_uiState.value.isLoading) {
            pendingCameraAdditions.add(itemIndex to fileNames)
            draftController.trackUncommittedPhotos(fileNames)
            return
        }
        addPhotos(fileNames, itemIndex = itemIndex, importFailed = false, finishesPickerImport = false)
    }

    fun importPhotosFromPicker(uris: List<Uri>, itemIndex: Int = 0) {
        val store = photoStore ?: return
        if (uris.isEmpty()) return
        var toImport: List<Uri> = emptyList()
        _uiState.update { state ->
            val target = state.items.getOrNull(itemIndex) ?: return@update state
            val slots = target.remainingPhotoSlots
            if (slots <= 0 || state.isImportingPhoto) return@update state
            toImport = uris.take(slots)
            state.copy(isImportingPhoto = true, photoImportError = false)
        }
        if (toImport.isEmpty()) return

        viewModelScope.launch {
            var completed = false
            try {
                val result = store.importUris(toImport)
                addPhotos(
                    fileNames = result.fileNames,
                    itemIndex = itemIndex,
                    importFailed = result.failures.isNotEmpty(),
                    finishesPickerImport = true
                )
                completed = true
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                _uiState.update { it.copy(isImportingPhoto = false, photoImportError = true) }
                completed = true
            } finally {
                if (!completed) {
                    _uiState.update { it.copy(isImportingPhoto = false) }
                }
            }
        }
    }

    private fun addPhotos(
        fileNames: List<String>,
        itemIndex: Int,
        importFailed: Boolean,
        finishesPickerImport: Boolean
    ) {
        var accepted = emptyList<String>()
        var overflow = emptyList<String>()
        var targetLocalId: Int? = null
        _uiState.update { state ->
            val resolvedIndex = itemIndex.coerceIn(0, (state.items.lastIndex).coerceAtLeast(0))
            val target = state.items.getOrNull(resolvedIndex) ?: return@update state.copy(
                isImportingPhoto = if (finishesPickerImport) false else state.isImportingPhoto,
                photoImportError = importFailed
            )
            targetLocalId = target.localId
            val allExistingPhotos = state.items.flatMap { it.photoFileNames }.toSet()
            val uniqueNew = fileNames.filter { it.isNotBlank() && it !in allExistingPhotos }.distinct()
            val fit = fitPhotos(target.photoFileNames, uniqueNew, EntryRepository.MAX_PHOTOS_PER_ITEM)
            accepted = fit.accepted
            overflow = fit.overflow
            val updatedPhotos = target.photoFileNames + fit.accepted
            val updatedItems = state.items.mapIndexed { idx, item ->
                if (idx == resolvedIndex) {
                    item.copy(
                        photoFileNames = updatedPhotos,
                        canAnalyzePhotos = photoAnalysisCoordinator.canAnalyze(updatedPhotos)
                    )
                } else {
                    item
                }
            }
            state.copy(
                items = updatedItems,
                isImportingPhoto = if (finishesPickerImport) false else state.isImportingPhoto,
                photoImportError = importFailed,
                hasUnsavedChanges = hasChanges(
                    slot = state.slot,
                    consumedAt = state.consumedAt,
                    location = state.location,
                    items = updatedItems
                )
            )
        }
        draftController.trackUncommittedPhotos(accepted)
        persistDraft()
        if (overflow.isNotEmpty()) {
            photoStore?.deletePhotos(overflow)
        }
        targetLocalId?.let(photoAnalysisCoordinator::maybeStartAutoAnalysisForItem)
    }

    fun onRemovePhoto(fileName: String, itemIndex: Int = 0) {
        var removed = false
        var remainingEmpty = false
        var targetLocalId: Int? = null
        _uiState.update { state ->
            val target = state.items.getOrNull(itemIndex) ?: return@update state
            targetLocalId = target.localId
            val updatedPhotos = target.photoFileNames.filterNot { it == fileName }
            removed = updatedPhotos.size != target.photoFileNames.size
            remainingEmpty = updatedPhotos.isEmpty()
            val updatedItems = state.items.mapIndexed { idx, item ->
                if (idx == itemIndex) {
                    item.copy(
                        photoFileNames = updatedPhotos,
                        canAnalyzePhotos = photoAnalysisCoordinator.canAnalyze(updatedPhotos),
                        photoAnalysisError = if (remainingEmpty) null else item.photoAnalysisError,
                        suggestedItemType = if (remainingEmpty) null else item.suggestedItemType
                    )
                } else {
                    item
                }
            }
            state.copy(
                items = updatedItems,
                hasUnsavedChanges = hasChanges(
                    slot = state.slot,
                    consumedAt = state.consumedAt,
                    location = state.location,
                    items = updatedItems
                )
            )
        }
        if (remainingEmpty) {
            targetLocalId?.let(photoAnalysisCoordinator::cancelByLocalId)
        }
        // Delete immediately only if this photo was added during this unsaved session.
        if (removed && draftController.removeUncommittedPhoto(fileName)) {
            photoStore?.deletePhotos(listOf(fileName))
        }
        persistDraft()
    }

    fun describePhotos(itemIndex: Int = 0) {
        photoAnalysisCoordinator.describePhotos(itemIndex)
    }

    fun cancelPhotoAnalysis(itemIndex: Int = 0) {
        photoAnalysisCoordinator.cancel(itemIndex)
    }

    fun onAcceptSuggestedItemType(itemIndex: Int = 0) {
        val suggested = _uiState.value.items.getOrNull(itemIndex)?.suggestedItemType ?: return
        signalEventCollector.record(
            SignalEventDraft.aiTypeSuggestionOutcome(itemType = suggested, accepted = true)
        )
        onItemTypeChange(suggested, itemIndex)
    }

    fun onDismissSuggestedItemType(itemIndex: Int = 0) {
        val suggested = _uiState.value.items.getOrNull(itemIndex)?.suggestedItemType
        if (suggested != null) {
            signalEventCollector.record(
                SignalEventDraft.aiTypeSuggestionOutcome(itemType = suggested, accepted = false)
            )
        }
        _uiState.update { state ->
            if (itemIndex !in state.items.indices) return@update state
            state.copy(
                items = state.items.mapIndexed { idx, item ->
                    if (idx == itemIndex) item.copy(suggestedItemType = null) else item
                }
            )
        }
    }

    fun undoDescriptionReplace() {
        val pending = _uiState.value.pendingDescriptionUndo ?: return
        _uiState.value.items.getOrNull(pending.itemIndex)?.let { item ->
            photoAnalysisCoordinator.markRevertedByUndo(item.localId)
        }
        _uiState.update { state ->
            if (pending.itemIndex !in state.items.indices) return@update state.copy(pendingDescriptionUndo = null)
            val updatedItems = state.items.mapIndexed { idx, item ->
                if (idx == pending.itemIndex) item.copy(description = pending.previousDescription) else item
            }
            state.copy(
                items = updatedItems,
                pendingDescriptionUndo = null,
                hasUnsavedChanges = hasChanges(
                    slot = state.slot,
                    consumedAt = state.consumedAt,
                    location = state.location,
                    items = updatedItems
                )
            )
        }
        persistDraft()
    }

    fun dismissDescriptionUndo(eventId: Long) {
        _uiState.update { state ->
            if (state.pendingDescriptionUndo?.eventId == eventId) {
                state.copy(pendingDescriptionUndo = null)
            } else {
                state
            }
        }
    }

    /** Throws away this editing session: its draft and any photos that were never saved to an entry. */
    fun discardDraft() {
        photoAnalysisCoordinator.cancelAll()
        val toDelete = draftController.discardDraft()
        if (toDelete.isNotEmpty()) {
            photoStore?.deletePhotos(toDelete)
        }
    }

    fun save() {
        saveCoordinator.save()
    }

    /** Logs the linked planned entry immediately as planned, discarding any unsaved editor draft or photos. */
    fun logPlannedEntryNow() {
        saveCoordinator.logPlannedEntryNow()
    }

    fun delete() {
        saveCoordinator.delete()
    }

    private fun updateItemAt(itemIndex: Int, transform: (EditorItemUiState) -> EditorItemUiState) {
        _uiState.update { state ->
            if (itemIndex !in state.items.indices) return@update state
            val updatedItems = state.items.mapIndexed { idx, item ->
                if (idx == itemIndex) transform(item) else item
            }
            state.copy(
                items = updatedItems,
                hasUnsavedChanges = hasChanges(
                    slot = state.slot,
                    consumedAt = state.consumedAt,
                    location = state.location,
                    items = updatedItems
                )
            )
        }
        persistDraft()
    }

    private fun launchLoad(block: suspend () -> EditorLoadResult) {
        loadJob?.cancel()
        loadJob = viewModelScope.launch {
            val result = try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                _uiState.update { it.copy(isLoading = false, loadError = true) }
                return@launch
            }
            when (result) {
                EditorLoadResult.EntryNotFound -> {
                    _uiState.update { it.copy(isLoading = false, loadError = false) }
                    _events.send(EditorEvent.NotFound)
                }

                is EditorLoadResult.Loaded -> {
                    baseline = result.baseline
                    activePlannedEntryId = result.activePlannedEntryId
                    val lateAdditions = drainPendingCameraAdditions()
                    val finalItems = if (lateAdditions.isNotEmpty()) {
                        loader.applyPendingCameraAdditions(result.uiState.items, lateAdditions)
                    } else {
                        result.uiState.items
                    }.map { item ->
                        item.copy(canAnalyzePhotos = photoAnalysisCoordinator.canAnalyze(item.photoFileNames))
                    }
                    _uiState.update { current ->
                        result.uiState.copy(
                            loadError = false,
                            items = finalItems,
                            quickPickSavedMeals = current.quickPickSavedMeals,
                            hasUnsavedChanges = hasChanges(
                                slot = result.uiState.slot,
                                consumedAt = result.uiState.consumedAt,
                                location = result.uiState.location,
                                items = finalItems
                            )
                        )
                    }
                    if (result.shouldPersistDraft || lateAdditions.isNotEmpty()) {
                        persistDraft()
                    }
                    if (result.shouldAutoAnalyze) {
                        photoAnalysisCoordinator.maybeStartAutoAnalysisForAll()
                    }
                }
            }
        }
    }

    private fun drainPendingCameraAdditions(): List<Pair<Int, List<String>>> {
        if (pendingCameraAdditions.isEmpty()) return emptyList()
        val copy = pendingCameraAdditions.toList()
        pendingCameraAdditions.clear()
        return copy
    }

    private fun persistDraft() {
        val state = _uiState.value
        if (state.isLoading) return
        draftController.persistDraft(
            slot = state.slot,
            consumedAt = state.consumedAt,
            initialConsumedAt = baseline.consumedAt,
            location = state.location,
            items = state.items
        )
    }

    private fun hasChanges(
        slot: EntrySlot?,
        consumedAt: Instant,
        location: EntryLocation?,
        items: List<EditorItemUiState>
    ): Boolean = baseline.hasChanges(
        isNewUnplannedEntry = entryId == null && activePlannedEntryId == null,
        initialItemType = initialItemType,
        slot = slot,
        consumedAt = consumedAt,
        location = location,
        items = items
    )

    fun onDownloadPendingPhoto(itemIndex: Int, photoUuid: String) {
        pendingPhotoController.onDownloadPendingPhoto(itemIndex, photoUuid)
    }

    fun onRemovePendingPhoto(itemIndex: Int, photoUuid: String) {
        pendingPhotoController.onRemovePendingPhoto(itemIndex, photoUuid)
    }

    companion object {
        fun factory(
            entryId: Long?,
            initialItemType: ItemType = ItemType.FOOD,
            initialSlot: EntrySlot? = null,
            startWithNewItem: Boolean = false,
            entryRepository: EntryRepository,
            entryDraftRepository: EntryDraftRepository? = null,
            photoStore: PhotoStore? = null,
            photoAnalyzer: PhotoAnalyzer? = null,
            aiPreferencesStore: AiPreferencesStore? = null,
            locale: Locale = Locale.getDefault(),
            initialPhotoFileNames: List<String> = emptyList(),
            clock: Clock = Clock.systemUTC(),
            plannedEntryId: Long? = null,
            plannedEntryRepository: PlannedEntryRepository? = null,
            zoneId: ZoneId = ZoneId.systemDefault(),
            entrySource: SignalEntrySource = SignalEntrySource.TEXT_FIRST,
            signalEventCollector: SignalEventCollector = NoOpSignalEventCollector,
            foodAutocompleteRepository: FoodAutocompleteRepository? = null,
            mealBalanceEngine: MealBalanceEngine? = null,
            mealBalancePreferencesStore: MealBalancePreferencesStore = InMemoryMealBalancePreferencesStore(),
            mealBalanceOverrideRepository: MealBalanceOverrideRepository? = null,
            syncEngine: SyncEngine? = null,
            savedMealRepository: SavedMealRepository? = null,
            savedMealId: Long? = null,
            prefillDescription: String? = null,
            prefillPreparation: Preparation? = null
        ): ViewModelProvider.Factory = viewModelFactory {
            initializer {
                EditorViewModel(
                    entryId = entryId,
                    initialItemType = initialItemType,
                    initialSlot = initialSlot,
                    startWithNewItem = startWithNewItem,
                    entryRepository = entryRepository,
                    entryDraftRepository = entryDraftRepository,
                    photoStore = photoStore,
                    photoAnalyzer = photoAnalyzer,
                    aiPreferencesStore = aiPreferencesStore,
                    locale = locale,
                    initialPhotoFileNames = initialPhotoFileNames,
                    clock = clock,
                    savedStateHandle = createSavedStateHandle(),
                    plannedEntryId = plannedEntryId,
                    plannedEntryRepository = plannedEntryRepository,
                    zoneId = zoneId,
                    entrySource = entrySource,
                    signalEventCollector = signalEventCollector,
                    foodAutocompleteRepository = foodAutocompleteRepository,
                    mealBalanceEngine = mealBalanceEngine,
                    mealBalancePreferencesStore = mealBalancePreferencesStore,
                    mealBalanceOverrideRepository = mealBalanceOverrideRepository,
                    syncEngine = syncEngine,
                    savedMealRepository = savedMealRepository,
                    savedMealId = savedMealId,
                    prefillDescription = prefillDescription,
                    prefillPreparation = prefillPreparation
                )
            }
        }
    }
}
