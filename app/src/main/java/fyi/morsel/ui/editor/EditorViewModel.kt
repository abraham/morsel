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
import fyi.morsel.data.LogEntry
import fyi.morsel.data.NewItemInput
import fyi.morsel.data.PlannedEntryRepository
import fyi.morsel.data.PlannedEntryStatus
import fyi.morsel.data.Preparation
import fyi.morsel.data.UpdateItemInput
import fyi.morsel.data.ai.AiPreferencesStore
import fyi.morsel.data.ai.PhotoAnalyzer
import fyi.morsel.data.autocomplete.ActiveClauseParser
import fyi.morsel.data.autocomplete.FoodAutocompleteQueryContext
import fyi.morsel.data.autocomplete.FoodAutocompleteRepository
import fyi.morsel.data.autocomplete.FoodAutocompleteRequest
import fyi.morsel.data.autocomplete.FoodAutocompleteSuggestion
import fyi.morsel.data.autocomplete.FoodAutocompleteSurface
import fyi.morsel.data.balance.InMemoryMealBalancePreferencesStore
import fyi.morsel.data.balance.MealBalanceCalculator
import fyi.morsel.data.balance.MealBalanceEngine
import fyi.morsel.data.balance.MealBalanceOverrideRepository
import fyi.morsel.data.balance.MealBalancePreferencesStore
import fyi.morsel.data.balance.SlotBalanceSummary
import fyi.morsel.data.balance.StoredMealBalanceOverrides
import fyi.morsel.data.photo.PhotoStore
import fyi.morsel.data.photo.fitPhotos
import fyi.morsel.data.signals.AiPrefillOutcome
import fyi.morsel.data.signals.NoOpSignalEventCollector
import fyi.morsel.data.signals.SignalEntrySource
import fyi.morsel.data.signals.SignalEventCollector
import fyi.morsel.data.signals.SignalEventDraft
import fyi.morsel.data.sync.SinglePhotoDownloadResult
import fyi.morsel.data.sync.SyncEngine
import fyi.morsel.ui.common.EditorPendingPhoto
import fyi.morsel.ui.common.PendingPhotoUiStatus
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class PhotoAnalysisError {
    NoFoodDetected,
    Failed
}

data class DescriptionUndoEvent(val eventId: Long, val itemIndex: Int, val previousDescription: String)

data class PlannedEntryBannerUiState(val plannedEntryId: Long, val slot: EntrySlot, val itemSummaries: List<String>)

data class EditorItemUiState(
    val localId: Int,
    val existingItemId: Long? = null,
    val itemType: ItemType = ItemType.FOOD,
    val preparation: Preparation? = null,
    val description: String = "",
    val photoFileNames: List<String> = emptyList(),
    val pendingPhotos: List<EditorPendingPhoto> = emptyList(),
    val canAnalyzePhotos: Boolean = false,
    val isAnalyzingPhotos: Boolean = false,
    val photoAnalysisError: PhotoAnalysisError? = null,
    val suggestedItemType: ItemType? = null
) {
    val remainingPhotoSlots: Int
        get() = (EntryRepository.MAX_PHOTOS_PER_ITEM - (photoFileNames.size + pendingPhotos.size)).coerceAtLeast(0)
}

data class EditorUiState(
    val isEditMode: Boolean,
    val isLoading: Boolean,
    val isSaving: Boolean = false,
    val isImportingPhoto: Boolean = false,
    val photoImportError: Boolean = false,
    val slot: EntrySlot? = null,
    val consumedAt: Instant,
    val location: EntryLocation? = null,
    val createdAt: Instant? = null,
    val updatedAt: Instant? = null,
    val items: List<EditorItemUiState> = listOf(EditorItemUiState(localId = 0)),
    val autocompleteItemIndex: Int? = null,
    val autocompleteSuggestions: List<FoodAutocompleteSuggestion> = emptyList(),
    val liveBalanceSummary: SlotBalanceSummary? = null,
    val plannedBanner: PlannedEntryBannerUiState? = null,
    val hasUnsavedChanges: Boolean = false,
    val actionError: EditorActionError? = null,
    val pendingDescriptionUndo: DescriptionUndoEvent? = null
) {
    val primaryItem: EditorItemUiState
        get() = items.firstOrNull() ?: EditorItemUiState(localId = 0)

    val isSingleItem: Boolean
        get() = items.size == 1

    fun canAddPhotoFor(itemIndex: Int): Boolean = !isLoading &&
        !isSaving &&
        !isImportingPhoto &&
        (items.getOrNull(itemIndex)?.remainingPhotoSlots ?: 0) > 0

    val canSave: Boolean
        get() = !isLoading &&
            !isSaving &&
            !isImportingPhoto &&
            items.isNotEmpty() &&
            items.all { it.description.isNotBlank() }
}

enum class EditorActionError {
    SaveFailed,
    DeleteFailed
}

sealed interface EditorEvent {
    data object Saved : EditorEvent
    data class SavedFromPlan(val plannedEntryId: Long) : EditorEvent
    data class Deleted(val entry: LogEntry) : EditorEvent
    data object NotFound : EditorEvent
}

private data class BaselineItemSnapshot(
    val existingItemId: Long?,
    val type: ItemType,
    val preparation: Preparation?,
    val description: String,
    val photoFileNames: List<String>
)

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
    private var baselineSlot: EntrySlot? = initialSlot
    private var initialConsumedAt: Instant = clock.instant().truncatedTo(ChronoUnit.MILLIS)
    private var initialLocation: EntryLocation? = null
    private var baselineItems: List<BaselineItemSnapshot> = listOf(
        BaselineItemSnapshot(
            existingItemId = null,
            type = initialItemType,
            preparation = null,
            description = "",
            photoFileNames = emptyList()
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
                consumedAt = initialConsumedAt,
                items = initialItems,
                hasUnsavedChanges = hasChanges(
                    slot = initialSlot,
                    consumedAt = initialConsumedAt,
                    location = null,
                    items = initialItems
                )
            )
        } else {
            EditorUiState(
                isEditMode = entryId != null,
                isLoading = true,
                slot = initialSlot,
                consumedAt = initialConsumedAt,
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

    init {
        if (entryId != null) {
            loadEntry(entryId)
        } else if (shouldLoadPlannedEntry && plannedEntryId != null) {
            loadPlannedEntry(plannedEntryId)
        } else if (draftController.isRestoredSession) {
            restoreNewEntryDraft()
        }
        photoAnalysisCoordinator.initialize()
        observeAutocomplete()
        observeLiveMealBalance()
    }

    @OptIn(FlowPreview::class)
    private fun observeLiveMealBalance() {
        val engine = mealBalanceEngine ?: return
        viewModelScope.launch {
            mealBalancePreferencesStore.getPreferences()
            engine.warmUp()
        }
        viewModelScope.launch {
            combine(
                _uiState.map { state ->
                    Triple(
                        state.slot,
                        state.items.map { it.itemType to it.description },
                        state.isLoading
                    )
                }.distinctUntilChanged().debounce(LIVE_BALANCE_DEBOUNCE_MS),
                mealBalancePreferencesStore.preferences,
                engine.parser,
                mealBalanceOverrideRepository?.observeOverrides() ?: flowOf(StoredMealBalanceOverrides())
            ) { (slot, items, isLoading), prefs, parser, storedOverrides ->
                if (!prefs.highlightsEnabled || isLoading || items.all { it.second.isBlank() }) {
                    null
                } else {
                    val overrides = storedOverrides.phraseOnly()
                    val parsed = items
                        .filter { it.second.isNotBlank() }
                        .map { (type, description) ->
                            parser.parseItem(description = description, itemType = type, overrides = overrides)
                        }
                    MealBalanceCalculator.evaluateSlot(slot = slot, parsedItems = parsed)
                }
            }
                .flowOn(computationDispatcher)
                .collect { summary ->
                    _uiState.update { state ->
                        if (state.liveBalanceSummary == summary) state else state.copy(liveBalanceSummary = summary)
                    }
                }
        }
    }

    private fun observeAutocomplete() {
        val repo = foodAutocompleteRepository ?: return
        viewModelScope.launch {
            val requestFlow = combine(
                _uiState.map { state -> Triple(state.items, state.slot, state.isSaving || state.isLoading) }
                    .distinctUntilChanged(),
                focusedItemIndex,
                suppressedAutocomplete
            ) { (items, slot, disabled), focusedIndex, suppressed ->
                val item = if (disabled || focusedIndex == null) null else items.getOrNull(focusedIndex)
                if (item == null || (suppressed != null && suppressed == (focusedIndex to item.description))) {
                    null
                } else {
                    FoodAutocompleteRequest(
                        query = item.description,
                        context = FoodAutocompleteQueryContext(
                            itemType = item.itemType,
                            slot = slot,
                            surface = FoodAutocompleteSurface.ITEM_EDITOR,
                            limit = if (item.description.isBlank()) {
                                FoodAutocompleteQueryContext.DEFAULT_EMPTY_RECENTS_LIMIT
                            } else {
                                FoodAutocompleteQueryContext.DEFAULT_LIMIT
                            }
                        )
                    )
                }
            }

            repo.observeSuggestionsFor(requestFlow).collect { suggestions ->
                val activeIndex = if (suggestions.isEmpty()) null else focusedItemIndex.value
                _uiState.update { state ->
                    if (state.autocompleteItemIndex == activeIndex && state.autocompleteSuggestions == suggestions) {
                        state
                    } else {
                        state.copy(
                            autocompleteItemIndex = activeIndex,
                            autocompleteSuggestions = suggestions
                        )
                    }
                }
            }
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
                        description = suggestion.insertText,
                        photoAnalysisError = null,
                        suggestedItemType = null
                    )
                } else {
                    item
                }
            }
            state.copy(
                items = updatedItems,
                autocompleteSuggestions = emptyList(),
                hasUnsavedChanges = hasChanges(
                    slot = state.slot,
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
        val target = _uiState.value.items.getOrNull(itemIndex) ?: return
        val slots = target.remainingPhotoSlots
        if (slots <= 0 || uris.isEmpty() || _uiState.value.isImportingPhoto) return
        val toImport = uris.take(slots)

        _uiState.update { it.copy(isImportingPhoto = true, photoImportError = false) }
        viewModelScope.launch {
            val result = store.importUris(toImport)
            addPhotos(
                fileNames = result.fileNames,
                itemIndex = itemIndex,
                importFailed = result.failures.isNotEmpty(),
                finishesPickerImport = true
            )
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
        val state = _uiState.value
        if (!state.canSave) return

        photoAnalysisCoordinator.cancelAll()
        _uiState.update { it.copy(isSaving = true, actionError = null) }
        viewModelScope.launch {
            try {
                var loggedFromPlanId: Long? = null
                val removedPhotoFileNames = draftController.closeDraftWithLock { draftId ->
                    val planId = activePlannedEntryId
                    val planRepo = plannedEntryRepository
                    if (entryId == null && planId != null && planRepo != null) {
                        planRepo.logPlannedEntryFromEditor(
                            plannedEntryId = planId,
                            slot = state.slot,
                            consumedAt = state.consumedAt,
                            location = state.location,
                            items = state.items.map { item ->
                                NewItemInput(
                                    type = item.itemType,
                                    preparation = item.preparation,
                                    description = item.description,
                                    photoFileNames = item.photoFileNames
                                )
                            },
                            discardDraftId = draftId,
                            zoneId = zoneId
                        )
                        loggedFromPlanId = planId
                        emptyList()
                    } else if (entryId == null) {
                        entryRepository.createEntry(
                            slot = state.slot,
                            consumedAt = state.consumedAt,
                            location = state.location,
                            items = state.items.map { item ->
                                NewItemInput(
                                    type = item.itemType,
                                    preparation = item.preparation,
                                    description = item.description,
                                    photoFileNames = item.photoFileNames
                                )
                            },
                            discardDraftId = draftId,
                            zoneId = zoneId
                        )
                        emptyList()
                    } else {
                        entryRepository.updateEntry(
                            entryId = entryId,
                            slot = state.slot,
                            consumedAt = state.consumedAt,
                            location = state.location,
                            items = state.items.map { item ->
                                UpdateItemInput(
                                    id = item.existingItemId,
                                    type = item.itemType,
                                    preparation = item.preparation,
                                    description = item.description,
                                    photoFileNames = item.photoFileNames
                                )
                            },
                            discardDraftId = draftId,
                            zoneId = zoneId
                        ).removedPhotoFileNames
                    }
                }
                if (removedPhotoFileNames.isNotEmpty()) {
                    photoStore?.deletePhotos(removedPhotoFileNames)
                }
                draftController.clearUncommittedPhotos()
                recordSaveSignals(state)
                val savedPlanId = loggedFromPlanId
                if (savedPlanId != null) {
                    _events.send(EditorEvent.SavedFromPlan(savedPlanId))
                } else {
                    _events.send(EditorEvent.Saved)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                _uiState.update { it.copy(actionError = EditorActionError.SaveFailed) }
            } finally {
                _uiState.update { it.copy(isSaving = false) }
            }
        }
    }

    /** Logs the linked planned entry immediately as planned, discarding any unsaved editor draft or photos. */
    fun logPlannedEntryNow() {
        val planId = activePlannedEntryId ?: return
        val planRepo = plannedEntryRepository ?: return
        if (_uiState.value.isSaving || _uiState.value.isLoading) return

        photoAnalysisCoordinator.cancelAll()
        _uiState.update { it.copy(isSaving = true, actionError = null) }
        viewModelScope.launch {
            try {
                val result = draftController.closeDraftWithLock { draftId ->
                    planRepo.logPlannedEntry(
                        plannedEntryId = planId,
                        zoneId = zoneId,
                        discardDraftId = draftId
                    )
                }
                val toDelete = draftController.clearUncommittedPhotos()
                if (toDelete.isNotEmpty()) {
                    photoStore?.deletePhotos(toDelete)
                }
                val loggedEntry = entryRepository.getEntry(result.entryId)
                if (loggedEntry != null) {
                    signalEventCollector.record(
                        SignalEventDraft.entrySaved(
                            primaryItemType = loggedEntry.items.firstOrNull()?.type ?: ItemType.FOOD,
                            entrySource = entrySource,
                            slot = loggedEntry.slot,
                            logDelayMs = Duration.between(loggedEntry.consumedAt, loggedEntry.createdAt).toMillis(),
                            itemCount = loggedEntry.items.size,
                            hasLocation = loggedEntry.location != null
                        )
                    )
                }
                _events.send(EditorEvent.SavedFromPlan(planId))
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                _uiState.update { it.copy(actionError = EditorActionError.SaveFailed) }
            } finally {
                _uiState.update { it.copy(isSaving = false) }
            }
        }
    }

    fun delete() {
        val targetId = entryId ?: return
        if (_uiState.value.isSaving) return

        photoAnalysisCoordinator.cancelAll()
        _uiState.update { it.copy(isSaving = true, actionError = null) }
        viewModelScope.launch {
            try {
                val deleted = draftController.closeDraftWithLock { draftId ->
                    entryRepository.deleteEntry(targetId, discardDraftId = draftId)
                }
                // Clean up any newly added uncommitted photos that weren't part of the saved entry.
                val uncommittedToDelete = draftController.clearUncommittedPhotos()
                if (uncommittedToDelete.isNotEmpty()) {
                    photoStore?.deletePhotos(uncommittedToDelete)
                }
                if (deleted != null) {
                    signalEventCollector.record(
                        SignalEventDraft.entryDeleted(
                            primaryItemType = deleted.items.firstOrNull()?.type ?: ItemType.FOOD,
                            slot = deleted.slot,
                            itemCount = deleted.items.size
                        )
                    )
                    _events.send(EditorEvent.Deleted(deleted))
                } else {
                    _events.send(EditorEvent.NotFound)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                _uiState.update { it.copy(actionError = EditorActionError.DeleteFailed) }
            } finally {
                _uiState.update { it.copy(isSaving = false) }
            }
        }
    }

    private fun recordSaveSignals(state: EditorUiState) {
        val primaryItemType = state.items.firstOrNull()?.itemType ?: ItemType.FOOD
        if (entryId == null) {
            signalEventCollector.record(
                SignalEventDraft.entrySaved(
                    primaryItemType = primaryItemType,
                    entrySource = entrySource,
                    slot = state.slot,
                    logDelayMs = Duration.between(state.consumedAt, clock.instant()).toMillis(),
                    itemCount = state.items.size,
                    hasLocation = state.location != null
                )
            )
        } else {
            signalEventCollector.record(
                SignalEventDraft.entryEdited(
                    primaryItemType = primaryItemType,
                    slot = state.slot,
                    itemCount = state.items.size,
                    consumedAtChanged = state.consumedAt != initialConsumedAt
                )
            )
        }

        val prefillRecords = photoAnalysisCoordinator.consumePrefillRecords()
        for (item in state.items) {
            val record = prefillRecords[item.localId] ?: continue
            val trimmed = item.description.trim()
            val outcome = when {
                record.revertedByUndo || trimmed.isEmpty() -> AiPrefillOutcome.AI_CLEARED
                trimmed == record.generatedDescription -> AiPrefillOutcome.AI_ACCEPTED_UNCHANGED
                else -> AiPrefillOutcome.AI_EDITED
            }
            signalEventCollector.record(
                SignalEventDraft.aiPrefillOutcome(
                    itemType = item.itemType,
                    outcome = outcome,
                    slot = state.slot,
                    autoPrefill = record.autoPrefill
                )
            )
        }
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

    private fun loadPlannedEntry(id: Long) {
        viewModelScope.launch {
            val plan = plannedEntryRepository?.getPlannedEntry(id)
                ?.takeIf { it.status == PlannedEntryStatus.PLANNED }
            if (plan == null) {
                // Plan was already logged, skipped, or deleted; fall back to normal new-entry flow.
                restoreNewEntryDraft()
                return@launch
            }
            activePlannedEntryId = plan.id
            val today = LocalDate.now(clock.withZone(zoneId))
            val defaultConsumedAt = if (plan.plannedDate == today) {
                clock.instant().truncatedTo(ChronoUnit.MILLIS)
            } else {
                plan.plannedDate.atTime(plan.effectiveTime).atZone(zoneId).toInstant()
            }
            baselineSlot = plan.slot
            initialConsumedAt = defaultConsumedAt
            initialLocation = null
            val sortedPlanItems = plan.items.sortedBy { it.position }
            baselineItems = sortedPlanItems.map { item ->
                BaselineItemSnapshot(
                    existingItemId = null,
                    type = item.type,
                    preparation = null,
                    description = item.description.trim(),
                    photoFileNames = emptyList()
                )
            }

            val draft = draftController.loadRestoredDraft()?.takeIf { it.entryId == null }
            val slot = if (draft != null) draft.slot else plan.slot
            val consumedAt = draft?.consumedAt ?: defaultConsumedAt
            val location = draft?.location
            val loadedItems = if (draft != null && draft.items.isNotEmpty()) {
                draft.items.map { item ->
                    EditorItemUiState(
                        localId = nextLocalItemId++,
                        existingItemId = null,
                        itemType = item.type,
                        preparation = item.preparation,
                        description = item.description,
                        photoFileNames = item.photoFileNames,
                        canAnalyzePhotos = photoAnalysisCoordinator.canAnalyze(item.photoFileNames)
                    )
                }
            } else {
                sortedPlanItems.mapIndexed { index, item ->
                    val attachedPhotos = if (index == 0) draftController.initialUncommittedPhotos else emptyList()
                    EditorItemUiState(
                        localId = nextLocalItemId++,
                        existingItemId = null,
                        itemType = item.type,
                        preparation = null,
                        description = item.description,
                        photoFileNames = attachedPhotos,
                        canAnalyzePhotos = photoAnalysisCoordinator.canAnalyze(attachedPhotos)
                    )
                }
            }
            val hadPendingCamera = pendingCameraAdditions.isNotEmpty()
            val mergedItems = applyPendingCameraAdditions(loadedItems)
            _uiState.value = EditorUiState(
                isEditMode = false,
                isLoading = false,
                slot = slot,
                consumedAt = consumedAt,
                location = location,
                items = mergedItems,
                plannedBanner = PlannedEntryBannerUiState(
                    plannedEntryId = plan.id,
                    slot = plan.slot,
                    itemSummaries = sortedPlanItems.map { it.description }
                ),
                hasUnsavedChanges = hasChanges(
                    slot = slot,
                    consumedAt = consumedAt,
                    location = location,
                    items = mergedItems
                )
            )
            if (hadPendingCamera || draftController.initialUncommittedPhotos.isNotEmpty()) persistDraft()
            photoAnalysisCoordinator.maybeStartAutoAnalysisForAll()
        }
    }

    private fun restoreNewEntryDraft() {
        viewModelScope.launch {
            val draft = draftController.loadRestoredDraft()?.takeIf { it.entryId == null }
            draft?.let { initialConsumedAt = it.initialConsumedAt }
            val slot = if (draft != null) draft.slot else initialSlot
            val consumedAt = draft?.consumedAt ?: initialConsumedAt
            val location = draft?.location
            val restoredItems = if (draft != null && draft.items.isNotEmpty()) {
                draft.items.map { item ->
                    EditorItemUiState(
                        localId = nextLocalItemId++,
                        existingItemId = null,
                        itemType = item.type,
                        preparation = item.preparation,
                        description = item.description,
                        photoFileNames = item.photoFileNames,
                        canAnalyzePhotos = photoAnalysisCoordinator.canAnalyze(item.photoFileNames)
                    )
                }
            } else {
                listOf(
                    EditorItemUiState(
                        localId = nextLocalItemId++,
                        itemType = initialItemType,
                        photoFileNames = draftController.initialUncommittedPhotos,
                        canAnalyzePhotos = photoAnalysisCoordinator.canAnalyze(draftController.initialUncommittedPhotos)
                    )
                )
            }
            val mergedItems = applyPendingCameraAdditions(restoredItems)
            _uiState.value = EditorUiState(
                isEditMode = false,
                isLoading = false,
                slot = slot,
                consumedAt = consumedAt,
                location = location,
                items = mergedItems,
                hasUnsavedChanges = hasChanges(
                    slot = slot,
                    consumedAt = consumedAt,
                    location = location,
                    items = mergedItems
                )
            )
            persistDraft()
            photoAnalysisCoordinator.maybeStartAutoAnalysisForAll()
        }
    }

    private fun loadEntry(id: Long) {
        viewModelScope.launch {
            val entry = entryRepository.getEntry(id)
            if (entry == null) {
                _uiState.update { it.copy(isLoading = false) }
                _events.send(EditorEvent.NotFound)
                return@launch
            }
            baselineSlot = entry.slot
            initialConsumedAt = entry.consumedAt
            initialLocation = entry.location
            baselineItems = entry.items.map { item ->
                BaselineItemSnapshot(
                    existingItemId = item.id,
                    type = item.type,
                    preparation = item.preparation,
                    description = item.description,
                    photoFileNames = item.photos.map { it.fileName }
                )
            }
            val draft = draftController.loadRestoredDraft()?.takeIf { it.entryId == id }
            val slot = if (draft != null) draft.slot else entry.slot
            val consumedAt = draft?.consumedAt ?: entry.consumedAt
            val location = if (draft != null) draft.location else entry.location
            val loadedItems = if (draft != null && draft.items.isNotEmpty()) {
                draft.items.map { item ->
                    EditorItemUiState(
                        localId = nextLocalItemId++,
                        existingItemId = item.itemId,
                        itemType = item.type,
                        preparation = item.preparation,
                        description = item.description,
                        photoFileNames = item.photoFileNames,
                        canAnalyzePhotos = photoAnalysisCoordinator.canAnalyze(item.photoFileNames)
                    )
                }
            } else {
                val base = entry.items.map { item ->
                    val photos = item.photos.map { it.fileName }
                    val pending = item.pendingPhotos.map { p ->
                        EditorPendingPhoto(uuid = p.uuid, blobId = p.blobId)
                    }
                    EditorItemUiState(
                        localId = nextLocalItemId++,
                        existingItemId = item.id,
                        itemType = item.type,
                        preparation = item.preparation,
                        description = item.description,
                        photoFileNames = photos,
                        pendingPhotos = pending,
                        canAnalyzePhotos = photoAnalysisCoordinator.canAnalyze(photos)
                    )
                }
                if (startWithNewItem) {
                    base + EditorItemUiState(localId = nextLocalItemId++, itemType = initialItemType)
                } else {
                    base
                }
            }
            val hadPendingCamera = pendingCameraAdditions.isNotEmpty()
            val mergedItems = applyPendingCameraAdditions(loadedItems)
            _uiState.value = EditorUiState(
                isEditMode = true,
                isLoading = false,
                slot = slot,
                consumedAt = consumedAt,
                location = location,
                createdAt = entry.createdAt,
                updatedAt = entry.updatedAt,
                items = mergedItems,
                hasUnsavedChanges = hasChanges(
                    slot = slot,
                    consumedAt = consumedAt,
                    location = location,
                    items = mergedItems
                )
            )
            if (hadPendingCamera || startWithNewItem) persistDraft()
        }
    }

    private fun applyPendingCameraAdditions(baseItems: List<EditorItemUiState>): List<EditorItemUiState> {
        if (pendingCameraAdditions.isEmpty() || baseItems.isEmpty()) return baseItems
        val mutable = baseItems.toMutableList()
        for ((index, files) in pendingCameraAdditions) {
            val resolvedIndex = index.coerceIn(0, mutable.lastIndex)
            val current = mutable[resolvedIndex]
            val merged = (current.photoFileNames + files).distinct().take(EntryRepository.MAX_PHOTOS_PER_ITEM)
            mutable[resolvedIndex] = current.copy(
                photoFileNames = merged,
                canAnalyzePhotos = photoAnalysisCoordinator.canAnalyze(merged)
            )
        }
        pendingCameraAdditions.clear()
        return mutable
    }

    private fun persistDraft() {
        val state = _uiState.value
        if (state.isLoading) return
        draftController.persistDraft(
            slot = state.slot,
            consumedAt = state.consumedAt,
            initialConsumedAt = initialConsumedAt,
            location = state.location,
            items = state.items
        )
    }

    private fun hasChanges(
        slot: EntrySlot?,
        consumedAt: Instant,
        location: EntryLocation?,
        items: List<EditorItemUiState>
    ): Boolean = if (entryId == null && activePlannedEntryId == null) {
        slot != baselineSlot ||
            consumedAt != initialConsumedAt ||
            location != null ||
            items.size != 1 ||
            items.first().itemType != initialItemType ||
            items.first().preparation != null ||
            items.first().description.isNotBlank() ||
            items.first().photoFileNames.isNotEmpty()
    } else {
        slot != baselineSlot ||
            consumedAt != initialConsumedAt ||
            location != initialLocation ||
            items.map {
                BaselineItemSnapshot(
                    existingItemId = it.existingItemId,
                    type = it.itemType,
                    preparation = it.preparation,
                    description = it.description.trim(),
                    photoFileNames = it.photoFileNames
                )
            } != baselineItems
    }

    fun onDownloadPendingPhoto(itemIndex: Int, photoUuid: String) {
        val engine = syncEngine ?: return
        val targetItem = _uiState.value.items.getOrNull(itemIndex) ?: return
        val localId = targetItem.localId
        updatePendingPhotoStatus(localId, photoUuid, PendingPhotoUiStatus.DOWNLOADING)

        viewModelScope.launch {
            when (val result = engine.downloadPhotoNow(photoUuid)) {
                is SinglePhotoDownloadResult.Downloaded -> {
                    attachDownloadedPendingPhoto(localId, photoUuid, result.fileName)
                }

                is SinglePhotoDownloadResult.AlreadyPresent -> {
                    attachDownloadedPendingPhoto(localId, photoUuid, result.fileName)
                }

                SinglePhotoDownloadResult.Unavailable -> {
                    updatePendingPhotoStatus(localId, photoUuid, PendingPhotoUiStatus.UNAVAILABLE)
                }

                SinglePhotoDownloadResult.NotFoundLocally -> {
                    removePendingPhotoFromUi(localId, photoUuid)
                }

                is SinglePhotoDownloadResult.TransientError,
                is SinglePhotoDownloadResult.IntegrityError -> {
                    updatePendingPhotoStatus(localId, photoUuid, PendingPhotoUiStatus.PENDING)
                }
            }
        }
    }

    fun onRemovePendingPhoto(itemIndex: Int, photoUuid: String) {
        val targetItem = _uiState.value.items.getOrNull(itemIndex) ?: return
        removePendingPhotoFromUi(targetItem.localId, photoUuid)
        viewModelScope.launch {
            entryRepository.deletePendingPhoto(photoUuid)
        }
    }

    private fun updatePendingPhotoStatus(localId: Int, photoUuid: String, status: PendingPhotoUiStatus) {
        _uiState.update { state ->
            state.copy(
                items = state.items.map { item ->
                    if (item.localId != localId) {
                        item
                    } else {
                        item.copy(
                            pendingPhotos = item.pendingPhotos.map { p ->
                                if (p.uuid == photoUuid) p.copy(status = status) else p
                            }
                        )
                    }
                }
            )
        }
    }

    private fun attachDownloadedPendingPhoto(localId: Int, photoUuid: String, fileName: String) {
        _uiState.update { state ->
            state.copy(
                items = state.items.map { item ->
                    if (item.localId != localId) {
                        item
                    } else {
                        val updatedFiles = if (fileName in item.photoFileNames) {
                            item.photoFileNames
                        } else {
                            item.photoFileNames + fileName
                        }
                        item.copy(
                            photoFileNames = updatedFiles,
                            pendingPhotos = item.pendingPhotos.filterNot { it.uuid == photoUuid },
                            canAnalyzePhotos = photoAnalysisCoordinator.canAnalyze(updatedFiles)
                        )
                    }
                }
            )
        }
    }

    private fun removePendingPhotoFromUi(localId: Int, photoUuid: String) {
        _uiState.update { state ->
            state.copy(
                items = state.items.map { item ->
                    if (item.localId != localId) {
                        item
                    } else {
                        item.copy(pendingPhotos = item.pendingPhotos.filterNot { it.uuid == photoUuid })
                    }
                }
            )
        }
    }

    companion object {
        private const val LIVE_BALANCE_DEBOUNCE_MS = 100L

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
            syncEngine: SyncEngine? = null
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
                    syncEngine = syncEngine
                )
            }
        }
    }
}
