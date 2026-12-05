package fyi.morsel.ui.editor

import fyi.morsel.data.EntryRepository
import fyi.morsel.data.ItemType
import fyi.morsel.data.NewItemInput
import fyi.morsel.data.PlannedEntryRepository
import fyi.morsel.data.UpdateItemInput
import fyi.morsel.data.photo.PhotoStore
import fyi.morsel.data.signals.AiPrefillOutcome
import fyi.morsel.data.signals.SignalEntrySource
import fyi.morsel.data.signals.SignalEventCollector
import fyi.morsel.data.signals.SignalEventDraft
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * Coordinates atomic save, quick-log-from-plan, and delete mutations for [EditorViewModel],
 * including draft cleanup, orphaned photo deletion, and signal event recording.
 */
internal class EditorSaveCoordinator(
    private val entryId: Long?,
    private val entryRepository: EntryRepository,
    private val plannedEntryRepository: PlannedEntryRepository?,
    private val photoStore: PhotoStore?,
    private val draftController: EditorDraftController,
    private val photoAnalysisCoordinator: EditorPhotoAnalysisCoordinator,
    private val clock: Clock,
    private val zoneId: ZoneId,
    private val entrySource: SignalEntrySource,
    private val signalEventCollector: SignalEventCollector,
    private val scope: CoroutineScope,
    private val currentState: () -> EditorUiState,
    private val activePlannedEntryId: () -> Long?,
    private val baselineConsumedAt: () -> Instant,
    private val updateState: ((EditorUiState) -> EditorUiState) -> Unit,
    private val sendEvent: suspend (EditorEvent) -> Unit
) {
    fun save() {
        var snapshot: EditorUiState? = null
        updateState { current ->
            if (!current.canSave) {
                current
            } else {
                snapshot = current
                current.copy(isSaving = true, actionError = null)
            }
        }
        val state = snapshot ?: return

        photoAnalysisCoordinator.cancelAll()
        scope.launch {
            try {
                var loggedFromPlanId: Long? = null
                val removedPhotoFileNames = draftController.closeDraftWithLock { draftId ->
                    val planId = activePlannedEntryId()
                    val planRepo = plannedEntryRepository
                    if (entryId == null && planId != null && planRepo != null) {
                        planRepo.logPlannedEntryFromEditor(
                            plannedEntryId = planId,
                            slot = state.slot,
                            consumedAt = state.consumedAt,
                            location = state.location,
                            items = state.items.map { item ->
                                NewItemInput(
                                    type = item.itemType,
                                    preparation = item.preparation,
                                    description = item.description,
                                    photoFileNames = item.photoFileNames
                                )
                            },
                            discardDraftId = draftId,
                            zoneId = zoneId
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
                                    preparation = item.preparation,
                                    description = item.description,
                                    photoFileNames = item.photoFileNames
                                )
                            },
                            discardDraftId = draftId,
                            zoneId = zoneId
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
                                    preparation = item.preparation,
                                    description = item.description,
                                    photoFileNames = item.photoFileNames
                                )
                            },
                            discardDraftId = draftId,
                            zoneId = zoneId
                        ).removedPhotoFileNames
                    }
                }
                if (removedPhotoFileNames.isNotEmpty()) {
                    photoStore?.deletePhotos(removedPhotoFileNames)
                }
                draftController.clearUncommittedPhotos()
                recordSaveSignals(state)
                val savedPlanId = loggedFromPlanId
                if (savedPlanId != null) {
                    sendEvent(EditorEvent.SavedFromPlan(savedPlanId))
                } else {
                    sendEvent(EditorEvent.Saved)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                updateState { it.copy(actionError = EditorActionError.SaveFailed) }
            } finally {
                updateState { it.copy(isSaving = false) }
            }
        }
    }

    fun logPlannedEntryNow() {
        val planId = activePlannedEntryId() ?: return
        val planRepo = plannedEntryRepository ?: return
        var started = false
        updateState { current ->
            if (current.isSaving || current.isLoading) {
                current
            } else {
                started = true
                current.copy(isSaving = true, actionError = null)
            }
        }
        if (!started) return

        photoAnalysisCoordinator.cancelAll()
        scope.launch {
            try {
                val result = draftController.closeDraftWithLock { draftId ->
                    planRepo.logPlannedEntry(
                        plannedEntryId = planId,
                        zoneId = zoneId,
                        discardDraftId = draftId
                    )
                }
                val toDelete = draftController.clearUncommittedPhotos()
                if (toDelete.isNotEmpty()) {
                    photoStore?.deletePhotos(toDelete)
                }
                val loggedEntry = entryRepository.getEntry(result.entryId)
                if (loggedEntry != null) {
                    signalEventCollector.record(
                        SignalEventDraft.entrySaved(
                            primaryItemType = loggedEntry.items.firstOrNull()?.type ?: ItemType.FOOD,
                            entrySource = entrySource,
                            slot = loggedEntry.slot,
                            logDelayMs = Duration.between(loggedEntry.consumedAt, loggedEntry.createdAt).toMillis(),
                            itemCount = loggedEntry.items.size,
                            hasLocation = loggedEntry.location != null
                        )
                    )
                }
                sendEvent(EditorEvent.SavedFromPlan(planId))
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                updateState { it.copy(actionError = EditorActionError.SaveFailed) }
            } finally {
                updateState { it.copy(isSaving = false) }
            }
        }
    }

    fun delete() {
        val targetId = entryId ?: return
        var started = false
        updateState { current ->
            if (current.isSaving || current.isLoading) {
                current
            } else {
                started = true
                current.copy(isSaving = true, actionError = null)
            }
        }
        if (!started) return

        photoAnalysisCoordinator.cancelAll()
        scope.launch {
            try {
                val deleted = draftController.closeDraftWithLock { draftId ->
                    entryRepository.deleteEntry(targetId, discardDraftId = draftId)
                }
                // Clean up any newly added uncommitted photos that weren't part of the saved entry.
                val uncommittedToDelete = draftController.clearUncommittedPhotos()
                if (uncommittedToDelete.isNotEmpty()) {
                    photoStore?.deletePhotos(uncommittedToDelete)
                }
                if (deleted != null) {
                    signalEventCollector.record(
                        SignalEventDraft.entryDeleted(
                            primaryItemType = deleted.items.firstOrNull()?.type ?: ItemType.FOOD,
                            slot = deleted.slot,
                            itemCount = deleted.items.size
                        )
                    )
                    sendEvent(EditorEvent.Deleted(deleted))
                } else {
                    sendEvent(EditorEvent.NotFound)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                updateState { it.copy(actionError = EditorActionError.DeleteFailed) }
            } finally {
                updateState { it.copy(isSaving = false) }
            }
        }
    }

    private fun recordSaveSignals(state: EditorUiState) {
        val primaryItemType = state.items.firstOrNull()?.itemType ?: ItemType.FOOD
        if (entryId == null) {
            signalEventCollector.record(
                SignalEventDraft.entrySaved(
                    primaryItemType = primaryItemType,
                    entrySource = entrySource,
                    slot = state.slot,
                    logDelayMs = Duration.between(state.consumedAt, clock.instant()).toMillis(),
                    itemCount = state.items.size,
                    hasLocation = state.location != null
                )
            )
        } else {
            signalEventCollector.record(
                SignalEventDraft.entryEdited(
                    primaryItemType = primaryItemType,
                    slot = state.slot,
                    itemCount = state.items.size,
                    consumedAtChanged = state.consumedAt != baselineConsumedAt()
                )
            )
        }

        val prefillRecords = photoAnalysisCoordinator.consumePrefillRecords()
        for (item in state.items) {
            val record = prefillRecords[item.localId] ?: continue
            val trimmed = item.description.trim()
            val outcome = when {
                record.revertedByUndo || trimmed.isEmpty() -> AiPrefillOutcome.AI_CLEARED
                trimmed == record.generatedDescription -> AiPrefillOutcome.AI_ACCEPTED_UNCHANGED
                else -> AiPrefillOutcome.AI_EDITED
            }
            signalEventCollector.record(
                SignalEventDraft.aiPrefillOutcome(
                    itemType = item.itemType,
                    outcome = outcome,
                    slot = state.slot,
                    autoPrefill = record.autoPrefill
                )
            )
        }
    }
}
