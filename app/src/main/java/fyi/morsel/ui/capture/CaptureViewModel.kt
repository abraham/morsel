package fyi.morsel.ui.capture

import android.net.Uri
import android.util.Log
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import fyi.morsel.data.EntryRepository
import fyi.morsel.data.photo.PhotoStore
import fyi.morsel.data.photo.fitPhotos
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class CaptureUiState(
    val photoFileNames: List<String> = emptyList(),
    val maxPhotos: Int = EntryRepository.MAX_PHOTOS_PER_ITEM,
    val isProcessing: Boolean = false,
    val hasError: Boolean = false
) {
    val remainingSlots: Int
        get() = (maxPhotos - photoFileNames.size).coerceAtLeast(0)

    val canAddMore: Boolean
        get() = remainingSlots > 0 && !isProcessing
}

class CaptureViewModel(
    private val photoStore: PhotoStore,
    maxPhotos: Int = EntryRepository.MAX_PHOTOS_PER_ITEM,
    private val savedStateHandle: SavedStateHandle
) : ViewModel() {
    private val cappedMaxPhotos = maxPhotos.coerceIn(1, EntryRepository.MAX_PHOTOS_PER_ITEM)

    // Captured photos are mirrored into SavedStateHandle so they survive process death, which is
    // common while the external Photo Picker is in the foreground.
    private val _uiState = MutableStateFlow(
        CaptureUiState(
            photoFileNames = savedStateHandle.get<ArrayList<String>>(KEY_PHOTOS).orEmpty().take(cappedMaxPhotos),
            maxPhotos = cappedMaxPhotos
        )
    )
    val uiState: StateFlow<CaptureUiState> = _uiState.asStateFlow()

    /**
     * Reserves the shutter as soon as it is tapped. Capture takes a moment before bytes arrive, so
     * without this, rapid taps would start overlapping captures. Returns false if a capture can't start.
     */
    fun onCaptureStarted(): Boolean {
        var started = false
        _uiState.update { state ->
            started = state.canAddMore
            if (started) state.copy(isProcessing = true, hasError = false) else state
        }
        return started
    }

    fun onCaptureFailed() {
        _uiState.update { it.copy(isProcessing = false, hasError = true) }
    }

    fun importCapturedJpeg(jpegBytes: ByteArray, rotationDegrees: Int) {
        // Slot limits are re-checked when the imported photo is added below.
        _uiState.update { it.copy(isProcessing = true, hasError = false) }
        viewModelScope.launch {
            try {
                val fileName = photoStore.importJpeg(jpegBytes, rotationDegrees)
                var overflow = emptyList<String>()
                _uiState.update { state ->
                    val fit = fitPhotos(state.photoFileNames, listOf(fileName), state.maxPhotos)
                    overflow = fit.overflow
                    state.copy(photoFileNames = state.photoFileNames + fit.accepted, isProcessing = false)
                }
                persistPhotos()
                if (overflow.isNotEmpty()) {
                    photoStore.deletePhotos(overflow)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Failed to import captured photo", e)
                _uiState.update { it.copy(isProcessing = false, hasError = true) }
            }
        }
    }

    fun importFromPicker(uris: List<Uri>) {
        val slots = _uiState.value.remainingSlots
        if (slots <= 0 || uris.isEmpty() || _uiState.value.isProcessing) return
        val toImport = uris.take(slots)

        _uiState.update { it.copy(isProcessing = true, hasError = false) }
        viewModelScope.launch {
            val result = photoStore.importUris(toImport)
            result.failures.forEach { Log.e(TAG, "Failed to import selected photo", it) }
            var overflow = emptyList<String>()
            _uiState.update { state ->
                val fit = fitPhotos(state.photoFileNames, result.fileNames, state.maxPhotos)
                overflow = fit.overflow
                state.copy(
                    photoFileNames = state.photoFileNames + fit.accepted,
                    isProcessing = false,
                    hasError = result.failures.isNotEmpty()
                )
            }
            persistPhotos()
            if (overflow.isNotEmpty()) {
                photoStore.deletePhotos(overflow)
            }
        }
    }

    fun removePhoto(fileName: String) {
        var removed = false
        _uiState.update { state ->
            val next = state.photoFileNames.filterNot { it == fileName }
            removed = next.size != state.photoFileNames.size
            state.copy(photoFileNames = next)
        }
        persistPhotos()
        if (removed) {
            photoStore.deletePhotos(listOf(fileName))
        }
    }

    fun discardCapturedPhotos() {
        val toDelete = _uiState.value.photoFileNames
        if (toDelete.isEmpty()) return
        _uiState.update { it.copy(photoFileNames = emptyList()) }
        persistPhotos()
        photoStore.deletePhotos(toDelete)
    }

    private fun persistPhotos() {
        savedStateHandle[KEY_PHOTOS] = ArrayList(_uiState.value.photoFileNames)
    }

    companion object {
        private const val TAG = "CaptureViewModel"
        private const val KEY_PHOTOS = "capture_photos"

        fun factory(
            photoStore: PhotoStore,
            maxPhotos: Int = EntryRepository.MAX_PHOTOS_PER_ITEM
        ): ViewModelProvider.Factory = viewModelFactory {
            initializer {
                CaptureViewModel(
                    photoStore = photoStore,
                    maxPhotos = maxPhotos,
                    savedStateHandle = createSavedStateHandle()
                )
            }
        }
    }
}
