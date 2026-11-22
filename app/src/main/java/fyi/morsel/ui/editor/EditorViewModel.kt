package fyi.morsel.ui.editor

import android.net.Uri
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import fyi.morsel.data.ItemDraft
import fyi.morsel.data.ItemLocation
import fyi.morsel.data.ItemRepository
import fyi.morsel.data.ItemType
import fyi.morsel.data.LogItem
import fyi.morsel.data.ai.AiPreferencesStore
import fyi.morsel.data.ai.ItemTypeConfidence
import fyi.morsel.data.ai.PhotoAnalysisResult
import fyi.morsel.data.ai.PhotoAnalyzer
import fyi.morsel.data.photo.PhotoStore
import fyi.morsel.data.photo.fitPhotos
import java.time.Clock
import java.time.Instant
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

data class DescriptionUndoEvent(val eventId: Long, val previousDescription: String)

data class EditorUiState(
    val isEditMode: Boolean,
    val isLoading: Boolean,
    val isSaving: Boolean = false,
    val isImportingPhoto: Boolean = false,
    val photoImportError: Boolean = false,
    val itemType: ItemType = ItemType.FOOD,
    val description: String = "",
    val consumedAt: Instant,
    val location: ItemLocation? = null,
    val createdAt: Instant? = null,
    val updatedAt: Instant? = null,
    val photoFileNames: List<String> = emptyList(),
    val hasUnsavedChanges: Boolean = false,
    val actionError: EditorActionError? = null,
    val canAnalyzePhotos: Boolean = false,
    val isAnalyzingPhotos: Boolean = false,
    val photoAnalysisError: PhotoAnalysisError? = null,
    val suggestedItemType: ItemType? = null,
    val pendingDescriptionUndo: DescriptionUndoEvent? = null
) {
    val remainingPhotoSlots: Int
        get() = (ItemRepository.MAX_PHOTOS_PER_ITEM - photoFileNames.size).coerceAtLeast(0)

    val canAddPhoto: Boolean
        get() = !isLoading && !isSaving && !isImportingPhoto && remainingPhotoSlots > 0

    val canSave: Boolean
        get() = !isLoading && !isSaving && !isImportingPhoto && description.isNotBlank()
}

enum class EditorActionError {
    SaveFailed,
    DeleteFailed
}

sealed interface EditorEvent {
    data object Saved : EditorEvent
    data class Deleted(val item: LogItem) : EditorEvent
    data object NotFound : EditorEvent
}

class EditorViewModel(
    private val itemId: Long?,
    private val initialItemType: ItemType = ItemType.FOOD,
    private val itemRepository: ItemRepository,
    private val photoStore: PhotoStore? = null,
    private val photoAnalyzer: PhotoAnalyzer? = null,
    private val aiPreferencesStore: AiPreferencesStore? = null,
    private val locale: Locale = Locale.getDefault(),
    initialPhotoFileNames: List<String> = emptyList(),
    private val clock: Clock = Clock.systemUTC(),
    private val savedStateHandle: SavedStateHandle
) : ViewModel() {
    // Unsaved edits must survive process death, which is common while the external Photo Picker is in the
    // foreground. SavedStateHandle bundles pass through system_server unencrypted, so they only hold an
    // opaque draft id and photo file names; the type, description, times, and location live in the encrypted database.
    private val isRestoredSession = savedStateHandle.contains(KEY_DRAFT_PHOTOS)
    private val draftId: String = savedStateHandle.get<String>(KEY_DRAFT_ID)
        ?: UUID.randomUUID().toString().also { savedStateHandle[KEY_DRAFT_ID] = it }
    private val restoredPhotoFileNames: List<String>? =
        if (isRestoredSession) savedStateHandle.get<ArrayList<String>>(KEY_DRAFT_PHOTOS).orEmpty() else null
    private var baselineItemType: ItemType = initialItemType
    private var initialDescription: String = ""
    private var initialConsumedAt: Instant = clock.instant().truncatedTo(ChronoUnit.MILLIS)
    private var initialLocation: ItemLocation? = null
    private var initialSavedPhotos: List<String> = emptyList()
    private val initialUncommitted = initialPhotoFileNames.take(ItemRepository.MAX_PHOTOS_PER_ITEM)
    private val uncommittedPhotoFileNames = LinkedHashSet<String>().apply {
        val restored = savedStateHandle.get<ArrayList<String>>(KEY_DRAFT_UNCOMMITTED_PHOTOS)
        addAll(
            if (isRestoredSession) {
                restored.orEmpty()
            } else if (itemId == null) {
                initialUncommitted
            } else {
                emptyList()
            }
        )
    }

    private val _uiState = MutableStateFlow(
        if (itemId == null && !isRestoredSession) {
            EditorUiState(
                isEditMode = false,
                isLoading = false,
                itemType = initialItemType,
                consumedAt = initialConsumedAt,
                photoFileNames = initialUncommitted,
                hasUnsavedChanges = hasChanges(
                    itemType = initialItemType,
                    description = "",
                    consumedAt = initialConsumedAt,
                    location = null,
                    photoFileNames = initialUncommitted
                )
            )
        } else {
            EditorUiState(
                isEditMode = itemId != null,
                isLoading = true,
                itemType = initialItemType,
                consumedAt = initialConsumedAt
            )
        }
    )
    val uiState: StateFlow<EditorUiState> = _uiState.asStateFlow()

    private val _events = Channel<EditorEvent>(Channel.BUFFERED)
    val events: Flow<EditorEvent> = _events.receiveAsFlow()

    // Draft writes go through a single collector so they apply in order, and the mutex lets save and
    // delete close the draft so a queued write can't recreate it after it was removed.
    private val draftWrites = MutableStateFlow<ItemDraft?>(null)
    private val draftMutex = Mutex()
    private var draftClosed = false
    private var aiAvailable = false
    private var autoDescribeEnabled = true
    private var analysisJob: Job? = null
    private var isAutoAnalysisInFlight = false
    private var nextDescriptionUndoId = 0L
    private var lastAutoAnalyzedPhotos: List<String> =
        savedStateHandle.get<ArrayList<String>>(KEY_AUTO_ANALYZED_PHOTOS).orEmpty()
    private val draftWriter: Job = viewModelScope.launch {
        draftWrites.filterNotNull().collect { draft ->
            draftMutex.withLock {
                if (!draftClosed) {
                    try {
                        itemRepository.saveDraft(draft)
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
        if (itemId != null) {
            loadItem(itemId)
        } else if (isRestoredSession) {
            restoreNewItemDraft()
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
                    state.copy(canAnalyzePhotos = available && state.photoFileNames.isNotEmpty())
                }
                maybeStartAutoAnalysis()
            }
        }
    }

    fun onItemTypeChange(itemType: ItemType) {
        _uiState.update { state ->
            state.copy(
                itemType = itemType,
                suggestedItemType = null,
                hasUnsavedChanges = hasChanges(
                    itemType = itemType,
                    description = state.description,
                    consumedAt = state.consumedAt,
                    location = state.location,
                    photoFileNames = state.photoFileNames
                )
            )
        }
        persistDraft()
    }

    fun onDescriptionChange(description: String) {
        // User typing immediately cancels in-flight auto-prefill so user input is never overwritten.
        if (isAutoAnalysisInFlight && description.isNotBlank()) {
            cancelPhotoAnalysis()
        }
        _uiState.update { state ->
            state.copy(
                description = description,
                photoAnalysisError = null,
                pendingDescriptionUndo = null,
                hasUnsavedChanges = hasChanges(
                    itemType = state.itemType,
                    description = description,
                    consumedAt = state.consumedAt,
                    location = state.location,
                    photoFileNames = state.photoFileNames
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
                    itemType = state.itemType,
                    description = state.description,
                    consumedAt = consumedAt,
                    location = state.location,
                    photoFileNames = state.photoFileNames
                )
            )
        }
        persistDraft()
    }

    fun onLocationChange(location: ItemLocation?) {
        _uiState.update { state ->
            state.copy(
                location = location,
                hasUnsavedChanges = hasChanges(
                    itemType = state.itemType,
                    description = state.description,
                    consumedAt = state.consumedAt,
                    location = location,
                    photoFileNames = state.photoFileNames
                )
            )
        }
        persistDraft()
    }

    fun onPhotosAdded(fileNames: List<String>) {
        if (fileNames.isEmpty()) return
        addPhotos(fileNames, importFailed = false, finishesPickerImport = false)
    }

    fun importPhotosFromPicker(uris: List<Uri>) {
        val store = photoStore ?: return
        val slots = _uiState.value.remainingPhotoSlots
        if (slots <= 0 || uris.isEmpty() || _uiState.value.isImportingPhoto) return
        val toImport = uris.take(slots)

        _uiState.update { it.copy(isImportingPhoto = true, photoImportError = false) }
        viewModelScope.launch {
            val result = store.importUris(toImport)
            addPhotos(result.fileNames, importFailed = result.failures.isNotEmpty(), finishesPickerImport = true)
        }
    }

    private fun addPhotos(fileNames: List<String>, importFailed: Boolean, finishesPickerImport: Boolean) {
        var accepted = emptyList<String>()
        var overflow = emptyList<String>()
        _uiState.update { state ->
            val uniqueNew = fileNames.filter { it.isNotBlank() && it !in state.photoFileNames }.distinct()
            val fit = fitPhotos(state.photoFileNames, uniqueNew, ItemRepository.MAX_PHOTOS_PER_ITEM)
            accepted = fit.accepted
            overflow = fit.overflow
            val updatedPhotos = state.photoFileNames + fit.accepted
            state.copy(
                photoFileNames = updatedPhotos,
                isImportingPhoto = if (finishesPickerImport) false else state.isImportingPhoto,
                photoImportError = importFailed,
                canAnalyzePhotos = aiAvailable && updatedPhotos.isNotEmpty(),
                hasUnsavedChanges = hasChanges(
                    itemType = state.itemType,
                    description = state.description,
                    consumedAt = state.consumedAt,
                    location = state.location,
                    photoFileNames = updatedPhotos
                )
            )
        }
        uncommittedPhotoFileNames.addAll(accepted)
        persistDraft()
        if (overflow.isNotEmpty()) {
            photoStore?.deletePhotos(overflow)
        }
        maybeStartAutoAnalysis()
    }

    fun onRemovePhoto(fileName: String) {
        var removed = false
        var remainingEmpty = false
        _uiState.update { state ->
            val updatedPhotos = state.photoFileNames.filterNot { it == fileName }
            removed = updatedPhotos.size != state.photoFileNames.size
            remainingEmpty = updatedPhotos.isEmpty()
            state.copy(
                photoFileNames = updatedPhotos,
                canAnalyzePhotos = aiAvailable && updatedPhotos.isNotEmpty(),
                photoAnalysisError = if (remainingEmpty) null else state.photoAnalysisError,
                suggestedItemType = if (remainingEmpty) null else state.suggestedItemType,
                hasUnsavedChanges = hasChanges(
                    itemType = state.itemType,
                    description = state.description,
                    consumedAt = state.consumedAt,
                    location = state.location,
                    photoFileNames = updatedPhotos
                )
            )
        }
        if (remainingEmpty) {
            cancelPhotoAnalysis()
        }
        // Delete immediately only if this photo was added during this unsaved session.
        if (removed && uncommittedPhotoFileNames.remove(fileName)) {
            photoStore?.deletePhotos(listOf(fileName))
        }
        persistDraft()
    }

    fun describePhotos() {
        val state = _uiState.value
        if (!aiAvailable || state.photoFileNames.isEmpty() || state.isSaving) return
        startPhotoAnalysis(photoFileNames = state.photoFileNames, isManual = true)
    }

    fun cancelPhotoAnalysis() {
        analysisJob?.cancel()
        analysisJob = null
        isAutoAnalysisInFlight = false
        _uiState.update { it.copy(isAnalyzingPhotos = false) }
    }

    fun onAcceptSuggestedItemType() {
        val suggested = _uiState.value.suggestedItemType ?: return
        onItemTypeChange(suggested)
    }

    fun onDismissSuggestedItemType() {
        _uiState.update { it.copy(suggestedItemType = null) }
    }

    fun undoDescriptionReplace() {
        val pending = _uiState.value.pendingDescriptionUndo ?: return
        _uiState.update { state ->
            state.copy(
                description = pending.previousDescription,
                pendingDescriptionUndo = null,
                hasUnsavedChanges = hasChanges(
                    itemType = state.itemType,
                    description = pending.previousDescription,
                    consumedAt = state.consumedAt,
                    location = state.location,
                    photoFileNames = state.photoFileNames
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

    private fun maybeStartAutoAnalysis() {
        val state = _uiState.value
        if (itemId != null || state.isLoading || !aiAvailable || !autoDescribeEnabled) return
        if (state.photoFileNames.isEmpty() || state.description.isNotBlank()) return
        if (analysisJob?.isActive == true) return
        if (lastAutoAnalyzedPhotos == state.photoFileNames) return

        lastAutoAnalyzedPhotos = state.photoFileNames
        savedStateHandle[KEY_AUTO_ANALYZED_PHOTOS] = ArrayList(state.photoFileNames)
        startPhotoAnalysis(photoFileNames = state.photoFileNames, isManual = false)
    }

    private fun startPhotoAnalysis(photoFileNames: List<String>, isManual: Boolean) {
        val analyzer = photoAnalyzer ?: return
        analysisJob?.cancel()
        val previousDescription = _uiState.value.description
        isAutoAnalysisInFlight = !isManual
        _uiState.update {
            it.copy(
                isAnalyzingPhotos = true,
                photoAnalysisError = null,
                suggestedItemType = null
            )
        }

        analysisJob = viewModelScope.launch {
            try {
                when (val result = analyzer.analyze(photoFileNames, locale)) {
                    is PhotoAnalysisResult.Success -> {
                        val suggestion = result.suggestion
                        var applied = false
                        _uiState.update { state ->
                            if (!isManual && state.description.isNotBlank()) {
                                return@update state.copy(isAnalyzingPhotos = false)
                            }
                            applied = true
                            val typeSuggestion = suggestion.suggestedItemType?.takeIf {
                                it != state.itemType && suggestion.typeConfidence == ItemTypeConfidence.HIGH
                            }
                            val undoEvent = if (
                                isManual &&
                                previousDescription.isNotBlank() &&
                                previousDescription != suggestion.description
                            ) {
                                DescriptionUndoEvent(++nextDescriptionUndoId, previousDescription)
                            } else {
                                null
                            }
                            state.copy(
                                description = suggestion.description,
                                isAnalyzingPhotos = false,
                                photoAnalysisError = null,
                                suggestedItemType = typeSuggestion,
                                pendingDescriptionUndo = undoEvent,
                                hasUnsavedChanges = hasChanges(
                                    itemType = state.itemType,
                                    description = suggestion.description,
                                    consumedAt = state.consumedAt,
                                    location = state.location,
                                    photoFileNames = state.photoFileNames
                                )
                            )
                        }
                        if (applied) persistDraft()
                    }

                    PhotoAnalysisResult.NoFoodDetected -> {
                        _uiState.update { state ->
                            state.copy(
                                isAnalyzingPhotos = false,
                                photoAnalysisError = if (isManual) PhotoAnalysisError.NoFoodDetected else null
                            )
                        }
                    }

                    PhotoAnalysisResult.Failed,
                    PhotoAnalysisResult.Unavailable -> {
                        _uiState.update { state ->
                            state.copy(
                                isAnalyzingPhotos = false,
                                photoAnalysisError = if (isManual) PhotoAnalysisError.Failed else null
                            )
                        }
                    }
                }
            } finally {
                isAutoAnalysisInFlight = false
                _uiState.update { it.copy(isAnalyzingPhotos = false) }
            }
        }
    }

    /** Throws away this editing session: its draft and any photos that were never saved to an item. */
    fun discardDraft() {
        cancelPhotoAnalysis()
        val toDelete = uncommittedPhotoFileNames.toList()
        uncommittedPhotoFileNames.clear()
        savedStateHandle[KEY_DRAFT_UNCOMMITTED_PHOTOS] = ArrayList<String>()
        itemRepository.discardDraft(draftId, pendingWrites = draftWriter)
        if (toDelete.isNotEmpty()) {
            photoStore?.deletePhotos(toDelete)
        }
    }

    fun save() {
        val state = _uiState.value
        if (!state.canSave) return

        cancelPhotoAnalysis()
        _uiState.update { it.copy(isSaving = true, actionError = null) }
        viewModelScope.launch {
            try {
                val removedPhotoFileNames = draftMutex.withLock {
                    val removed = if (itemId == null) {
                        itemRepository.createItem(
                            type = state.itemType,
                            description = state.description,
                            consumedAt = state.consumedAt,
                            location = state.location,
                            photoFileNames = state.photoFileNames,
                            discardDraftId = draftId
                        )
                        emptyList()
                    } else {
                        itemRepository.updateItem(
                            itemId = itemId,
                            type = state.itemType,
                            description = state.description,
                            consumedAt = state.consumedAt,
                            location = state.location,
                            photoFileNames = state.photoFileNames,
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
                _events.send(EditorEvent.Saved)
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
        val targetId = itemId ?: return
        if (_uiState.value.isSaving) return

        cancelPhotoAnalysis()
        _uiState.update { it.copy(isSaving = true, actionError = null) }
        viewModelScope.launch {
            try {
                val deleted = draftMutex.withLock {
                    itemRepository.deleteItem(targetId, discardDraftId = draftId).also { draftClosed = true }
                }
                // Clean up any newly added uncommitted photos that weren't part of the saved item.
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

    private fun restoreNewItemDraft() {
        viewModelScope.launch {
            val draft = loadRestoredDraft()?.takeIf { it.itemId == null }
            draft?.let { initialConsumedAt = it.initialConsumedAt }
            val itemType = draft?.type ?: initialItemType
            val description = draft?.description ?: ""
            val consumedAt = draft?.consumedAt ?: initialConsumedAt
            val location = draft?.location
            val photos = mergeAddedWhileLoading(restoredPhotoFileNames.orEmpty())
            _uiState.value = EditorUiState(
                isEditMode = false,
                isLoading = false,
                itemType = itemType,
                description = description,
                consumedAt = consumedAt,
                location = location,
                photoFileNames = photos,
                canAnalyzePhotos = aiAvailable && photos.isNotEmpty(),
                hasUnsavedChanges = hasChanges(
                    itemType = itemType,
                    description = description,
                    consumedAt = consumedAt,
                    location = location,
                    photoFileNames = photos
                )
            )
            persistDraft()
            maybeStartAutoAnalysis()
        }
    }

    private fun loadItem(id: Long) {
        viewModelScope.launch {
            val item = itemRepository.getItem(id)
            if (item == null) {
                _uiState.update { it.copy(isLoading = false) }
                _events.send(EditorEvent.NotFound)
                return@launch
            }
            baselineItemType = item.type
            initialDescription = item.description
            initialConsumedAt = item.consumedAt
            initialLocation = item.location
            initialSavedPhotos = item.photos.map { it.fileName }
            val draft = loadRestoredDraft()?.takeIf { it.itemId == id }
            val addedWhileLoading = _uiState.value.photoFileNames
            val itemType = draft?.type ?: item.type
            val description = draft?.description ?: item.description
            val consumedAt = draft?.consumedAt ?: item.consumedAt
            val location = if (draft != null) draft.location else item.location
            val photos = mergeAddedWhileLoading(restoredPhotoFileNames ?: initialSavedPhotos)
            _uiState.value = EditorUiState(
                isEditMode = true,
                isLoading = false,
                itemType = itemType,
                description = description,
                consumedAt = consumedAt,
                location = location,
                createdAt = item.createdAt,
                updatedAt = item.updatedAt,
                photoFileNames = photos,
                canAnalyzePhotos = aiAvailable && photos.isNotEmpty(),
                hasUnsavedChanges = hasChanges(
                    itemType = itemType,
                    description = description,
                    consumedAt = consumedAt,
                    location = location,
                    photoFileNames = photos
                )
            )
            if (addedWhileLoading.isNotEmpty()) persistDraft()
        }
    }

    private suspend fun loadRestoredDraft(): ItemDraft? {
        if (!isRestoredSession) return null
        return try {
            itemRepository.getDraft(draftId)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    // Photos returned from the camera can arrive before loading finishes (e.g. after process death while
    // capturing), so keep them on top of the saved or restored photo list.
    private fun mergeAddedWhileLoading(basePhotos: List<String>): List<String> =
        (basePhotos + _uiState.value.photoFileNames).distinct().take(ItemRepository.MAX_PHOTOS_PER_ITEM)

    private fun persistDraft() {
        val state = _uiState.value
        if (state.isLoading) return
        savedStateHandle[KEY_DRAFT_PHOTOS] = ArrayList(state.photoFileNames)
        savedStateHandle[KEY_DRAFT_UNCOMMITTED_PHOTOS] = ArrayList(uncommittedPhotoFileNames)
        draftWrites.value = ItemDraft(
            id = draftId,
            itemId = itemId,
            type = state.itemType,
            description = state.description,
            consumedAt = state.consumedAt,
            initialConsumedAt = initialConsumedAt,
            location = state.location
        )
    }

    private fun hasChanges(
        itemType: ItemType,
        description: String,
        consumedAt: Instant,
        location: ItemLocation?,
        photoFileNames: List<String>
    ): Boolean = if (itemId == null) {
        itemType != baselineItemType ||
            description.isNotBlank() ||
            consumedAt != initialConsumedAt ||
            location != null ||
            photoFileNames.isNotEmpty()
    } else {
        itemType != baselineItemType ||
            description.trim() != initialDescription ||
            consumedAt != initialConsumedAt ||
            location != initialLocation ||
            photoFileNames != initialSavedPhotos
    }

    companion object {
        private const val KEY_DRAFT_ID = "editor_draft_id"
        private const val KEY_DRAFT_PHOTOS = "editor_draft_photos"
        private const val KEY_DRAFT_UNCOMMITTED_PHOTOS = "editor_draft_uncommitted_photos"
        private const val KEY_AUTO_ANALYZED_PHOTOS = "editor_auto_analyzed_photos"

        fun factory(
            itemId: Long?,
            initialItemType: ItemType = ItemType.FOOD,
            itemRepository: ItemRepository,
            photoStore: PhotoStore? = null,
            photoAnalyzer: PhotoAnalyzer? = null,
            aiPreferencesStore: AiPreferencesStore? = null,
            locale: Locale = Locale.getDefault(),
            initialPhotoFileNames: List<String> = emptyList(),
            clock: Clock = Clock.systemUTC()
        ): ViewModelProvider.Factory = viewModelFactory {
            initializer {
                EditorViewModel(
                    itemId = itemId,
                    initialItemType = initialItemType,
                    itemRepository = itemRepository,
                    photoStore = photoStore,
                    photoAnalyzer = photoAnalyzer,
                    aiPreferencesStore = aiPreferencesStore,
                    locale = locale,
                    initialPhotoFileNames = initialPhotoFileNames,
                    clock = clock,
                    savedStateHandle = createSavedStateHandle()
                )
            }
        }
    }
}
