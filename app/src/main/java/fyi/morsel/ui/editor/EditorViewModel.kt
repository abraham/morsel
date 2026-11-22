package fyi.morsel.ui.editor

import android.net.Uri
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import fyi.morsel.data.Meal
import fyi.morsel.data.MealDraft
import fyi.morsel.data.MealRepository
import fyi.morsel.data.photo.PhotoStore
import fyi.morsel.data.photo.fitPhotos
import java.time.Clock
import java.time.Instant
import java.time.temporal.ChronoUnit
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

data class EditorUiState(
    val isEditMode: Boolean,
    val isLoading: Boolean,
    val isSaving: Boolean = false,
    val isImportingPhoto: Boolean = false,
    val photoImportError: Boolean = false,
    val description: String = "",
    val eatenAt: Instant,
    val createdAt: Instant? = null,
    val updatedAt: Instant? = null,
    val photoFileNames: List<String> = emptyList(),
    val hasUnsavedChanges: Boolean = false,
    val actionError: EditorActionError? = null
) {
    val remainingPhotoSlots: Int
        get() = (MealRepository.MAX_PHOTOS_PER_MEAL - photoFileNames.size).coerceAtLeast(0)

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
    data class Deleted(val meal: Meal) : EditorEvent
    data object NotFound : EditorEvent
}

class EditorViewModel(
    private val mealId: Long?,
    private val mealRepository: MealRepository,
    private val photoStore: PhotoStore? = null,
    initialPhotoFileNames: List<String> = emptyList(),
    private val clock: Clock = Clock.systemUTC(),
    private val savedStateHandle: SavedStateHandle
) : ViewModel() {
    // Unsaved edits must survive process death, which is common while the external Photo Picker is in the
    // foreground. SavedStateHandle bundles pass through system_server unencrypted, so they only hold an
    // opaque draft id and photo file names; the description and times live in the encrypted database.
    private val isRestoredSession = savedStateHandle.contains(KEY_DRAFT_PHOTOS)
    private val draftId: String = savedStateHandle.get<String>(KEY_DRAFT_ID)
        ?: UUID.randomUUID().toString().also { savedStateHandle[KEY_DRAFT_ID] = it }
    private val restoredPhotoFileNames: List<String>? =
        if (isRestoredSession) savedStateHandle.get<ArrayList<String>>(KEY_DRAFT_PHOTOS).orEmpty() else null
    private var initialDescription: String = ""
    private var initialEatenAt: Instant = clock.instant().truncatedTo(ChronoUnit.MILLIS)
    private var initialSavedPhotos: List<String> = emptyList()
    private val initialUncommitted = initialPhotoFileNames.take(MealRepository.MAX_PHOTOS_PER_MEAL)
    private val uncommittedPhotoFileNames = LinkedHashSet<String>().apply {
        val restored = savedStateHandle.get<ArrayList<String>>(KEY_DRAFT_UNCOMMITTED_PHOTOS)
        addAll(
            if (isRestoredSession) {
                restored.orEmpty()
            } else if (mealId == null) {
                initialUncommitted
            } else {
                emptyList()
            }
        )
    }

    private val _uiState = MutableStateFlow(
        if (mealId == null && !isRestoredSession) {
            EditorUiState(
                isEditMode = false,
                isLoading = false,
                eatenAt = initialEatenAt,
                photoFileNames = initialUncommitted,
                hasUnsavedChanges = hasChanges("", initialEatenAt, initialUncommitted)
            )
        } else {
            EditorUiState(isEditMode = mealId != null, isLoading = true, eatenAt = initialEatenAt)
        }
    )
    val uiState: StateFlow<EditorUiState> = _uiState.asStateFlow()

    private val _events = Channel<EditorEvent>(Channel.BUFFERED)
    val events: Flow<EditorEvent> = _events.receiveAsFlow()

    // Draft writes go through a single collector so they apply in order, and the mutex lets save and
    // delete close the draft so a queued write can't recreate it after it was removed.
    private val draftWrites = MutableStateFlow<MealDraft?>(null)
    private val draftMutex = Mutex()
    private var draftClosed = false
    private val draftWriter: Job = viewModelScope.launch {
        draftWrites.filterNotNull().collect { draft ->
            draftMutex.withLock {
                if (!draftClosed) {
                    try {
                        mealRepository.saveDraft(draft)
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
        if (mealId != null) {
            loadMeal(mealId)
        } else if (isRestoredSession) {
            restoreNewMealDraft()
        }
    }

    fun onDescriptionChange(description: String) {
        _uiState.update { state ->
            state.copy(
                description = description,
                hasUnsavedChanges = hasChanges(description, state.eatenAt, state.photoFileNames)
            )
        }
        persistDraft()
    }

    fun onEatenAtChange(eatenAt: Instant) {
        _uiState.update { state ->
            state.copy(
                eatenAt = eatenAt,
                hasUnsavedChanges = hasChanges(state.description, eatenAt, state.photoFileNames)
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
            val fit = fitPhotos(state.photoFileNames, uniqueNew, MealRepository.MAX_PHOTOS_PER_MEAL)
            accepted = fit.accepted
            overflow = fit.overflow
            val updatedPhotos = state.photoFileNames + fit.accepted
            state.copy(
                photoFileNames = updatedPhotos,
                isImportingPhoto = if (finishesPickerImport) false else state.isImportingPhoto,
                photoImportError = importFailed,
                hasUnsavedChanges = hasChanges(state.description, state.eatenAt, updatedPhotos)
            )
        }
        uncommittedPhotoFileNames.addAll(accepted)
        persistDraft()
        if (overflow.isNotEmpty()) {
            photoStore?.deletePhotos(overflow)
        }
    }

    fun onRemovePhoto(fileName: String) {
        var removed = false
        _uiState.update { state ->
            val updatedPhotos = state.photoFileNames.filterNot { it == fileName }
            removed = updatedPhotos.size != state.photoFileNames.size
            state.copy(
                photoFileNames = updatedPhotos,
                hasUnsavedChanges = hasChanges(state.description, state.eatenAt, updatedPhotos)
            )
        }
        // Delete immediately only if this photo was added during this unsaved session.
        if (removed && uncommittedPhotoFileNames.remove(fileName)) {
            photoStore?.deletePhotos(listOf(fileName))
        }
        persistDraft()
    }

    /** Throws away this editing session: its draft and any photos that were never saved to a meal. */
    fun discardDraft() {
        val toDelete = uncommittedPhotoFileNames.toList()
        uncommittedPhotoFileNames.clear()
        savedStateHandle[KEY_DRAFT_UNCOMMITTED_PHOTOS] = ArrayList<String>()
        mealRepository.discardDraft(draftId, pendingWrites = draftWriter)
        if (toDelete.isNotEmpty()) {
            photoStore?.deletePhotos(toDelete)
        }
    }

    fun save() {
        val state = _uiState.value
        if (!state.canSave) return

        _uiState.update { it.copy(isSaving = true, actionError = null) }
        viewModelScope.launch {
            try {
                val removedPhotoFileNames = draftMutex.withLock {
                    val removed = if (mealId == null) {
                        mealRepository.createMeal(
                            description = state.description,
                            eatenAt = state.eatenAt,
                            photoFileNames = state.photoFileNames,
                            discardDraftId = draftId
                        )
                        emptyList()
                    } else {
                        mealRepository.updateMeal(
                            mealId = mealId,
                            description = state.description,
                            eatenAt = state.eatenAt,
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
        val targetId = mealId ?: return
        if (_uiState.value.isSaving) return

        _uiState.update { it.copy(isSaving = true, actionError = null) }
        viewModelScope.launch {
            try {
                val deleted = draftMutex.withLock {
                    mealRepository.deleteMeal(targetId, discardDraftId = draftId).also { draftClosed = true }
                }
                // Clean up any newly added uncommitted photos that weren't part of the saved meal.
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

    private fun restoreNewMealDraft() {
        viewModelScope.launch {
            val draft = loadRestoredDraft()?.takeIf { it.mealId == null }
            draft?.let { initialEatenAt = it.initialEatenAt }
            val description = draft?.description ?: ""
            val eatenAt = draft?.eatenAt ?: initialEatenAt
            val photos = mergeAddedWhileLoading(restoredPhotoFileNames.orEmpty())
            _uiState.value = EditorUiState(
                isEditMode = false,
                isLoading = false,
                description = description,
                eatenAt = eatenAt,
                photoFileNames = photos,
                hasUnsavedChanges = hasChanges(description, eatenAt, photos)
            )
            persistDraft()
        }
    }

    private fun loadMeal(id: Long) {
        viewModelScope.launch {
            val meal = mealRepository.getMeal(id)
            if (meal == null) {
                _uiState.update { it.copy(isLoading = false) }
                _events.send(EditorEvent.NotFound)
                return@launch
            }
            initialDescription = meal.description
            initialEatenAt = meal.eatenAt
            initialSavedPhotos = meal.photos.map { it.fileName }
            val draft = loadRestoredDraft()?.takeIf { it.mealId == id }
            val addedWhileLoading = _uiState.value.photoFileNames
            val description = draft?.description ?: meal.description
            val eatenAt = draft?.eatenAt ?: meal.eatenAt
            val photos = mergeAddedWhileLoading(restoredPhotoFileNames ?: initialSavedPhotos)
            _uiState.value = EditorUiState(
                isEditMode = true,
                isLoading = false,
                description = description,
                eatenAt = eatenAt,
                createdAt = meal.createdAt,
                updatedAt = meal.updatedAt,
                photoFileNames = photos,
                hasUnsavedChanges = hasChanges(description, eatenAt, photos)
            )
            if (addedWhileLoading.isNotEmpty()) persistDraft()
        }
    }

    private suspend fun loadRestoredDraft(): MealDraft? {
        if (!isRestoredSession) return null
        return try {
            mealRepository.getDraft(draftId)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    // Photos returned from the camera can arrive before loading finishes (e.g. after process death while
    // capturing), so keep them on top of the saved or restored photo list.
    private fun mergeAddedWhileLoading(basePhotos: List<String>): List<String> =
        (basePhotos + _uiState.value.photoFileNames).distinct().take(MealRepository.MAX_PHOTOS_PER_MEAL)

    private fun persistDraft() {
        val state = _uiState.value
        if (state.isLoading) return
        savedStateHandle[KEY_DRAFT_PHOTOS] = ArrayList(state.photoFileNames)
        savedStateHandle[KEY_DRAFT_UNCOMMITTED_PHOTOS] = ArrayList(uncommittedPhotoFileNames)
        draftWrites.value = MealDraft(
            id = draftId,
            mealId = mealId,
            description = state.description,
            eatenAt = state.eatenAt,
            initialEatenAt = initialEatenAt
        )
    }

    private fun hasChanges(description: String, eatenAt: Instant, photoFileNames: List<String>): Boolean =
        if (mealId == null) {
            description.isNotBlank() || eatenAt != initialEatenAt || photoFileNames.isNotEmpty()
        } else {
            description.trim() != initialDescription ||
                eatenAt != initialEatenAt ||
                photoFileNames != initialSavedPhotos
        }

    companion object {
        private const val KEY_DRAFT_ID = "editor_draft_id"
        private const val KEY_DRAFT_PHOTOS = "editor_draft_photos"
        private const val KEY_DRAFT_UNCOMMITTED_PHOTOS = "editor_draft_uncommitted_photos"

        fun factory(
            mealId: Long?,
            mealRepository: MealRepository,
            photoStore: PhotoStore? = null,
            initialPhotoFileNames: List<String> = emptyList(),
            clock: Clock = Clock.systemUTC()
        ): ViewModelProvider.Factory = viewModelFactory {
            initializer {
                EditorViewModel(
                    mealId = mealId,
                    mealRepository = mealRepository,
                    photoStore = photoStore,
                    initialPhotoFileNames = initialPhotoFileNames,
                    clock = clock,
                    savedStateHandle = createSavedStateHandle()
                )
            }
        }
    }
}
