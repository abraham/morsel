package fyi.morsel.ui.editor

import android.content.ContentResolver
import android.net.Uri
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import fyi.morsel.data.Meal
import fyi.morsel.data.MealRepository
import fyi.morsel.data.photo.PhotoStore
import java.time.Clock
import java.time.Instant
import java.time.temporal.ChronoUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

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
    // Unsaved edits are mirrored into SavedStateHandle so they survive process death, which is
    // common while the external Photo Picker is in the foreground.
    private val restoredDraft = savedStateHandle.restoreEditorDraft()
    private var initialDescription: String = ""
    private var initialEatenAt: Instant = savedStateHandle.get<Long>(KEY_INITIAL_EATEN_AT)?.let(Instant::ofEpochMilli)
        ?: clock.instant().truncatedTo(ChronoUnit.MILLIS).also {
            savedStateHandle[KEY_INITIAL_EATEN_AT] = it.toEpochMilli()
        }
    private var initialSavedPhotos: List<String> = emptyList()
    private val initialUncommitted = initialPhotoFileNames.take(MealRepository.MAX_PHOTOS_PER_MEAL)
    private val uncommittedPhotoFileNames = LinkedHashSet<String>().apply {
        addAll(restoredDraft?.uncommittedPhotoFileNames ?: if (mealId == null) initialUncommitted else emptyList())
    }

    private val _uiState = MutableStateFlow(
        if (mealId == null) {
            val description = restoredDraft?.description ?: ""
            val eatenAt = restoredDraft?.eatenAt ?: initialEatenAt
            val photos = restoredDraft?.photoFileNames ?: initialUncommitted
            EditorUiState(
                isEditMode = false,
                isLoading = false,
                description = description,
                eatenAt = eatenAt,
                photoFileNames = photos,
                hasUnsavedChanges = hasChanges(description, eatenAt, photos)
            )
        } else {
            EditorUiState(isEditMode = true, isLoading = true, eatenAt = initialEatenAt)
        }
    )
    val uiState: StateFlow<EditorUiState> = _uiState.asStateFlow()

    private val _events = Channel<EditorEvent>(Channel.BUFFERED)
    val events: Flow<EditorEvent> = _events.receiveAsFlow()

    init {
        if (mealId != null) {
            loadMeal(mealId)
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
        val overflow = ArrayList<String>()
        _uiState.update { state ->
            val uniqueNew = fileNames.filter { it.isNotBlank() && it !in state.photoFileNames }
            val available = (MealRepository.MAX_PHOTOS_PER_MEAL - state.photoFileNames.size).coerceAtLeast(0)
            val accepted = uniqueNew.take(available)
            overflow.addAll(uniqueNew.drop(available))
            uncommittedPhotoFileNames.addAll(accepted)
            val updatedPhotos = state.photoFileNames + accepted
            state.copy(
                photoFileNames = updatedPhotos,
                photoImportError = false,
                hasUnsavedChanges = hasChanges(state.description, state.eatenAt, updatedPhotos)
            )
        }
        persistDraft()
        if (overflow.isNotEmpty()) {
            photoStore?.deletePhotos(overflow)
        }
    }

    fun importPhotosFromPicker(contentResolver: ContentResolver, uris: List<Uri>) {
        val store = photoStore ?: return
        val slots = _uiState.value.remainingPhotoSlots
        if (slots <= 0 || uris.isEmpty() || _uiState.value.isImportingPhoto) return
        val toImport = uris.take(slots)

        _uiState.update { it.copy(isImportingPhoto = true, photoImportError = false) }
        viewModelScope.launch {
            val imported = ArrayList<String>(toImport.size)
            var failed = false
            for (uri in toImport) {
                try {
                    imported.add(store.importUri(contentResolver, uri))
                } catch (e: CancellationException) {
                    // These files never reached UI state, so nothing else would clean them up.
                    store.deletePhotos(imported)
                    throw e
                } catch (_: Exception) {
                    failed = true
                }
            }
            val overflow = ArrayList<String>()
            _uiState.update { state ->
                val available = (MealRepository.MAX_PHOTOS_PER_MEAL - state.photoFileNames.size).coerceAtLeast(0)
                val accepted = imported.take(available)
                overflow.addAll(imported.drop(available))
                uncommittedPhotoFileNames.addAll(accepted)
                val updatedPhotos = state.photoFileNames + accepted
                state.copy(
                    photoFileNames = updatedPhotos,
                    isImportingPhoto = false,
                    photoImportError = failed,
                    hasUnsavedChanges = hasChanges(state.description, state.eatenAt, updatedPhotos)
                )
            }
            persistDraft()
            if (overflow.isNotEmpty()) {
                store.deletePhotos(overflow)
            }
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

    fun discardUnsavedPhotos() {
        val toDelete = uncommittedPhotoFileNames.toList()
        uncommittedPhotoFileNames.clear()
        persistDraft()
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
                if (mealId == null) {
                    mealRepository.createMeal(
                        description = state.description,
                        eatenAt = state.eatenAt,
                        photoFileNames = state.photoFileNames
                    )
                } else {
                    val result = mealRepository.updateMeal(
                        mealId = mealId,
                        description = state.description,
                        eatenAt = state.eatenAt,
                        photoFileNames = state.photoFileNames
                    )
                    if (result.removedPhotoFileNames.isNotEmpty()) {
                        photoStore?.deletePhotos(result.removedPhotoFileNames)
                    }
                }
                uncommittedPhotoFileNames.clear()
                persistDraft()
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
                val deleted = mealRepository.deleteMeal(targetId)
                // Clean up any newly added uncommitted photos that weren't part of the saved meal.
                val uncommittedToDelete = uncommittedPhotoFileNames.toList()
                uncommittedPhotoFileNames.clear()
                persistDraft()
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
            val draft = restoredDraft
            // Photos returned from the camera can arrive before loading finishes (e.g. after process
            // death while capturing), so keep them on top of the saved or restored photo list.
            val addedWhileLoading = _uiState.value.photoFileNames
            val description = draft?.description ?: meal.description
            val eatenAt = draft?.eatenAt ?: meal.eatenAt
            val photos = ((draft?.photoFileNames ?: initialSavedPhotos) + addedWhileLoading)
                .distinct()
                .take(MealRepository.MAX_PHOTOS_PER_MEAL)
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

    private fun persistDraft() {
        val state = _uiState.value
        if (state.isLoading) return
        savedStateHandle[KEY_DRAFT_DESCRIPTION] = state.description
        savedStateHandle[KEY_DRAFT_EATEN_AT] = state.eatenAt.toEpochMilli()
        savedStateHandle[KEY_DRAFT_PHOTOS] = ArrayList(state.photoFileNames)
        savedStateHandle[KEY_DRAFT_UNCOMMITTED_PHOTOS] = ArrayList(uncommittedPhotoFileNames)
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
        private const val KEY_INITIAL_EATEN_AT = "editor_initial_eaten_at"
        private const val KEY_DRAFT_DESCRIPTION = "editor_draft_description"
        private const val KEY_DRAFT_EATEN_AT = "editor_draft_eaten_at"
        private const val KEY_DRAFT_PHOTOS = "editor_draft_photos"
        private const val KEY_DRAFT_UNCOMMITTED_PHOTOS = "editor_draft_uncommitted_photos"

        private class EditorDraft(
            val description: String,
            val eatenAt: Instant,
            val photoFileNames: List<String>,
            val uncommittedPhotoFileNames: List<String>
        )

        private fun SavedStateHandle.restoreEditorDraft(): EditorDraft? {
            val description = get<String>(KEY_DRAFT_DESCRIPTION) ?: return null
            val eatenAtMillis = get<Long>(KEY_DRAFT_EATEN_AT) ?: return null
            return EditorDraft(
                description = description,
                eatenAt = Instant.ofEpochMilli(eatenAtMillis),
                photoFileNames = get<ArrayList<String>>(KEY_DRAFT_PHOTOS).orEmpty(),
                uncommittedPhotoFileNames = get<ArrayList<String>>(KEY_DRAFT_UNCOMMITTED_PHOTOS).orEmpty()
            )
        }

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
