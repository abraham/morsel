package fyi.morsel.data.sync

import fyi.morsel.data.db.EntryDao
import fyi.morsel.data.db.GoalDao
import fyi.morsel.data.db.ItemPhotoEntity
import fyi.morsel.data.db.MealBalanceDao
import fyi.morsel.data.db.SavedPlaceDao
import fyi.morsel.data.db.SyncRecordDao
import fyi.morsel.data.db.SyncRecordEntity

/**
 * Pure visibility and timestamp rules for `sync_records` projection (specs/device-sync.md Sections 5.2 & 5.5).
 */
object SyncVisibility {
    /**
     * `alive(r) = !r.lifecycle.deleted || max(hlc of r's other groups) > r.lifecycle.hlc`.
     * An edit concurrent with a delete (higher HLC on any non-lifecycle group) restores the record; a delete
     * issued after observing an edit always has the greater HLC and stays deleted.
     */
    fun isAlive(record: SyncRecord): Boolean {
        val lifecycle = record.groups[SyncGroupNames.LIFECYCLE] ?: return true
        val deleted = SyncRecordMappers.decodeLifecycleDeleted(lifecycle.value) ?: false
        if (!deleted) return true

        val maxOtherHlc = record.groups.entries
            .asSequence()
            .filter { it.key != SyncGroupNames.LIFECYCLE }
            .maxOfOrNull { it.value.hlc }
        return maxOtherHlc != null && maxOtherHlc > lifecycle.hlc
    }

    /**
     * `ENTRY` is visible if `alive(entry)`, or if any `alive` child `ITEM` has a `fields.hlc` strictly greater
     * than the entry's `lifecycle.hlc` (an item edited concurrently with its entry's deletion restores the entry
     * with its retained header).
     */
    fun isEntryVisible(entry: SyncRecord, childItems: Collection<SyncRecord>): Boolean {
        if (isAlive(entry)) return true
        val entryLifecycleHlc = entry.groups[SyncGroupNames.LIFECYCLE]?.hlc ?: return true
        return childItems.any { item ->
            isAlive(item) && (item.groups[SyncGroupNames.FIELDS]?.hlc?.let { it > entryLifecycleHlc } == true)
        }
    }

    /** Wall-clock millisecond component of the record's greatest group HLC (projected into Room `updated_at`). */
    fun updatedAtMs(record: SyncRecord): Long = Hlc.parse(record.maxHlc).wallMs
}

fun SyncRecord.toEntity(): SyncRecordEntity = SyncRecordEntity(
    entityType = entityType,
    entityKey = entityKey,
    bucket = bucket,
    recordJson = toCanonicalJson(),
    maxHlc = maxHlc,
    parentKey = SyncRecordIndexKeys.parentKeyFor(this),
    groupKey = SyncRecordIndexKeys.groupKeyFor(this)
)

fun SyncRecordEntity.toDomain(): SyncRecord = SyncRecord.fromCanonicalJson(recordJson)

data class PendingPhotoDownload(val photoUuid: String, val blobId: String)

data class SyncProjectionResult(
    val projectedCount: Int = 0,
    val deletedCount: Int = 0,
    val hasUnsupportedRecords: Boolean = false,
    val pendingPhotoDownloads: Set<PendingPhotoDownload> = emptySet(),
    val removedPhotoFileNames: Set<String> = emptySet()
) {
    operator fun plus(other: SyncProjectionResult): SyncProjectionResult = SyncProjectionResult(
        projectedCount = projectedCount + other.projectedCount,
        deletedCount = deletedCount + other.deletedCount,
        hasUnsupportedRecords = hasUnsupportedRecords || other.hasUnsupportedRecords,
        pendingPhotoDownloads = pendingPhotoDownloads + other.pendingPhotoDownloads,
        removedPhotoFileNames = removedPhotoFileNames + other.removedPhotoFileNames
    )
}

/**
 * Deterministically projects `sync_records` into Morsel's Room tables (specs/device-sync.md Section 5.5).
 *
 * Projection is a pure function of `sync_records`: it NEVER captures back into `sync_records` (no echo) and
 * NEVER emits `signal_events`. Callers MUST run projection inside a Room transaction, delete any returned
 * [SyncProjectionResult.removedPhotoFileNames] after commit, and enqueue [SyncProjectionResult.pendingPhotoDownloads].
 */
class SyncProjector(
    private val syncRecordDao: SyncRecordDao,
    private val entryDao: EntryDao,
    private val savedPlaceDao: SavedPlaceDao,
    private val goalDao: GoalDao,
    private val mealBalanceDao: MealBalanceDao
) {
    /** Projects a single `(entityType, entityKey)` (and its parent/child dependents) from `sync_records`. */
    suspend fun projectKey(entityType: String, entityKey: String): SyncProjectionResult {
        val record = syncRecordDao.getRecord(entityType, entityKey)?.toDomain()
        return when (SyncEntityType.fromWireName(entityType)) {
            SyncEntityType.ENTRY -> projectEntry(entityKey, preservedPhotoFiles = emptyMap())

            SyncEntityType.ITEM -> projectItemKey(entityKey, record)

            SyncEntityType.ITEM_PHOTO -> projectItemPhotoKey(entityKey, record)

            SyncEntityType.SAVED_PLACE -> projectSavedPlace(entityKey, record)

            SyncEntityType.GOAL -> projectGoal(entityKey, record)

            SyncEntityType.PHRASE_PLATE_OVERRIDE -> projectPhrasePlateOverride(entityKey, record)

            null -> SyncProjectionResult(hasUnsupportedRecords = record != null)

            SyncEntityType.PLANNED_ENTRY,
            SyncEntityType.ITEM_PLATE_OVERRIDE -> SyncProjectionResult()
        }
    }

    /** Incrementally projects the distinct set of affected `(entityType, entityKey)` pairs. */
    suspend fun projectKeys(keys: Collection<Pair<String, String>>): SyncProjectionResult {
        var total = SyncProjectionResult()
        for ((entityType, entityKey) in keys.distinct()) {
            total += projectKey(entityType, entityKey)
        }
        return total
    }

    /**
     * Clears projected Room tables and re-projects every record in `sync_records` from scratch in canonical order.
     * Enforces the Section 5.5 Projection Invariant (identical table contents excluding autoincrement IDs).
     */
    suspend fun reprojectAllFromScratch(): SyncProjectionResult {
        val preservedPhotoFiles = entryDao.getAllPhotos()
            .mapNotNull { photo ->
                val fileName = photo.fileName ?: return@mapNotNull null
                photo.uuid to PreservedPhotoFile(blobId = photo.blobId, fileName = fileName)
            }
            .toMap()

        entryDao.deleteAllEntries()
        savedPlaceDao.deleteAllSavedPlaces()
        goalDao.deleteAllGoals()
        mealBalanceDao.deleteAllPhraseOverrides()

        val allRecords = syncRecordDao.getAllRecords()
            .map { it.toDomain() }
            .sortedWith(SyncBuckets::compareRecordOrder)

        var total = SyncProjectionResult()
        for (record in allRecords) {
            total += when (record.knownEntityType) {
                SyncEntityType.ENTRY -> projectEntry(record.entityKey, preservedPhotoFiles = preservedPhotoFiles)

                SyncEntityType.SAVED_PLACE -> projectSavedPlace(record.entityKey, record)

                SyncEntityType.GOAL -> projectGoal(record.entityKey, record)

                SyncEntityType.PHRASE_PLATE_OVERRIDE -> projectPhrasePlateOverride(record.entityKey, record)

                null -> SyncProjectionResult(hasUnsupportedRecords = true)

                // Items & photos are projected as children of their visible parent ENTRY.
                SyncEntityType.ITEM,
                SyncEntityType.ITEM_PHOTO,
                SyncEntityType.PLANNED_ENTRY,
                SyncEntityType.ITEM_PLATE_OVERRIDE -> SyncProjectionResult()
            }
        }

        val survivingFileNames = entryDao.getAllPhotoFileNames().toSet()
        val orphanedFileNames = preservedPhotoFiles.values.mapTo(HashSet()) { it.fileName } - survivingFileNames
        return total.copy(removedPhotoFileNames = total.removedPhotoFileNames + orphanedFileNames)
    }

    private suspend fun projectItemKey(itemUuid: String, record: SyncRecord?): SyncProjectionResult {
        val targetEntryUuid = record?.groups?.get(SyncGroupNames.FIELDS)?.value
            ?.let { fields ->
                when (val decoded = SyncRecordMappers.decodeItemFields(fields)) {
                    is SyncDecodeResult.Ok -> decoded.value.entryUuid
                    is SyncDecodeResult.Unsupported -> null
                }
            }
        val existingItem = entryDao.getItemByUuid(itemUuid)
        val previousEntry = existingItem?.let { entryDao.getEntryWithItemsAndPhotos(it.entryId) }
        val previousEntryUuid = previousEntry?.entry?.uuid

        // If re-parenting an item between entries, preserve its downloaded photo files across the move.
        val preservedPhotoFiles = if (previousEntry != null && previousEntryUuid != targetEntryUuid) {
            previousEntry.items
                .firstOrNull { it.item.uuid == itemUuid }
                ?.photos
                .orEmpty()
                .mapNotNull { photo ->
                    val fileName = photo.fileName ?: return@mapNotNull null
                    photo.uuid to PreservedPhotoFile(blobId = photo.blobId, fileName = fileName)
                }
                .toMap()
        } else {
            emptyMap()
        }

        var result = SyncProjectionResult()
        if (previousEntryUuid != null && previousEntryUuid != targetEntryUuid) {
            result += projectEntry(previousEntryUuid, preservedPhotoFiles = emptyMap())
        }
        if (targetEntryUuid != null) {
            result += projectEntry(targetEntryUuid, preservedPhotoFiles = preservedPhotoFiles)
        } else if (record != null && record.groups[SyncGroupNames.FIELDS] != null) {
            result += SyncProjectionResult(hasUnsupportedRecords = true)
        }

        // Files carried across a re-parenting move were not actually removed.
        val survivingMoved = entryDao.getAllPhotoFileNames().toSet()
        return result.copy(removedPhotoFileNames = result.removedPhotoFileNames - survivingMoved)
    }

    private suspend fun projectItemPhotoKey(photoUuid: String, record: SyncRecord?): SyncProjectionResult {
        val targetItemUuid = record?.groups?.get(SyncGroupNames.FIELDS)?.value
            ?.let { fields ->
                when (val decoded = SyncRecordMappers.decodeItemPhotoFields(fields)) {
                    is SyncDecodeResult.Ok -> decoded.value.itemUuid
                    is SyncDecodeResult.Unsupported -> null
                }
            }
        val existingPhoto = entryDao.getPhotoByUuid(photoUuid)
        val previousItemEntryUuid = existingPhoto?.let { photo ->
            findEntryUuidForItemId(photo.itemId)
        }
        val targetItemRecord = targetItemUuid?.let {
            syncRecordDao.getRecord(SyncEntityType.ITEM.name, it)?.toDomain()
        }
        val targetEntryUuid = targetItemRecord?.groups?.get(SyncGroupNames.FIELDS)?.value
            ?.let { fields ->
                when (val decoded = SyncRecordMappers.decodeItemFields(fields)) {
                    is SyncDecodeResult.Ok -> decoded.value.entryUuid
                    is SyncDecodeResult.Unsupported -> null
                }
            }

        val entryUuids = buildSet {
            if (previousItemEntryUuid != null) add(previousItemEntryUuid)
            if (targetEntryUuid != null) add(targetEntryUuid)
        }
        var result = SyncProjectionResult()
        for (entryUuid in entryUuids) {
            result += projectEntry(entryUuid, preservedPhotoFiles = emptyMap())
        }
        if (targetItemUuid == null && record != null && record.groups[SyncGroupNames.FIELDS] != null) {
            result += SyncProjectionResult(hasUnsupportedRecords = true)
        }
        return result
    }

    private suspend fun findEntryUuidForItemId(itemId: Long): String? {
        for (itemEntity in syncRecordDao.getRecordsByType(SyncEntityType.ITEM.name)) {
            val existing = entryDao.getItemByUuid(itemEntity.entityKey)
            if (existing?.id == itemId) {
                return entryDao.getEntryWithItemsAndPhotos(existing.entryId)?.entry?.uuid
            }
        }
        return null
    }

    private suspend fun projectEntry(
        entryUuid: String,
        preservedPhotoFiles: Map<String, PreservedPhotoFile>
    ): SyncProjectionResult {
        val entryRecord = syncRecordDao.getRecord(SyncEntityType.ENTRY.name, entryUuid)?.toDomain()
        val existingEntryWithItems = entryDao.getEntryWithItemsAndPhotosByUuid(entryUuid)

        val childItemRecords = syncRecordDao
            .getRecordsByParentKey(SyncRecordIndexKeys.entryParentKey(entryUuid))
            .filter { it.entityType == SyncEntityType.ITEM.name }
            .map { it.toDomain() }

        if (entryRecord == null || !SyncVisibility.isEntryVisible(entryRecord, childItemRecords)) {
            return deleteProjectedEntry(existingEntryWithItems)
        }

        val headerReg = entryRecord.groups[SyncGroupNames.HEADER]
            ?: return deleteProjectedEntry(existingEntryWithItems)
        val header = when (val decoded = SyncRecordMappers.decodeEntryHeader(headerReg.value)) {
            is SyncDecodeResult.Unsupported ->
                return deleteProjectedEntry(existingEntryWithItems) + SyncProjectionResult(hasUnsupportedRecords = true)

            is SyncDecodeResult.Ok -> decoded.value
        }

        val entryUpdatedAt = SyncVisibility.updatedAtMs(entryRecord)
        val entryId = if (existingEntryWithItems != null) {
            entryDao.updateEntry(
                header.toEntity(uuid = entryUuid, updatedAt = entryUpdatedAt, id = existingEntryWithItems.entry.id)
            )
            existingEntryWithItems.entry.id
        } else {
            entryDao.insertEntry(header.toEntity(uuid = entryUuid, updatedAt = entryUpdatedAt))
        }

        var hasUnsupported = false
        val visibleItems = ArrayList<VisibleItem>()
        for (itemRecord in childItemRecords) {
            if (!SyncVisibility.isAlive(itemRecord)) continue
            val fieldsReg = itemRecord.groups[SyncGroupNames.FIELDS] ?: continue
            when (val decoded = SyncRecordMappers.decodeItemFields(fieldsReg.value)) {
                is SyncDecodeResult.Unsupported -> hasUnsupported = true

                is SyncDecodeResult.Ok -> visibleItems += VisibleItem(
                    uuid = itemRecord.entityKey,
                    payload = decoded.value,
                    updatedAt = SyncVisibility.updatedAtMs(itemRecord)
                )
            }
        }

        // Deterministic compaction by (position, createdAt, uuid) per Section 5.5 step 4.
        visibleItems.sortWith(
            compareBy<VisibleItem> { it.payload.position }
                .thenBy { it.payload.createdAt }
                .thenBy { it.uuid }
        )

        val visibleItemUuids = visibleItems.mapTo(HashSet()) { it.uuid }
        val existingItemsByUuid = existingEntryWithItems?.items
            ?.associateBy { it.item.uuid }
            .orEmpty()

        val removedPhotoFiles = LinkedHashSet<String>()
        var deletedCount = 0

        // Delete items no longer visible under this entry, collecting their photo files first.
        for ((existingUuid, existingWithPhotos) in existingItemsByUuid) {
            if (existingUuid !in visibleItemUuids) {
                for (photo in existingWithPhotos.photos) {
                    photo.fileName?.let(removedPhotoFiles::add)
                }
                deletedCount += entryDao.deleteItemById(existingWithPhotos.item.id)
            }
        }

        // Shift retained items to temporary negative positions to avoid UNIQUE(entry_id, position) collisions.
        var tempPos = -1
        for ((existingUuid, existingWithPhotos) in existingItemsByUuid) {
            if (existingUuid in visibleItemUuids) {
                entryDao.updateItem(existingWithPhotos.item.copy(position = tempPos--))
            }
        }

        val pendingDownloads = LinkedHashSet<PendingPhotoDownload>()
        var projectedCount = 1 // the ENTRY itself

        visibleItems.forEachIndexed { compactedPos, visibleItem ->
            val existingItemWithPhotos = existingItemsByUuid[visibleItem.uuid]
            val itemId = if (existingItemWithPhotos != null) {
                entryDao.updateItem(
                    visibleItem.payload.toEntity(
                        uuid = visibleItem.uuid,
                        entryId = entryId,
                        updatedAt = visibleItem.updatedAt,
                        position = compactedPos,
                        id = existingItemWithPhotos.item.id
                    )
                )
                existingItemWithPhotos.item.id
            } else {
                entryDao.insertItem(
                    visibleItem.payload.toEntity(
                        uuid = visibleItem.uuid,
                        entryId = entryId,
                        updatedAt = visibleItem.updatedAt,
                        position = compactedPos
                    )
                )
            }
            projectedCount += 1

            val photoResult = projectPhotosForItem(
                itemUuid = visibleItem.uuid,
                itemId = itemId,
                existingPhotos = existingItemWithPhotos?.photos.orEmpty(),
                preservedPhotoFiles = preservedPhotoFiles
            )
            projectedCount += photoResult.projectedCount
            deletedCount += photoResult.deletedCount
            hasUnsupported = hasUnsupported || photoResult.hasUnsupportedRecords
            pendingDownloads += photoResult.pendingPhotoDownloads
            removedPhotoFiles += photoResult.removedPhotoFileNames
        }

        return SyncProjectionResult(
            projectedCount = projectedCount,
            deletedCount = deletedCount,
            hasUnsupportedRecords = hasUnsupported,
            pendingPhotoDownloads = pendingDownloads,
            removedPhotoFileNames = removedPhotoFiles
        )
    }

    private suspend fun projectPhotosForItem(
        itemUuid: String,
        itemId: Long,
        existingPhotos: List<ItemPhotoEntity>,
        preservedPhotoFiles: Map<String, PreservedPhotoFile>
    ): SyncProjectionResult {
        val photoRecords = syncRecordDao
            .getRecordsByParentKey(SyncRecordIndexKeys.itemParentKey(itemUuid))
            .filter { it.entityType == SyncEntityType.ITEM_PHOTO.name }
            .map { it.toDomain() }

        var hasUnsupported = false
        val visiblePhotos = ArrayList<VisiblePhoto>()
        for (photoRecord in photoRecords) {
            if (!SyncVisibility.isAlive(photoRecord)) continue
            val fieldsReg = photoRecord.groups[SyncGroupNames.FIELDS] ?: continue
            when (val decoded = SyncRecordMappers.decodeItemPhotoFields(fieldsReg.value)) {
                is SyncDecodeResult.Unsupported -> hasUnsupported = true

                is SyncDecodeResult.Ok ->
                    visiblePhotos +=
                        VisiblePhoto(uuid = photoRecord.entityKey, payload = decoded.value)
            }
        }

        // Deterministic compaction by (position, createdAt, uuid); retains all visible photos even when > 5.
        visiblePhotos.sortWith(
            compareBy<VisiblePhoto> { it.payload.position }
                .thenBy { it.payload.createdAt }
                .thenBy { it.uuid }
        )

        val visiblePhotoUuids = visiblePhotos.mapTo(HashSet()) { it.uuid }
        val existingByUuid = existingPhotos.associateBy { it.uuid }

        val removedPhotoFiles = LinkedHashSet<String>()
        var deletedCount = 0
        for ((existingUuid, existingPhoto) in existingByUuid) {
            if (existingUuid !in visiblePhotoUuids) {
                existingPhoto.fileName?.let(removedPhotoFiles::add)
                deletedCount += entryDao.deletePhotoById(existingPhoto.id)
            }
        }

        var tempPos = -1
        for ((existingUuid, existingPhoto) in existingByUuid) {
            if (existingUuid in visiblePhotoUuids) {
                entryDao.updatePhoto(existingPhoto.copy(position = tempPos--))
            }
        }

        val pendingDownloads = LinkedHashSet<PendingPhotoDownload>()
        val toInsert = ArrayList<ItemPhotoEntity>()
        visiblePhotos.forEachIndexed { compactedPos, visiblePhoto ->
            val existingPhoto = existingByUuid[visiblePhoto.uuid]
            val localFileName = when {
                existingPhoto != null && existingPhoto.blobId == visiblePhoto.payload.blobId ->
                    existingPhoto.fileName

                existingPhoto != null -> {
                    existingPhoto.fileName?.let(removedPhotoFiles::add)
                    null
                }

                else -> preservedPhotoFiles[visiblePhoto.uuid]
                    ?.takeIf { it.blobId == visiblePhoto.payload.blobId }
                    ?.fileName
            }

            if (localFileName == null) {
                pendingDownloads += PendingPhotoDownload(
                    photoUuid = visiblePhoto.uuid,
                    blobId = visiblePhoto.payload.blobId
                )
            }

            if (existingPhoto != null) {
                entryDao.updatePhoto(
                    visiblePhoto.payload.toEntity(
                        uuid = visiblePhoto.uuid,
                        itemId = itemId,
                        fileName = localFileName,
                        position = compactedPos,
                        id = existingPhoto.id
                    )
                )
            } else {
                toInsert += visiblePhoto.payload.toEntity(
                    uuid = visiblePhoto.uuid,
                    itemId = itemId,
                    fileName = localFileName,
                    position = compactedPos
                )
            }
        }
        if (toInsert.isNotEmpty()) {
            entryDao.insertPhotos(toInsert)
        }

        return SyncProjectionResult(
            projectedCount = visiblePhotos.size,
            deletedCount = deletedCount,
            hasUnsupportedRecords = hasUnsupported,
            pendingPhotoDownloads = pendingDownloads,
            removedPhotoFileNames = removedPhotoFiles
        )
    }

    private suspend fun deleteProjectedEntry(
        existing: fyi.morsel.data.db.EntryWithItemsAndPhotos?
    ): SyncProjectionResult {
        if (existing == null) return SyncProjectionResult()
        val removedFiles = existing.items
            .flatMap { it.photos }
            .mapNotNull { it.fileName }
            .toSet()
        val deleted = entryDao.deleteEntryById(existing.entry.id)
        return SyncProjectionResult(deletedCount = deleted, removedPhotoFileNames = removedFiles)
    }

    private data class PreservedPhotoFile(val blobId: String?, val fileName: String)

    private data class VisibleItem(val uuid: String, val payload: ItemFieldsPayload, val updatedAt: Long)

    private data class VisiblePhoto(val uuid: String, val payload: ItemPhotoFieldsPayload)

    private suspend fun projectSavedPlace(uuid: String, record: SyncRecord?): SyncProjectionResult {
        if (record == null || !SyncVisibility.isAlive(record)) {
            return SyncProjectionResult(deletedCount = savedPlaceDao.deleteSavedPlaceByUuid(uuid))
        }
        val fieldsReg = record.groups[SyncGroupNames.FIELDS]
            ?: return SyncProjectionResult(deletedCount = savedPlaceDao.deleteSavedPlaceByUuid(uuid))
        return when (val decoded = SyncRecordMappers.decodeSavedPlaceFields(fieldsReg.value)) {
            is SyncDecodeResult.Unsupported -> SyncProjectionResult(
                deletedCount = savedPlaceDao.deleteSavedPlaceByUuid(uuid),
                hasUnsupportedRecords = true
            )

            is SyncDecodeResult.Ok -> {
                val updatedAt = SyncVisibility.updatedAtMs(record)
                val existing = savedPlaceDao.getSavedPlaceByUuid(uuid)
                if (existing != null) {
                    savedPlaceDao.updateSavedPlace(
                        decoded.value.toEntity(uuid = uuid, updatedAt = updatedAt, id = existing.id)
                    )
                } else {
                    savedPlaceDao.insertSavedPlace(decoded.value.toEntity(uuid = uuid, updatedAt = updatedAt))
                }
                SyncProjectionResult(projectedCount = 1)
            }
        }
    }

    private suspend fun projectGoal(uuid: String, record: SyncRecord?): SyncProjectionResult {
        if (record == null || !SyncVisibility.isAlive(record)) {
            return SyncProjectionResult(deletedCount = goalDao.deleteGoalByUuid(uuid))
        }
        val defReg = record.groups[SyncGroupNames.DEFINITION]
        val stateReg = record.groups[SyncGroupNames.STATE]
        if (defReg == null || stateReg == null) {
            return SyncProjectionResult(deletedCount = goalDao.deleteGoalByUuid(uuid))
        }
        val defDecoded = SyncRecordMappers.decodeGoalDefinition(defReg.value)
        val stateDecoded = SyncRecordMappers.decodeGoalState(stateReg.value)
        if (defDecoded is SyncDecodeResult.Unsupported || stateDecoded is SyncDecodeResult.Unsupported) {
            return SyncProjectionResult(
                deletedCount = goalDao.deleteGoalByUuid(uuid),
                hasUnsupportedRecords = true
            )
        }
        val definition = (defDecoded as SyncDecodeResult.Ok).value
        val state = (stateDecoded as SyncDecodeResult.Ok).value
        val updatedAt = SyncVisibility.updatedAtMs(record)
        val existing = goalDao.getGoalByUuid(uuid)
        if (existing != null) {
            goalDao.updateGoal(
                SyncRecordMappers.toGoalEntity(
                    uuid = uuid,
                    definition = definition,
                    state = state,
                    updatedAt = updatedAt,
                    id = existing.id
                )
            )
        } else {
            goalDao.insertGoal(
                SyncRecordMappers.toGoalEntity(
                    uuid = uuid,
                    definition = definition,
                    state = state,
                    updatedAt = updatedAt
                )
            )
        }
        return SyncProjectionResult(projectedCount = 1)
    }

    private suspend fun projectPhrasePlateOverride(
        normalizedPhrase: String,
        record: SyncRecord?
    ): SyncProjectionResult {
        if (record == null || !SyncVisibility.isAlive(record)) {
            return SyncProjectionResult(deletedCount = mealBalanceDao.deletePhraseOverride(normalizedPhrase))
        }
        val fieldsReg = record.groups[SyncGroupNames.FIELDS]
            ?: return SyncProjectionResult(deletedCount = mealBalanceDao.deletePhraseOverride(normalizedPhrase))
        return when (val decoded = SyncRecordMappers.decodePhrasePlateOverrideFields(fieldsReg.value)) {
            is SyncDecodeResult.Unsupported -> SyncProjectionResult(
                deletedCount = mealBalanceDao.deletePhraseOverride(normalizedPhrase),
                hasUnsupportedRecords = true
            )

            is SyncDecodeResult.Ok -> {
                val updatedAt = SyncVisibility.updatedAtMs(record)
                mealBalanceDao.upsertPhraseOverride(decoded.value.toEntity(normalizedPhrase, updatedAt))
                SyncProjectionResult(projectedCount = 1)
            }
        }
    }
}
