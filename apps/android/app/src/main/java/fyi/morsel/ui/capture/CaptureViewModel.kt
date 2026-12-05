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
import fyi.morsel.data.ItemType
import fyi.morsel.data.PlannedEntryRepository
import fyi.morsel.data.PlannedEntryStatus
import fyi.morsel.data.photo.PhotoStore
import fyi.morsel.data.photo.fitPhotos
import fyi.morsel.data.signals.NoOpSignalEventCollector
import fyi.morsel.data.signals.SignalEntrySource
import fyi.morsel.data.signals.SignalEventCollector
import fyi.morsel.data.signals.SignalEventDraft
import fyi.morsel.ui.editor.PlannedEntryBannerUiState
import java.time.ZoneId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class CaptureUiState(
    val photoFileNames: List<String> = emptyList(),
    val maxPhotos: Int = EntryRepository.MAX_PHOTOS_PER_ITEM,
    val isProcessing: Boolean = false,
    val hasError: Boolean = false,
    val plannedBanner: PlannedEntryBannerUiState? = null,
    val isLoggingPlannedNow: Boolean = false
) {
    val remainingSlots: Int
        get() = (maxPhotos - photoFileNames.size).coerceAtLeast(0)

    val canAddMore: Boolean
        get() = remainingSlots > 0 && !isProcessing && !isLoggingPlannedNow
}

sealed interface CaptureEvent {
    data class PlannedEntryLogged(val plannedEntryId: Long) : CaptureEvent
}

class CaptureViewModel(
    private val photoStore: PhotoStore,
    maxPhotos: Int = EntryRepository.MAX_PHOTOS_PER_ITEM,
    private val savedStateHandle: SavedStateHandle,
    private val plannedEntryId: Long? = null,
    private val returnToEditor: Boolean = false,
    private val plannedEntryRepository: PlannedEntryRepository? = null,
    private val zoneId: ZoneId = ZoneId.systemDefault(),
    private val entrySource: SignalEntrySource = SignalEntrySource.CAMERA_FIRST,
    private val signalEventCollector: SignalEventCollector = NoOpSignalEventCollector,
    private val logError: (String, Throwable) -> Unit = { message, e -> Log.e(TAG, message, e) }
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

    private val _events = Channel<CaptureEvent>(Channel.BUFFERED)
    val events: Flow<CaptureEvent> = _events.receiveAsFlow()

    init {
        loadPlannedBanner()
    }

    private fun loadPlannedBanner() {
        val targetPlanId = plannedEntryId ?: return
        val planRepo = plannedEntryRepository ?: return
        if (returnToEditor) return

        viewModelScope.launch {
            val loaded = try {
                planRepo.getPlannedEntry(targetPlanId)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }?.takeIf { it.status == PlannedEntryStatus.PLANNED }

            val banner = loaded?.let { plan ->
                PlannedEntryBannerUiState(
                    plannedEntryId = plan.id,
                    slot = plan.slot,
                    itemSummaries = plan.items.sortedBy { it.position }.map { it.description }
                )
            }
            _uiState.update { it.copy(plannedBanner = banner) }
        }
    }

    fun logPlannedEntryNow() {
        val targetPlanId = plannedEntryId ?: return
        val planRepo = plannedEntryRepository ?: return
        if (returnToEditor) return

        var started = false
        _uiState.update { state ->
            if (state.isLoggingPlannedNow) {
                state
            } else {
                started = true
                state.copy(isLoggingPlannedNow = true)
            }
        }
        if (!started) return

        viewModelScope.launch {
            var completed = false
            try {
                val planSnapshot = planRepo.getPlannedEntry(targetPlanId)
                planRepo.logPlannedEntry(plannedEntryId = targetPlanId, zoneId = zoneId)
                discardCapturedPhotos()
                if (planSnapshot != null) {
                    signalEventCollector.record(
                        SignalEventDraft.entrySaved(
                            primaryItemType = planSnapshot.items.firstOrNull()?.type ?: ItemType.FOOD,
                            entrySource = entrySource,
                            slot = planSnapshot.slot,
                            logDelayMs = 0L,
                            itemCount = planSnapshot.items.size,
                            hasLocation = false
                        )
                    )
                }
                completed = true
                _events.send(CaptureEvent.PlannedEntryLogged(plannedEntryId = targetPlanId))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _uiState.update { it.copy(isLoggingPlannedNow = false, hasError = true) }
                completed = true
                logError("Failed to log planned entry from capture", e)
            } finally {
                if (!completed) {
                    _uiState.update { it.copy(isLoggingPlannedNow = false) }
                }
            }
        }
    }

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
                logError("Failed to import captured photo", e)
                _uiState.update { it.copy(isProcessing = false, hasError = true) }
            }
        }
    }

    fun importFromPicker(uris: List<Uri>) {
        if (uris.isEmpty()) return
        var toImport: List<Uri> = emptyList()
        _uiState.update { state ->
            val slots = state.remainingSlots
            if (slots <= 0 || state.isProcessing || state.isLoggingPlannedNow) {
                state
            } else {
                toImport = uris.take(slots)
                state.copy(isProcessing = true, hasError = false)
            }
        }
        if (toImport.isEmpty()) return

        viewModelScope.launch {
            var completed = false
            try {
                val result = photoStore.importUris(toImport)
                result.failures.forEach { logError("Failed to import selected photo", it) }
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
                completed = true
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logError("Failed to import selected photos", e)
                _uiState.update { it.copy(isProcessing = false, hasError = true) }
                completed = true
            } finally {
                if (!completed) {
                    _uiState.update { it.copy(isProcessing = false) }
                }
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
            maxPhotos: Int = EntryRepository.MAX_PHOTOS_PER_ITEM,
            plannedEntryId: Long? = null,
            returnToEditor: Boolean = false,
            plannedEntryRepository: PlannedEntryRepository? = null,
            zoneId: ZoneId = ZoneId.systemDefault(),
            entrySource: SignalEntrySource = SignalEntrySource.CAMERA_FIRST,
            signalEventCollector: SignalEventCollector = NoOpSignalEventCollector
        ): ViewModelProvider.Factory = viewModelFactory {
            initializer {
                CaptureViewModel(
                    photoStore = photoStore,
                    maxPhotos = maxPhotos,
                    savedStateHandle = createSavedStateHandle(),
                    plannedEntryId = plannedEntryId,
                    returnToEditor = returnToEditor,
                    plannedEntryRepository = plannedEntryRepository,
                    zoneId = zoneId,
                    entrySource = entrySource,
                    signalEventCollector = signalEventCollector
                )
            }
        }
    }
}
