package fyi.morsel.ui.editor

import androidx.lifecycle.SavedStateHandle
import fyi.morsel.data.ai.AiPreferencesStore
import fyi.morsel.data.ai.ItemTypeConfidence
import fyi.morsel.data.ai.PhotoAnalysisResult
import fyi.morsel.data.ai.PhotoAnalyzer
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Coordinates per-item on-device AI photo analysis for [EditorViewModel], including auto-prefill
 * deduplication across process death, cancellation when the user starts typing, and description
 * replacement undo events.
 */
internal class EditorPhotoAnalysisCoordinator(
    private val scope: CoroutineScope,
    private val photoAnalyzer: PhotoAnalyzer?,
    private val aiPreferencesStore: AiPreferencesStore?,
    private val locale: Locale,
    private val savedStateHandle: SavedStateHandle,
    private val isEditMode: Boolean,
    private val currentState: () -> EditorUiState,
    private val updateState: ((EditorUiState) -> EditorUiState) -> Unit,
    private val withUnsavedChanges: (EditorUiState) -> EditorUiState,
    private val onDraftDirty: () -> Unit
) {
    var aiAvailable: Boolean = false
        private set

    private var autoDescribeEnabled = true
    private val analysisJobsByLocalId = HashMap<Int, Job>()
    private val autoAnalysisInFlightByLocalId = HashSet<Int>()
    private var nextDescriptionUndoId = 0L
    private val autoAnalyzedPhotoSets = LinkedHashSet<String>().apply {
        addAll(savedStateHandle.get<ArrayList<String>>(KEY_AUTO_ANALYZED_PHOTO_KEYS).orEmpty())
    }

    fun initialize() {
        val analyzer = photoAnalyzer ?: return
        scope.launch {
            val available = try {
                analyzer.isAvailable()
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
            updateState { state ->
                state.copy(
                    items = state.items.map { item ->
                        item.copy(canAnalyzePhotos = available && item.photoFileNames.isNotEmpty())
                    }
                )
            }
            maybeStartAutoAnalysisForAll()
        }
    }

    fun canAnalyze(photoFileNames: List<String>): Boolean = aiAvailable && photoFileNames.isNotEmpty()

    fun describePhotos(itemIndex: Int) {
        val state = currentState()
        val item = state.items.getOrNull(itemIndex) ?: return
        if (!aiAvailable || item.photoFileNames.isEmpty() || state.isSaving) return
        startPhotoAnalysis(localId = item.localId, photoFileNames = item.photoFileNames, isManual = true)
    }

    fun onUserTypedDescription(localId: Int, description: String) {
        // User typing immediately cancels in-flight auto-prefill on that item so input is never overwritten.
        if (localId in autoAnalysisInFlightByLocalId && description.isNotBlank()) {
            cancelByLocalId(localId)
        }
    }

    fun cancel(itemIndex: Int) {
        val item = currentState().items.getOrNull(itemIndex) ?: return
        cancelByLocalId(item.localId)
    }

    fun cancelByLocalId(localId: Int) {
        analysisJobsByLocalId.remove(localId)?.cancel()
        autoAnalysisInFlightByLocalId.remove(localId)
        updateState { state ->
            state.copy(
                items = state.items.map { item ->
                    if (item.localId == localId) item.copy(isAnalyzingPhotos = false) else item
                }
            )
        }
    }

    fun cancelAll() {
        analysisJobsByLocalId.values.forEach { it.cancel() }
        analysisJobsByLocalId.clear()
        autoAnalysisInFlightByLocalId.clear()
        updateState { state ->
            state.copy(items = state.items.map { it.copy(isAnalyzingPhotos = false) })
        }
    }

    fun maybeStartAutoAnalysisForAll() {
        for (item in currentState().items) {
            maybeStartAutoAnalysisForItem(item.localId)
        }
    }

    fun maybeStartAutoAnalysisForItem(localId: Int) {
        val state = currentState()
        val item = state.items.firstOrNull { it.localId == localId } ?: return
        // Auto-prefill applies only to new entries or newly added items (existingItemId == null).
        if ((isEditMode && item.existingItemId != null) || state.isLoading || !aiAvailable || !autoDescribeEnabled) {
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
        val previousDescription = currentState().items.firstOrNull { it.localId == localId }?.description.orEmpty()
        if (!isManual) {
            autoAnalysisInFlightByLocalId.add(localId)
        } else {
            autoAnalysisInFlightByLocalId.remove(localId)
        }
        updateState { state ->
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

        analysisJobsByLocalId[localId] = scope.launch {
            try {
                when (val result = analyzer.analyze(photoFileNames, locale)) {
                    is PhotoAnalysisResult.Success -> {
                        val suggestion = result.suggestion
                        var applied = false
                        updateState { state ->
                            val itemIndex = state.items.indexOfFirst { it.localId == localId }
                            if (itemIndex < 0) return@updateState state
                            val currentItem = state.items[itemIndex]
                            if (!isManual && currentItem.description.isNotBlank()) {
                                return@updateState state.copy(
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
                            withUnsavedChanges(
                                state.copy(
                                    items = updatedItems,
                                    pendingDescriptionUndo = undoEvent
                                )
                            )
                        }
                        if (applied) onDraftDirty()
                    }

                    PhotoAnalysisResult.NoFoodDetected -> {
                        updateState { state ->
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
                        updateState { state ->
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
                updateState { state ->
                    state.copy(
                        items = state.items.map { item ->
                            if (item.localId == localId) item.copy(isAnalyzingPhotos = false) else item
                        }
                    )
                }
            }
        }
    }

    companion object {
        private const val KEY_AUTO_ANALYZED_PHOTO_KEYS = "editor_auto_analyzed_photo_keys"
    }
}
