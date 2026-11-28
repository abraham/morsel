package fyi.morsel.ui.editor

import fyi.morsel.data.EntryDraft
import fyi.morsel.data.EntryRepository
import fyi.morsel.data.EntrySlot
import fyi.morsel.data.ItemType
import fyi.morsel.data.PlannedEntryRepository
import fyi.morsel.data.PlannedEntryStatus
import fyi.morsel.ui.common.EditorPendingPhoto
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit

internal sealed interface EditorLoadResult {
    data object EntryNotFound : EditorLoadResult

    data class Loaded(
        val uiState: EditorUiState,
        val baseline: EditorBaseline,
        val activePlannedEntryId: Long?,
        val shouldPersistDraft: Boolean,
        val shouldAutoAnalyze: Boolean
    ) : EditorLoadResult
}

/**
 * Loads and hydrates editor state from an existing entry, a planned entry, or a restored draft,
 * merging any camera photos captured while loading was in flight.
 */
internal class EditorLoader(
    private val entryRepository: EntryRepository,
    private val plannedEntryRepository: PlannedEntryRepository?,
    private val initialItemType: ItemType,
    private val initialSlot: EntrySlot?,
    private val startWithNewItem: Boolean,
    private val clock: Clock,
    private val zoneId: ZoneId,
    private val loadRestoredDraft: suspend () -> EntryDraft?,
    private val initialUncommittedPhotos: () -> List<String>,
    private val nextLocalId: () -> Int,
    private val canAnalyzePhotos: (List<String>) -> Boolean
) {
    suspend fun loadEntry(id: Long, pendingCameraAdditions: List<Pair<Int, List<String>>>): EditorLoadResult {
        val entry = entryRepository.getEntry(id) ?: return EditorLoadResult.EntryNotFound
        val baseline = EditorBaseline(
            slot = entry.slot,
            consumedAt = entry.consumedAt,
            location = entry.location,
            items = entry.items.map { item ->
                BaselineItemSnapshot(
                    existingItemId = item.id,
                    type = item.type,
                    preparation = item.preparation,
                    description = item.description,
                    photoFileNames = item.photos.map { it.fileName }
                )
            }
        )
        val draft = loadRestoredDraft()?.takeIf { it.entryId == id }
        val slot = if (draft != null) draft.slot else entry.slot
        val consumedAt = draft?.consumedAt ?: entry.consumedAt
        val location = if (draft != null) draft.location else entry.location
        val loadedItems = if (draft != null && draft.items.isNotEmpty()) {
            draft.items.map { item ->
                EditorItemUiState(
                    localId = nextLocalId(),
                    existingItemId = item.itemId,
                    itemType = item.type,
                    preparation = item.preparation,
                    description = item.description,
                    photoFileNames = item.photoFileNames,
                    canAnalyzePhotos = canAnalyzePhotos(item.photoFileNames)
                )
            }
        } else {
            val base = entry.items.map { item ->
                val photos = item.photos.map { it.fileName }
                val pending = item.pendingPhotos.map { p ->
                    EditorPendingPhoto(uuid = p.uuid, blobId = p.blobId)
                }
                EditorItemUiState(
                    localId = nextLocalId(),
                    existingItemId = item.id,
                    itemType = item.type,
                    preparation = item.preparation,
                    description = item.description,
                    photoFileNames = photos,
                    pendingPhotos = pending,
                    canAnalyzePhotos = canAnalyzePhotos(photos)
                )
            }
            if (startWithNewItem) {
                base + EditorItemUiState(localId = nextLocalId(), itemType = initialItemType)
            } else {
                base
            }
        }
        val mergedItems = applyPendingCameraAdditions(loadedItems, pendingCameraAdditions)
        val uiState = EditorUiState(
            isEditMode = true,
            isLoading = false,
            slot = slot,
            consumedAt = consumedAt,
            location = location,
            createdAt = entry.createdAt,
            updatedAt = entry.updatedAt,
            items = mergedItems,
            hasUnsavedChanges = baseline.hasChanges(
                isNewUnplannedEntry = false,
                initialItemType = initialItemType,
                slot = slot,
                consumedAt = consumedAt,
                location = location,
                items = mergedItems
            )
        )
        return EditorLoadResult.Loaded(
            uiState = uiState,
            baseline = baseline,
            activePlannedEntryId = null,
            shouldPersistDraft = pendingCameraAdditions.isNotEmpty() || startWithNewItem,
            shouldAutoAnalyze = false
        )
    }

    suspend fun loadPlannedEntry(
        id: Long,
        fallbackBaseline: EditorBaseline,
        pendingCameraAdditions: List<Pair<Int, List<String>>>
    ): EditorLoadResult.Loaded {
        val plan = plannedEntryRepository?.getPlannedEntry(id)
            ?.takeIf { it.status == PlannedEntryStatus.PLANNED }
            ?: return restoreNewEntryDraft(fallbackBaseline, pendingCameraAdditions)

        val today = LocalDate.now(clock.withZone(zoneId))
        val defaultConsumedAt = if (plan.plannedDate == today) {
            clock.instant().truncatedTo(ChronoUnit.MILLIS)
        } else {
            plan.plannedDate.atTime(plan.effectiveTime).atZone(zoneId).toInstant()
        }
        val sortedPlanItems = plan.items.sortedBy { it.position }
        val baseline = EditorBaseline(
            slot = plan.slot,
            consumedAt = defaultConsumedAt,
            location = null,
            items = sortedPlanItems.map { item ->
                BaselineItemSnapshot(
                    existingItemId = null,
                    type = item.type,
                    preparation = null,
                    description = item.description.trim(),
                    photoFileNames = emptyList()
                )
            }
        )

        val draft = loadRestoredDraft()?.takeIf { it.entryId == null }
        val slot = if (draft != null) draft.slot else plan.slot
        val consumedAt = draft?.consumedAt ?: defaultConsumedAt
        val location = draft?.location
        val uncommitted = initialUncommittedPhotos()
        val loadedItems = if (draft != null && draft.items.isNotEmpty()) {
            draft.items.map { item ->
                EditorItemUiState(
                    localId = nextLocalId(),
                    existingItemId = null,
                    itemType = item.type,
                    preparation = item.preparation,
                    description = item.description,
                    photoFileNames = item.photoFileNames,
                    canAnalyzePhotos = canAnalyzePhotos(item.photoFileNames)
                )
            }
        } else {
            sortedPlanItems.mapIndexed { index, item ->
                val attachedPhotos = if (index == 0) uncommitted else emptyList()
                EditorItemUiState(
                    localId = nextLocalId(),
                    existingItemId = null,
                    itemType = item.type,
                    preparation = null,
                    description = item.description,
                    photoFileNames = attachedPhotos,
                    canAnalyzePhotos = canAnalyzePhotos(attachedPhotos)
                )
            }
        }
        val mergedItems = applyPendingCameraAdditions(loadedItems, pendingCameraAdditions)
        val uiState = EditorUiState(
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
            hasUnsavedChanges = baseline.hasChanges(
                isNewUnplannedEntry = false,
                initialItemType = initialItemType,
                slot = slot,
                consumedAt = consumedAt,
                location = location,
                items = mergedItems
            )
        )
        return EditorLoadResult.Loaded(
            uiState = uiState,
            baseline = baseline,
            activePlannedEntryId = plan.id,
            shouldPersistDraft = pendingCameraAdditions.isNotEmpty() || uncommitted.isNotEmpty(),
            shouldAutoAnalyze = true
        )
    }

    suspend fun restoreNewEntryDraft(
        currentBaseline: EditorBaseline,
        pendingCameraAdditions: List<Pair<Int, List<String>>>
    ): EditorLoadResult.Loaded {
        val draft = loadRestoredDraft()?.takeIf { it.entryId == null }
        val initialConsumedAt: Instant = draft?.initialConsumedAt ?: currentBaseline.consumedAt
        val baseline = currentBaseline.copy(consumedAt = initialConsumedAt)
        val slot = if (draft != null) draft.slot else initialSlot
        val consumedAt = draft?.consumedAt ?: initialConsumedAt
        val location = draft?.location
        val uncommitted = initialUncommittedPhotos()
        val restoredItems = if (draft != null && draft.items.isNotEmpty()) {
            draft.items.map { item ->
                EditorItemUiState(
                    localId = nextLocalId(),
                    existingItemId = null,
                    itemType = item.type,
                    preparation = item.preparation,
                    description = item.description,
                    photoFileNames = item.photoFileNames,
                    canAnalyzePhotos = canAnalyzePhotos(item.photoFileNames)
                )
            }
        } else {
            listOf(
                EditorItemUiState(
                    localId = nextLocalId(),
                    itemType = initialItemType,
                    photoFileNames = uncommitted,
                    canAnalyzePhotos = canAnalyzePhotos(uncommitted)
                )
            )
        }
        val mergedItems = applyPendingCameraAdditions(restoredItems, pendingCameraAdditions)
        val uiState = EditorUiState(
            isEditMode = false,
            isLoading = false,
            slot = slot,
            consumedAt = consumedAt,
            location = location,
            items = mergedItems,
            hasUnsavedChanges = baseline.hasChanges(
                isNewUnplannedEntry = true,
                initialItemType = initialItemType,
                slot = slot,
                consumedAt = consumedAt,
                location = location,
                items = mergedItems
            )
        )
        return EditorLoadResult.Loaded(
            uiState = uiState,
            baseline = baseline,
            activePlannedEntryId = null,
            shouldPersistDraft = true,
            shouldAutoAnalyze = true
        )
    }

    internal fun applyPendingCameraAdditions(
        baseItems: List<EditorItemUiState>,
        additions: List<Pair<Int, List<String>>>
    ): List<EditorItemUiState> {
        if (additions.isEmpty() || baseItems.isEmpty()) return baseItems
        val mutable = baseItems.toMutableList()
        for ((index, files) in additions) {
            val resolvedIndex = index.coerceIn(0, mutable.lastIndex)
            val current = mutable[resolvedIndex]
            val merged = (current.photoFileNames + files).distinct().take(EntryRepository.MAX_PHOTOS_PER_ITEM)
            mutable[resolvedIndex] = current.copy(
                photoFileNames = merged,
                canAnalyzePhotos = canAnalyzePhotos(merged)
            )
        }
        return mutable
    }
}
