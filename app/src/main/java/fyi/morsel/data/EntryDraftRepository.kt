package fyi.morsel.data

import fyi.morsel.data.db.EntryDraftDao
import fyi.morsel.data.db.EntryDraftEntity
import fyi.morsel.data.db.EntryDraftItemEntity
import java.time.Clock
import java.time.Duration
import java.time.Instant
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch

class EntryDraftRepository(
    private val entryDraftDao: EntryDraftDao,
    private val transactionRunner: TransactionRunner,
    private val clock: Clock = Clock.systemUTC(),
    private val externalScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
) {
    suspend fun getDraft(draftId: String): EntryDraft? =
        entryDraftDao.getDraftWithItems(draftId)?.let { draftWithItems ->
            val draft = draftWithItems.draft
            EntryDraft(
                id = draft.id,
                entryId = draft.entryId,
                slot = draft.slot?.let(EntrySlot::valueOf),
                consumedAt = Instant.ofEpochMilli(draft.consumedAt),
                initialConsumedAt = Instant.ofEpochMilli(draft.initialConsumedAt),
                location = draft.toLocation(),
                items = draftWithItems.items
                    .sortedBy { it.position }
                    .map { item ->
                        EntryDraftItem(
                            itemId = item.itemId,
                            type = ItemType.valueOf(item.type),
                            preparation = item.origin?.let(Preparation::valueOf),
                            description = item.description,
                            photoFileNames = decodePhotoFileNames(item.photoFileNames)
                        )
                    }
            )
        }

    suspend fun saveDraft(draft: EntryDraft) {
        val validatedLocation = draft.location?.let(::validateLocation)
        val nowMillis = clock.millis()
        transactionRunner.runInTransaction {
            entryDraftDao.upsertDraft(
                EntryDraftEntity(
                    id = draft.id,
                    entryId = draft.entryId,
                    slot = draft.slot?.name,
                    consumedAt = draft.consumedAt.toEpochMilli(),
                    initialConsumedAt = draft.initialConsumedAt.toEpochMilli(),
                    locationLabel = validatedLocation?.label,
                    locationAddress = validatedLocation?.address,
                    locationLatitude = validatedLocation?.latitude,
                    locationLongitude = validatedLocation?.longitude,
                    locationOsmType = validatedLocation?.osmType?.name,
                    locationOsmId = validatedLocation?.osmId,
                    locationSource = validatedLocation?.source?.name,
                    updatedAt = nowMillis
                )
            )
            entryDraftDao.deleteDraftItemsForDraft(draft.id)
            if (draft.items.isNotEmpty()) {
                entryDraftDao.insertDraftItems(
                    draft.items.mapIndexed { position, item ->
                        EntryDraftItemEntity(
                            draftId = draft.id,
                            itemId = item.itemId,
                            position = position,
                            type = item.type.name,
                            origin = item.preparation?.name,
                            description = item.description,
                            photoFileNames = encodePhotoFileNames(item.photoFileNames)
                        )
                    }
                )
            }
        }
    }

    /**
     * Deletes a draft on [externalScope] so it completes even when the caller's scope (e.g. a cleared
     * `viewModelScope`) is cancelled. [pendingWrites] is cancelled and joined first so an in-flight save
     * can't recreate the draft afterwards.
     */
    fun discardDraft(draftId: String, pendingWrites: Job? = null): Job = externalScope.launch {
        pendingWrites?.cancelAndJoin()
        entryDraftDao.deleteDraft(draftId)
    }

    /** Deletes drafts untouched for [minAge]; recent ones may belong to an editor restored after process death. */
    suspend fun sweepAbandonedDrafts(minAge: Duration = ABANDONED_DRAFT_MIN_AGE): Int =
        entryDraftDao.deleteDraftsUpdatedBefore(clock.millis() - minAge.toMillis())

    private fun EntryDraftEntity.toLocation(): EntryLocation? = toEntryLocation(
        label = locationLabel,
        address = locationAddress,
        latitude = locationLatitude,
        longitude = locationLongitude,
        osmType = locationOsmType,
        osmId = locationOsmId,
        source = locationSource
    )

    companion object {
        val ABANDONED_DRAFT_MIN_AGE: Duration = Duration.ofHours(24)

        private const val PHOTO_NAME_SEPARATOR = ","

        internal fun encodePhotoFileNames(fileNames: List<String>): String =
            fileNames.filter { it.isNotBlank() }.joinToString(PHOTO_NAME_SEPARATOR)

        internal fun decodePhotoFileNames(raw: String): List<String> =
            if (raw.isBlank()) emptyList() else raw.split(PHOTO_NAME_SEPARATOR).filter { it.isNotBlank() }
    }
}
