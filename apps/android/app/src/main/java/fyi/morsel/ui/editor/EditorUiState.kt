package fyi.morsel.ui.editor

import fyi.morsel.data.EntryLocation
import fyi.morsel.data.EntryRepository
import fyi.morsel.data.EntrySlot
import fyi.morsel.data.ItemType
import fyi.morsel.data.LogEntry
import fyi.morsel.data.Preparation
import fyi.morsel.data.autocomplete.FoodAutocompleteSuggestion
import fyi.morsel.data.balance.SlotBalanceSummary
import fyi.morsel.data.meals.SavedMeal
import fyi.morsel.ui.common.EditorPendingPhoto
import java.time.Instant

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
    val loadError: Boolean = false,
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
    val quickPickSavedMeals: List<SavedMeal> = emptyList(),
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
        !loadError &&
        !isSaving &&
        !isImportingPhoto &&
        (items.getOrNull(itemIndex)?.remainingPhotoSlots ?: 0) > 0

    val canSave: Boolean
        get() = !isLoading &&
            !loadError &&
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

internal data class BaselineItemSnapshot(
    val existingItemId: Long?,
    val type: ItemType,
    val preparation: Preparation?,
    val description: String,
    val photoFileNames: List<String>
)

internal data class EditorBaseline(
    val slot: EntrySlot?,
    val consumedAt: Instant,
    val location: EntryLocation?,
    val items: List<BaselineItemSnapshot>
) {
    fun hasChanges(
        isNewUnplannedEntry: Boolean,
        initialItemType: ItemType,
        slot: EntrySlot?,
        consumedAt: Instant,
        location: EntryLocation?,
        items: List<EditorItemUiState>
    ): Boolean = if (isNewUnplannedEntry) {
        slot != this.slot ||
            consumedAt != this.consumedAt ||
            location != null ||
            items.size != 1 ||
            items.first().itemType != initialItemType ||
            items.first().preparation != null ||
            items.first().description.isNotBlank() ||
            items.first().photoFileNames.isNotEmpty()
    } else {
        slot != this.slot ||
            consumedAt != this.consumedAt ||
            location != this.location ||
            items.map {
                BaselineItemSnapshot(
                    existingItemId = it.existingItemId,
                    type = it.itemType,
                    preparation = it.preparation,
                    description = it.description.trim(),
                    photoFileNames = it.photoFileNames
                )
            } != this.items
    }
}
