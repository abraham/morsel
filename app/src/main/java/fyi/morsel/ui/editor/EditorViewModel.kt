package fyi.morsel.ui.editor

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import fyi.morsel.data.Meal
import fyi.morsel.data.MealRepository
import java.time.Clock
import java.time.Instant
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
    val description: String = "",
    val eatenAt: Instant,
    val createdAt: Instant? = null,
    val updatedAt: Instant? = null,
    val photoFileNames: List<String> = emptyList(),
    val hasUnsavedChanges: Boolean = false
) {
    val canSave: Boolean
        get() = !isLoading && !isSaving && description.isNotBlank()
}

sealed interface EditorEvent {
    data object Saved : EditorEvent
    data class Deleted(val meal: Meal) : EditorEvent
    data object NotFound : EditorEvent
}

class EditorViewModel(
    private val mealId: Long?,
    private val mealRepository: MealRepository,
    private val clock: Clock = Clock.systemUTC()
) : ViewModel() {
    private var initialDescription: String = ""
    private var initialEatenAt: Instant = clock.instant()

    private val _uiState = MutableStateFlow(
        EditorUiState(
            isEditMode = mealId != null,
            isLoading = mealId != null,
            eatenAt = initialEatenAt
        )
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
                hasUnsavedChanges = hasChanges(description, state.eatenAt)
            )
        }
    }

    fun onEatenAtChange(eatenAt: Instant) {
        _uiState.update { state ->
            state.copy(
                eatenAt = eatenAt,
                hasUnsavedChanges = hasChanges(state.description, eatenAt)
            )
        }
    }

    fun save() {
        val state = _uiState.value
        if (!state.canSave) return

        _uiState.update { it.copy(isSaving = true) }
        viewModelScope.launch {
            try {
                if (mealId == null) {
                    mealRepository.createMeal(
                        description = state.description,
                        eatenAt = state.eatenAt,
                        photoFileNames = state.photoFileNames
                    )
                } else {
                    mealRepository.updateMeal(
                        mealId = mealId,
                        description = state.description,
                        eatenAt = state.eatenAt,
                        photoFileNames = state.photoFileNames
                    )
                }
                _events.send(EditorEvent.Saved)
            } finally {
                _uiState.update { it.copy(isSaving = false) }
            }
        }
    }

    fun delete() {
        val targetId = mealId ?: return
        if (_uiState.value.isSaving) return

        _uiState.update { it.copy(isSaving = true) }
        viewModelScope.launch {
            try {
                val deleted = mealRepository.deleteMeal(targetId)
                if (deleted != null) {
                    _events.send(EditorEvent.Deleted(deleted))
                } else {
                    _events.send(EditorEvent.NotFound)
                }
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
            _uiState.value = EditorUiState(
                isEditMode = true,
                isLoading = false,
                description = meal.description,
                eatenAt = meal.eatenAt,
                createdAt = meal.createdAt,
                updatedAt = meal.updatedAt,
                photoFileNames = meal.photos.map { it.fileName },
                hasUnsavedChanges = false
            )
        }
    }

    private fun hasChanges(description: String, eatenAt: Instant): Boolean = if (mealId == null) {
        description.isNotBlank() || eatenAt != initialEatenAt
    } else {
        description.trim() != initialDescription || eatenAt != initialEatenAt
    }

    companion object {
        fun factory(
            mealId: Long?,
            mealRepository: MealRepository,
            clock: Clock = Clock.systemUTC()
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T = EditorViewModel(
                mealId = mealId,
                mealRepository = mealRepository,
                clock = clock
            ) as T
        }
    }
}
