package fyi.morsel.ui.editor

import androidx.lifecycle.SavedStateHandle
import fyi.morsel.data.EntryDraft
import fyi.morsel.data.EntryDraftItem
import fyi.morsel.data.EntryDraftRepository
import fyi.morsel.data.EntryLocation
import fyi.morsel.data.EntryRepository
import fyi.morsel.data.EntrySlot
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Owns encrypted editor draft persistence, serialized write ordering, and uncommitted-photo
 * tracking across process death.
 *
 * `SavedStateHandle` bundles cross Android IPC unencrypted, so only the opaque [draftId] and
 * opaque photo file names are stored there; slot, descriptions, preparations, times, and location live
 * in the encrypted database via [EntryDraftRepository].
 */
internal class EditorDraftController(
    private val entryId: Long?,
    private val entryDraftRepository: EntryDraftRepository?,
    private val savedStateHandle: SavedStateHandle,
    initialPhotoFileNames: List<String>,
    scope: CoroutineScope
) {
    val isRestoredSession: Boolean = savedStateHandle.get<Boolean>(KEY_HAS_DRAFT) == true

    val draftId: String = savedStateHandle.get<String>(KEY_DRAFT_ID)
        ?: UUID.randomUUID().toString().also { savedStateHandle[KEY_DRAFT_ID] = it }

    val initialUncommittedPhotos: List<String> = initialPhotoFileNames.take(EntryRepository.MAX_PHOTOS_PER_ITEM)

    private val uncommittedPhotoFileNames = LinkedHashSet<String>().apply {
        val restored = savedStateHandle.get<ArrayList<String>>(KEY_DRAFT_UNCOMMITTED_PHOTOS)
        addAll(
            if (isRestoredSession) {
                restored.orEmpty()
            } else if (entryId == null) {
                initialUncommittedPhotos
            } else {
                emptyList()
            }
        )
    }

    // Draft writes go through a single collector so they apply in order, and the mutex lets save and
    // delete close the draft so a queued write can't recreate it after it was removed.
    private val draftWrites = MutableStateFlow<EntryDraft?>(null)
    private val draftMutex = Mutex()
    private var draftClosed = false

    private val draftWriter: Job = scope.launch {
        draftWrites.filterNotNull().collect { draft ->
            draftMutex.withLock {
                if (!draftClosed) {
                    try {
                        entryDraftRepository?.saveDraft(draft)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        // Best effort: the in-memory edit is intact and the next change retries.
                    }
                }
            }
        }
    }

    suspend fun loadRestoredDraft(): EntryDraft? {
        if (!isRestoredSession) return null
        return try {
            entryDraftRepository?.getDraft(draftId)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    fun persistDraft(
        slot: EntrySlot?,
        consumedAt: Instant,
        initialConsumedAt: Instant,
        location: EntryLocation?,
        items: List<EditorItemUiState>
    ) {
        savedStateHandle[KEY_HAS_DRAFT] = true
        savedStateHandle[KEY_DRAFT_UNCOMMITTED_PHOTOS] = ArrayList(uncommittedPhotoFileNames)
        draftWrites.value = EntryDraft(
            id = draftId,
            entryId = entryId,
            slot = slot,
            consumedAt = consumedAt,
            initialConsumedAt = initialConsumedAt,
            location = location,
            items = items.map { item ->
                EntryDraftItem(
                    itemId = item.existingItemId,
                    type = item.itemType,
                    preparation = item.preparation,
                    description = item.description,
                    photoFileNames = item.photoFileNames
                )
            }
        )
    }

    fun trackUncommittedPhotos(fileNames: Collection<String>) {
        uncommittedPhotoFileNames.addAll(fileNames)
    }

    fun removeUncommittedPhoto(fileName: String): Boolean = uncommittedPhotoFileNames.remove(fileName)

    fun removeUncommittedPhotos(fileNames: Collection<String>): List<String> =
        fileNames.filter { uncommittedPhotoFileNames.remove(it) }

    fun clearUncommittedPhotos(): List<String> {
        val cleared = uncommittedPhotoFileNames.toList()
        uncommittedPhotoFileNames.clear()
        savedStateHandle[KEY_DRAFT_UNCOMMITTED_PHOTOS] = ArrayList<String>()
        return cleared
    }

    /**
     * Runs [block] under the draft write mutex and marks the draft closed once [block] succeeds,
     * preventing any queued background draft write from recreating a draft deleted by save/delete.
     */
    suspend fun <T> closeDraftWithLock(block: suspend (draftId: String) -> T): T = draftMutex.withLock {
        block(draftId).also { draftClosed = true }
    }

    /** Cancels pending draft writes, deletes the draft on the repository's external scope, and returns uncommitted photos to delete. */
    fun discardDraft(): List<String> {
        val toDelete = clearUncommittedPhotos()
        entryDraftRepository?.discardDraft(draftId, pendingWrites = draftWriter)
        return toDelete
    }

    companion object {
        private const val KEY_DRAFT_ID = "editor_draft_id"
        private const val KEY_HAS_DRAFT = "editor_has_draft"
        private const val KEY_DRAFT_UNCOMMITTED_PHOTOS = "editor_draft_uncommitted_photos"
    }
}
