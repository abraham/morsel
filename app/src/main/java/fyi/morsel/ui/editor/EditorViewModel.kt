package fyi.morsel.ui.editor

import android.net.Uri
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import fyi.morsel.data.EntryDraft
import fyi.morsel.data.EntryDraftItem
import fyi.morsel.data.EntryDraftRepository
import fyi.morsel.data.EntryLocation
import fyi.morsel.data.EntryRepository
import fyi.morsel.data.EntrySlot
import fyi.morsel.data.ItemType
import fyi.morsel.data.LogEntry
import fyi.morsel.data.NewItemInput
import fyi.morsel.data.Origin
import fyi.morsel.data.PlannedEntryRepository
import fyi.morsel.data.PlannedEntryStatus
import fyi.morsel.data.UpdateItemInput
import fyi.morsel.data.ai.AiPreferencesStore
import fyi.morsel.data.ai.ItemTypeConfidence
import fyi.morsel.data.ai.PhotoAnalysisResult
import fyi.morsel.data.ai.PhotoAnalyzer
import fyi.morsel.data.photo.PhotoStore
import fyi.morsel.data.photo.fitPhotos
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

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
    val origin: Origin? = null,
    val description: String = "",
    val photoFileNames: List<String> = emptyList(),
    val canAnalyzePhotos: Boolean = false,
    val isAnalyzingPhotos: Boolean = false,
    val photoAnalysisError: PhotoAnalysisError? = null,
    val suggestedItemType: ItemType? = null
) {
    val remainingPhotoSlots: Int
        get() = (EntryRepository.MAX_PHOTOS_PER_ITEM - photoFileNames.size).coerceAtLeast(0)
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
    val origin: Origin?,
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
    private val savedStateHandle: SavedStateHandle,
    private val plannedEntryId: Long? = null,
    private val plannedEntryRepository: PlannedEntryRepository? = null,
    private val zoneId: ZoneId = ZoneId.systemDefault()
) : ViewModel() {
    // Unsaved edits must survive process death, which is common while the external Photo Picker is in the
    // foreground. SavedStateHandle bundles pass through system_server unencrypted, so they only hold an
    // opaque draft id and opaque photo file names; slot, descriptions, origins, times, and location live
    // in the encrypted database.
    private val isRestoredSession = savedStateHandle.get<Boolean>(KEY_HAS_DRAFT) == true
    private val draftId: String = savedStateHandle.get<String>(KEY_DRAFT_ID)
        ?: UUID.randomUUID().toString().also { savedStateHandle[KEY_DRAFT_ID] = it }

    private var activePlannedEntryId: Long? = null
    private var nextLocalItemId = 0
    private var baselineSlot: EntrySlot? = initialSlot
    private var initialConsumedAt: Instant = clock.instant().truncatedTo(ChronoUnit.MILLIS)
    private var initialLocation: EntryLocation? = null
    private var baselineItems: List<BaselineItemSnapshot> = listOf(
        BaselineItemSnapshot(
            existingItemId = null,
            type = initialItemType,
            origin = null,
            description = "",
            photoFileNames = emptyList()
        )
    )
    private val initialUncommitted = initialPhotoFileNames.take(EntryRepository.MAX_PHOTOS_PER_ITEM)
    private val uncommittedPhotoFileNames = LinkedHashSet<String>().apply {
        val restored = savedStateHandle.get<ArrayList<String>>(KEY_DRAFT_UNCOMMITTED_PHOTOS)
        addAll(
            if (isRestoredSession) {
                restored.orEmpty()
            } else if (entryId == null) {
                initialUncommitted
            } else {
                emptyList()
            }
        )
    }

    // Photos returned from the camera while loadEntry/restoreDraft is still in flight.
    private val pendingCameraAdditions = mutableListOf<Pair<Int, List<String>>>()

    private val shouldLoadPlannedEntry = entryId == null && plannedEntryId != null && plannedEntryRepository != null

    private val _uiState = MutableStateFlow(
        if (entryId == null && !isRestoredSession && !shouldLoadPlannedEntry) {
            val firstItem = EditorItemUiState(
                localId = nextLocalItemId++,
                itemType = initialItemType,
                photoFileNames = initialUncommitted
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

    // Draft writes go through a single collector so they apply in order, and the mutex lets save and
    // delete close the draft so a queued write can't recreate it after it was removed.
    private val draftWrites = MutableStateFlow<EntryDraft?>(null)
    private val draftMutex = Mutex()
    private var draftClosed = false
    private var aiAvailable = false
    private var autoDescribeEnabled = true
    private val analysisJobsByLocalId = HashMap<Int, Job>()
    private val autoAnalysisInFlightByLocalId = HashSet<Int>()
    private var nextDescriptionUndoId = 0L
    private val autoAnalyzedPhotoSets = LinkedHashSet<String>().apply {
        addAll(savedStateHandle.get<ArrayList<String>>(KEY_AUTO_ANALYZED_PHOTO_KEYS).orEmpty())
    }
    private val draftWriter: Job = viewModelScope.launch {
        draftWrites.filterNotNull().collect { draft ->
            draftMutex.withLock {
                if (!draftClosed) {
                    try {
                        entryDraftRepository?.saveDraft(draft)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        // Best effort: the in-memory edit is intact and the next change retries.
                    }
                }
            }
        }
    }

    init {
        if (entryId != null) {
            loadEntry(entryId)
        } else if (shouldLoadPlannedEntry && plannedEntryId != null) {
            loadPlannedEntry(plannedEntryId)
        } else if (isRestoredSession) {
            restoreNewEntryDraft()
        }
        if (photoAnalyzer != null) {
            viewModelScope.launch {
                val available = try {
                    photoAnalyzer.isAvailable()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    false
                }
                val prefs = try {
                    aiPreferencesStore?.getPreferences()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                }
                aiAvailable = available
                autoDescribeEnabled = prefs?.autoDescribePhotos ?: true
                _uiState.update { state ->
                    state.copy(
                        items = state.items.map { item ->
                            item.copy(canAnalyzePhotos = available && item.photoFileNames.isNotEmpty())
                        }
                    )
                }
                maybeStartAutoAnalysisForAll()
            }
        }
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
        cancelPhotoAnalysisByLocalId(removed.localId)

        val photosToDelete = removed.photoFileNames.filter { uncommittedPhotoFileNames.remove(it) }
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

    fun onOriginChange(origin: Origin?, itemIndex: Int = 0) {
        updateItemAt(itemIndex) { item ->
            item.copy(origin = origin)
        }
    }

    fun onDescriptionChange(description: String, itemIndex: Int = 0) {
        val targetItem = _uiState.value.items.getOrNull(itemIndex) ?: return
        // User typing immediately cancels in-flight auto-prefill on that item so input is never overwritten.
        if (targetItem.localId in autoAnalysisInFlightByLocalId && description.isNotBlank()) {
            cancelPhotoAnalysisByLocalId(targetItem.localId)
        }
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
            uncommittedPhotoFileNames.addAll(fileNames)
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
                        canAnalyzePhotos = aiAvailable && updatedPhotos.isNotEmpty()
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
        uncommittedPhotoFileNames.addAll(accepted)
        persistDraft()
        if (overflow.isNotEmpty()) {
            photoStore?.deletePhotos(overflow)
        }
        targetLocalId?.let(::maybeStartAutoAnalysisForItem)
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
                        canAnalyzePhotos = aiAvailable && updatedPhotos.isNotEmpty(),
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
            targetLocalId?.let(::cancelPhotoAnalysisByLocalId)
        }
        // Delete immediately only if this photo was added during this unsaved session.
        if (removed && uncommittedPhotoFileNames.remove(fileName)) {
            photoStore?.deletePhotos(listOf(fileName))
        }
        persistDraft()
    }

    fun describePhotos(itemIndex: Int = 0) {
        val state = _uiState.value
        val item = state.items.getOrNull(itemIndex) ?: return
        if (!aiAvailable || item.photoFileNames.isEmpty() || state.isSaving) return
        startPhotoAnalysis(localId = item.localId, photoFileNames = item.photoFileNames, isManual = true)
    }

    fun cancelPhotoAnalysis(itemIndex: Int = 0) {
        val item = _uiState.value.items.getOrNull(itemIndex) ?: return
        cancelPhotoAnalysisByLocalId(item.localId)
    }

    fun onAcceptSuggestedItemType(itemIndex: Int = 0) {
        val suggested = _uiState.value.items.getOrNull(itemIndex)?.suggestedItemType ?: return
        onItemTypeChange(suggested, itemIndex)
    }

    fun onDismissSuggestedItemType(itemIndex: Int = 0) {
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

    private fun cancelAllPhotoAnalyses() {
        analysisJobsByLocalId.values.forEach { it.cancel() }
        analysisJobsByLocalId.clear()
        autoAnalysisInFlightByLocalId.clear()
        _uiState.update { state ->
            state.copy(items = state.items.map { it.copy(isAnalyzingPhotos = false) })
        }
    }

    private fun cancelPhotoAnalysisByLocalId(localId: Int) {
        analysisJobsByLocalId.remove(localId)?.cancel()
        autoAnalysisInFlightByLocalId.remove(localId)
        _uiState.update { state ->
            state.copy(
                items = state.items.map { item ->
                    if (item.localId == localId) item.copy(isAnalyzingPhotos = false) else item
                }
            )
        }
    }

    private fun maybeStartAutoAnalysisForAll() {
        for (item in _uiState.value.items) {
            maybeStartAutoAnalysisForItem(item.localId)
        }
    }

    private fun maybeStartAutoAnalysisForItem(localId: Int) {
        val state = _uiState.value
        val item = state.items.firstOrNull { it.localId == localId } ?: return
        // Auto-prefill applies only to new entries or newly added items (existingItemId == null).
        if ((entryId != null && item.existingItemId != null) || state.isLoading || !aiAvailable ||
            !autoDescribeEnabled
        ) {
            return
        }
        if (item.photoFileNames.isEmpty() || item.description.isNotBlank()) return
        if (analysisJobsByLocalId[localId]?.isActive == true) return
        val photoKey = item.photoFileNames.joinToString(",")
        if (photoKey in autoAnalyzedPhotoSets) return

        autoAnalyzedPhotoSets.add(photoKey)
        savedStateHandle[KEY_AUTO_ANALYZED_PHOTO_KEYS] = ArrayList(autoAnalyzedPhotoSets)
        startPhotoAnalysis(localId = localId, photoFileNames = item.photoFileNames, isManual = false)
    }

    private fun startPhotoAnalysis(localId: Int, photoFileNames: List<String>, isManual: Boolean) {
        val analyzer = photoAnalyzer ?: return
        analysisJobsByLocalId.remove(localId)?.cancel()
        val previousDescription = _uiState.value.items.firstOrNull { it.localId == localId }?.description.orEmpty()
        if (!isManual) {
            autoAnalysisInFlightByLocalId.add(localId)
        } else {
            autoAnalysisInFlightByLocalId.remove(localId)
        }
        _uiState.update { state ->
            state.copy(
                items = state.items.map { item ->
                    if (item.localId == localId) {
                        item.copy(
                            isAnalyzingPhotos = true,
                            photoAnalysisError = null,
                            suggestedItemType = null
                        )
                    } else {
                        item
                    }
                }
            )
        }

        analysisJobsByLocalId[localId] = viewModelScope.launch {
            try {
                when (val result = analyzer.analyze(photoFileNames, locale)) {
                    is PhotoAnalysisResult.Success -> {
                        val suggestion = result.suggestion
                        var applied = false
                        _uiState.update { state ->
                            val itemIndex = state.items.indexOfFirst { it.localId == localId }
                            if (itemIndex < 0) return@update state
                            val currentItem = state.items[itemIndex]
                            if (!isManual && currentItem.description.isNotBlank()) {
                                return@update state.copy(
                                    items = state.items.mapIndexed { idx, item ->
                                        if (idx == itemIndex) item.copy(isAnalyzingPhotos = false) else item
                                    }
                                )
                            }
                            applied = true
                            val typeSuggestion = suggestion.suggestedItemType?.takeIf {
                                it != currentItem.itemType && suggestion.typeConfidence == ItemTypeConfidence.HIGH
                            }
                            val undoEvent = if (
                                isManual &&
                                previousDescription.isNotBlank() &&
                                previousDescription != suggestion.description
                            ) {
                                DescriptionUndoEvent(++nextDescriptionUndoId, itemIndex, previousDescription)
                            } else {
                                state.pendingDescriptionUndo
                            }
                            val updatedItems = state.items.mapIndexed { idx, item ->
                                if (idx == itemIndex) {
                                    item.copy(
                                        description = suggestion.description,
                                        isAnalyzingPhotos = false,
                                        photoAnalysisError = null,
                                        suggestedItemType = typeSuggestion
                                    )
                                } else {
                                    item
                                }
                            }
                            state.copy(
                                items = updatedItems,
                                pendingDescriptionUndo = undoEvent,
                                hasUnsavedChanges = hasChanges(
                                    slot = state.slot,
                                    consumedAt = state.consumedAt,
                                    location = state.location,
                                    items = updatedItems
                                )
                            )
                        }
                        if (applied) persistDraft()
                    }

                    PhotoAnalysisResult.NoFoodDetected -> {
                        _uiState.update { state ->
                            state.copy(
                                items = state.items.map { item ->
                                    if (item.localId == localId) {
                                        item.copy(
                                            isAnalyzingPhotos = false,
                                            photoAnalysisError = if (isManual) {
                                                PhotoAnalysisError.NoFoodDetected
                                            } else {
                                                null
                                            }
                                        )
                                    } else {
                                        item
                                    }
                                }
                            )
                        }
                    }

                    PhotoAnalysisResult.Failed,
                    PhotoAnalysisResult.Unavailable -> {
                        _uiState.update { state ->
                            state.copy(
                                items = state.items.map { item ->
                                    if (item.localId == localId) {
                                        item.copy(
                                            isAnalyzingPhotos = false,
                                            photoAnalysisError = if (isManual) PhotoAnalysisError.Failed else null
                                        )
                                    } else {
                                        item
                                    }
                                }
                            )
                        }
                    }
                }
            } finally {
                autoAnalysisInFlightByLocalId.remove(localId)
                _uiState.update { state ->
                    state.copy(
                        items = state.items.map { item ->
                            if (item.localId == localId) item.copy(isAnalyzingPhotos = false) else item
                        }
                    )
                }
            }
        }
    }

    /** Throws away this editing session: its draft and any photos that were never saved to an entry. */
    fun discardDraft() {
        cancelAllPhotoAnalyses()
        val toDelete = uncommittedPhotoFileNames.toList()
        uncommittedPhotoFileNames.clear()
        savedStateHandle[KEY_DRAFT_UNCOMMITTED_PHOTOS] = ArrayList<String>()
        entryDraftRepository?.discardDraft(draftId, pendingWrites = draftWriter)
        if (toDelete.isNotEmpty()) {
            photoStore?.deletePhotos(toDelete)
        }
    }

    fun save() {
        val state = _uiState.value
        if (!state.canSave) return

        cancelAllPhotoAnalyses()
        _uiState.update { it.copy(isSaving = true, actionError = null) }
        viewModelScope.launch {
            try {
                var loggedFromPlanId: Long? = null
                val removedPhotoFileNames = draftMutex.withLock {
                    val planId = activePlannedEntryId
                    val planRepo = plannedEntryRepository
                    val removed = if (entryId == null && planId != null && planRepo != null) {
                        planRepo.logPlannedEntryFromEditor(
                            plannedEntryId = planId,
                            slot = state.slot,
                            consumedAt = state.consumedAt,
                            location = state.location,
                            items = state.items.map { item ->
                                NewItemInput(
                                    type = item.itemType,
                                    origin = item.origin,
                                    description = item.description,
                                    photoFileNames = item.photoFileNames
                                )
                            },
                            discardDraftId = draftId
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
                                    origin = item.origin,
                                    description = item.description,
                                    photoFileNames = item.photoFileNames
                                )
                            },
                            discardDraftId = draftId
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
                                    origin = item.origin,
                                    description = item.description,
                                    photoFileNames = item.photoFileNames
                                )
                            },
                            discardDraftId = draftId
                        ).removedPhotoFileNames
                    }
                    draftClosed = true
                    removed
                }
                if (removedPhotoFileNames.isNotEmpty()) {
                    photoStore?.deletePhotos(removedPhotoFileNames)
                }
                uncommittedPhotoFileNames.clear()
                savedStateHandle[KEY_DRAFT_UNCOMMITTED_PHOTOS] = ArrayList<String>()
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

        cancelAllPhotoAnalyses()
        _uiState.update { it.copy(isSaving = true, actionError = null) }
        viewModelScope.launch {
            try {
                draftMutex.withLock {
                    planRepo.logPlannedEntry(
                        plannedEntryId = planId,
                        zoneId = zoneId,
                        discardDraftId = draftId
                    )
                    draftClosed = true
                }
                val toDelete = uncommittedPhotoFileNames.toList()
                uncommittedPhotoFileNames.clear()
                savedStateHandle[KEY_DRAFT_UNCOMMITTED_PHOTOS] = ArrayList<String>()
                if (toDelete.isNotEmpty()) {
                    photoStore?.deletePhotos(toDelete)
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

        cancelAllPhotoAnalyses()
        _uiState.update { it.copy(isSaving = true, actionError = null) }
        viewModelScope.launch {
            try {
                val deleted = draftMutex.withLock {
                    entryRepository.deleteEntry(targetId, discardDraftId = draftId).also { draftClosed = true }
                }
                // Clean up any newly added uncommitted photos that weren't part of the saved entry.
                val uncommittedToDelete = uncommittedPhotoFileNames.toList()
                uncommittedPhotoFileNames.clear()
                savedStateHandle[KEY_DRAFT_UNCOMMITTED_PHOTOS] = ArrayList<String>()
                if (uncommittedToDelete.isNotEmpty()) {
                    photoStore?.deletePhotos(uncommittedToDelete)
                }
                if (deleted != null) {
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
                    origin = null,
                    description = item.description.trim(),
                    photoFileNames = emptyList()
                )
            }

            val draft = loadRestoredDraft()?.takeIf { it.entryId == null }
            val slot = if (draft != null) draft.slot else plan.slot
            val consumedAt = draft?.consumedAt ?: defaultConsumedAt
            val location = draft?.location
            val loadedItems = if (draft != null && draft.items.isNotEmpty()) {
                draft.items.map { item ->
                    EditorItemUiState(
                        localId = nextLocalItemId++,
                        existingItemId = null,
                        itemType = item.type,
                        origin = item.origin,
                        description = item.description,
                        photoFileNames = item.photoFileNames,
                        canAnalyzePhotos = aiAvailable && item.photoFileNames.isNotEmpty()
                    )
                }
            } else {
                sortedPlanItems.mapIndexed { index, item ->
                    val attachedPhotos = if (index == 0) initialUncommitted else emptyList()
                    EditorItemUiState(
                        localId = nextLocalItemId++,
                        existingItemId = null,
                        itemType = item.type,
                        origin = null,
                        description = item.description,
                        photoFileNames = attachedPhotos,
                        canAnalyzePhotos = aiAvailable && attachedPhotos.isNotEmpty()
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
            if (hadPendingCamera || initialUncommitted.isNotEmpty()) persistDraft()
            maybeStartAutoAnalysisForAll()
        }
    }

    private fun restoreNewEntryDraft() {
        viewModelScope.launch {
            val draft = loadRestoredDraft()?.takeIf { it.entryId == null }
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
                        origin = item.origin,
                        description = item.description,
                        photoFileNames = item.photoFileNames,
                        canAnalyzePhotos = aiAvailable && item.photoFileNames.isNotEmpty()
                    )
                }
            } else {
                listOf(
                    EditorItemUiState(
                        localId = nextLocalItemId++,
                        itemType = initialItemType,
                        photoFileNames = initialUncommitted,
                        canAnalyzePhotos = aiAvailable && initialUncommitted.isNotEmpty()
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
            maybeStartAutoAnalysisForAll()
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
                    origin = item.origin,
                    description = item.description,
                    photoFileNames = item.photos.map { it.fileName }
                )
            }
            val draft = loadRestoredDraft()?.takeIf { it.entryId == id }
            val slot = if (draft != null) draft.slot else entry.slot
            val consumedAt = draft?.consumedAt ?: entry.consumedAt
            val location = if (draft != null) draft.location else entry.location
            val loadedItems = if (draft != null && draft.items.isNotEmpty()) {
                draft.items.map { item ->
                    EditorItemUiState(
                        localId = nextLocalItemId++,
                        existingItemId = item.itemId,
                        itemType = item.type,
                        origin = item.origin,
                        description = item.description,
                        photoFileNames = item.photoFileNames,
                        canAnalyzePhotos = aiAvailable && item.photoFileNames.isNotEmpty()
                    )
                }
            } else {
                val base = entry.items.map { item ->
                    val photos = item.photos.map { it.fileName }
                    EditorItemUiState(
                        localId = nextLocalItemId++,
                        existingItemId = item.id,
                        itemType = item.type,
                        origin = item.origin,
                        description = item.description,
                        photoFileNames = photos,
                        canAnalyzePhotos = aiAvailable && photos.isNotEmpty()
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
                canAnalyzePhotos = aiAvailable && merged.isNotEmpty()
            )
        }
        pendingCameraAdditions.clear()
        return mutable
    }

    private suspend fun loadRestoredDraft(): EntryDraft? {
        if (!isRestoredSession) return null
        return try {
            entryDraftRepository?.getDraft(draftId)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    private fun persistDraft() {
        val state = _uiState.value
        if (state.isLoading) return
        savedStateHandle[KEY_HAS_DRAFT] = true
        savedStateHandle[KEY_DRAFT_UNCOMMITTED_PHOTOS] = ArrayList(uncommittedPhotoFileNames)
        draftWrites.value = EntryDraft(
            id = draftId,
            entryId = entryId,
            slot = state.slot,
            consumedAt = state.consumedAt,
            initialConsumedAt = initialConsumedAt,
            location = state.location,
            items = state.items.map { item ->
                EntryDraftItem(
                    itemId = item.existingItemId,
                    type = item.itemType,
                    origin = item.origin,
                    description = item.description,
                    photoFileNames = item.photoFileNames
                )
            }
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
            items.first().origin != null ||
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
                    origin = it.origin,
                    description = it.description.trim(),
                    photoFileNames = it.photoFileNames
                )
            } != baselineItems
    }

    companion object {
        private const val KEY_DRAFT_ID = "editor_draft_id"
        private const val KEY_HAS_DRAFT = "editor_has_draft"
        private const val KEY_DRAFT_UNCOMMITTED_PHOTOS = "editor_draft_uncommitted_photos"
        private const val KEY_AUTO_ANALYZED_PHOTO_KEYS = "editor_auto_analyzed_photo_keys"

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
            zoneId: ZoneId = ZoneId.systemDefault()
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
                    zoneId = zoneId
                )
            }
        }
    }
}
