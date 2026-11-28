package fyi.morsel.data.sync

import fyi.morsel.data.PlannedEntryStatus
import fyi.morsel.data.db.EntryDao
import fyi.morsel.data.db.EntryWithItemsAndPhotos
import fyi.morsel.data.db.GoalDao
import fyi.morsel.data.db.ItemPhotoEntity
import fyi.morsel.data.db.ItemWithPhotos
import fyi.morsel.data.db.MealBalanceDao
import fyi.morsel.data.db.PlannedEntryDao
import fyi.morsel.data.db.PlannedEntryEntity
import fyi.morsel.data.db.PlannedEntryItemEntity
import fyi.morsel.data.db.PlannedEntryWithItems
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
    private val plannedEntryDao: PlannedEntryDao,
    private val savedPlaceDao: SavedPlaceDao,
    private val goalDao: GoalDao,
    private val mealBalanceDao: MealBalanceDao
) {
    /**
     * Projects a single `(entityType, entityKey)` and all affected collision groups and dependents.
     * Callers updating an existing record MAY pass [previousGroupKey] so a moved entry/plan also re-projects
     * its vacated `(date, slot)` group.
     */
    suspend fun projectKey(
        entityType: String,
        entityKey: String,
        previousGroupKey: String? = null
    ): SyncProjectionResult {
        val record = syncRecordDao.getRecord(entityType, entityKey)?.toDomain()
        return when (SyncEntityType.fromWireName(entityType)) {
            SyncEntityType.ENTRY -> projectEntryKey(entityKey, record, previousGroupKey)
            SyncEntityType.ITEM -> projectItemKey(entityKey, record)
            SyncEntityType.ITEM_PHOTO -> projectItemPhotoKey(entityKey, record)
            SyncEntityType.PLANNED_ENTRY -> projectPlannedEntryKey(entityKey, record, previousGroupKey)
            SyncEntityType.SAVED_PLACE -> projectSavedPlace(entityKey, record)
            SyncEntityType.GOAL -> projectGoal(entityKey, record)
            SyncEntityType.ITEM_PLATE_OVERRIDE -> projectItemPlateOverride(entityKey, record)
            SyncEntityType.PHRASE_PLATE_OVERRIDE -> projectPhrasePlateOverride(entityKey, record)
            null -> SyncProjectionResult(hasUnsupportedRecords = record != null)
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
     * Clears all projected Room tables and re-projects every record in `sync_records` from scratch in dependency
     * order. Enforces the Section 5.5 Projection Invariant (identical table contents excluding autoincrement IDs).
     */
    suspend fun reprojectAllFromScratch(): SyncProjectionResult {
        val preservedPhotoFiles = entryDao.getAllPhotos()
            .mapNotNull { photo ->
                val fileName = photo.fileName ?: return@mapNotNull null
                photo.uuid to PreservedPhotoFile(blobId = photo.blobId, fileName = fileName)
            }
            .toMap()

        mealBalanceDao.deleteAllItemOverrides()
        plannedEntryDao.deleteAllPlannedEntries()
        entryDao.deleteAllEntries()
        savedPlaceDao.deleteAllSavedPlaces()
        goalDao.deleteAllGoals()
        mealBalanceDao.deleteAllPhraseOverrides()

        val allRecords = syncRecordDao.getAllRecords()
            .map { it.toDomain() }
            .sortedWith(SyncBuckets::compareRecordOrder)

        var total = SyncProjectionResult()

        // 1. Independent entities + track unknown entity types.
        for (record in allRecords) {
            total += when (record.knownEntityType) {
                SyncEntityType.SAVED_PLACE -> projectSavedPlace(record.entityKey, record)
                SyncEntityType.GOAL -> projectGoal(record.entityKey, record)
                SyncEntityType.PHRASE_PLATE_OVERRIDE -> projectPhrasePlateOverride(record.entityKey, record)
                null -> SyncProjectionResult(hasUnsupportedRecords = true)
                else -> SyncProjectionResult()
            }
        }

        // 2. Entries (grouped by (localDate, slot) for slotted entries, individual for slotless) + items + photos.
        val projectedEntryGroups = HashSet<String>()
        for (record in allRecords) {
            if (record.knownEntityType != SyncEntityType.ENTRY) continue
            val groupKey = SyncRecordIndexKeys.groupKeyFor(record)
            if (groupKey != null) {
                if (projectedEntryGroups.add(groupKey)) {
                    total += projectEntryGroup(
                        groupKey = groupKey,
                        preservedPhotoFiles = preservedPhotoFiles,
                        projectDependents = false
                    )
                }
            } else {
                total += projectSlotlessEntry(
                    entryUuid = record.entityKey,
                    entryRecord = record,
                    preservedPhotoFiles = preservedPhotoFiles,
                    projectDependents = false
                )
            }
        }

        // 3. Planned entries (grouped by (plannedDate, slot)), resolving loggedEntryUuid against projected entries.
        val projectedPlanGroups = HashSet<String>()
        for (record in allRecords) {
            if (record.knownEntityType != SyncEntityType.PLANNED_ENTRY) continue
            val groupKey = SyncRecordIndexKeys.groupKeyFor(record)
            if (groupKey != null) {
                if (projectedPlanGroups.add(groupKey)) {
                    total += projectPlannedEntryGroup(groupKey = groupKey, projectDependents = false)
                }
            } else {
                val content = record.groups[SyncGroupNames.CONTENT]?.value
                if (content != null &&
                    SyncRecordMappers.decodePlannedEntryContent(content) is SyncDecodeResult.Unsupported
                ) {
                    total += SyncProjectionResult(hasUnsupportedRecords = true)
                }
            }
        }

        // 4. Item plate overrides (logged + planned item targets).
        for (record in allRecords) {
            if (record.knownEntityType != SyncEntityType.ITEM_PLATE_OVERRIDE) continue
            total += projectItemPlateOverride(record.entityKey, record)
        }

        val survivingFileNames = entryDao.getAllPhotoFileNames().toSet()
        val orphanedFileNames = preservedPhotoFiles.values.mapTo(HashSet()) { it.fileName } - survivingFileNames
        return total.copy(removedPhotoFileNames = total.removedPhotoFileNames + orphanedFileNames)
    }

    private suspend fun projectEntryKey(
        entryUuid: String,
        record: SyncRecord?,
        previousGroupKey: String?
    ): SyncProjectionResult {
        val currentGroupKey = record?.let(SyncRecordIndexKeys::groupKeyFor)
        val existingRow = entryDao.getEntryWithItemsAndPhotosByUuid(entryUuid)
        val existingRowGroupKey = existingRow?.entry?.slot?.let { slot ->
            SyncRecordIndexKeys.entryGroupKey(existingRow.entry.localDate, slot)
        }

        val childItemRows = syncRecordDao
            .getRecordsByParentKey(SyncRecordIndexKeys.entryParentKey(entryUuid))
            .filter { it.entityType == SyncEntityType.ITEM.name }
            .mapNotNull { entryDao.getItemByUuid(it.entityKey) }

        val oldGroupKeys = LinkedHashSet<String>()
        if (previousGroupKey != null && previousGroupKey != currentGroupKey) oldGroupKeys += previousGroupKey
        if (existingRowGroupKey != null && existingRowGroupKey != currentGroupKey) oldGroupKeys += existingRowGroupKey
        for (childRow in childItemRows) {
            val parentRow = entryDao.getEntryWithItemsAndPhotos(childRow.entryId)?.entry ?: continue
            val gk = parentRow.slot?.let { SyncRecordIndexKeys.entryGroupKey(parentRow.localDate, it) }
            if (gk != null && gk != currentGroupKey) oldGroupKeys += gk
        }

        val preservedPhotoFiles = snapshotPhotoFilesForEntryUuid(entryUuid, existingRow)
        var result = SyncProjectionResult()

        for (oldGroup in oldGroupKeys) {
            result += projectEntryGroup(oldGroup, preservedPhotoFiles = preservedPhotoFiles, projectDependents = true)
        }

        result += if (currentGroupKey != null) {
            projectEntryGroup(currentGroupKey, preservedPhotoFiles = preservedPhotoFiles, projectDependents = true)
        } else {
            projectSlotlessEntry(
                entryUuid = entryUuid,
                entryRecord = record,
                preservedPhotoFiles = preservedPhotoFiles,
                projectDependents = true
            )
        }

        result += reprojectDependentPlansForEntries(setOf(entryUuid))

        val survivingFiles = entryDao.getAllPhotoFileNames().toSet()
        return result.copy(removedPhotoFileNames = result.removedPhotoFileNames - survivingFiles)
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

        val preservedPhotoFiles = if (previousEntry != null) {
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

        val entryUuidsToProject = LinkedHashSet<String>()
        if (previousEntryUuid != null) entryUuidsToProject += previousEntryUuid
        if (targetEntryUuid != null) entryUuidsToProject += targetEntryUuid

        var result = SyncProjectionResult()
        for (eUuid in entryUuidsToProject) {
            val eRec = syncRecordDao.getRecord(SyncEntityType.ENTRY.name, eUuid)?.toDomain()
            val gk = eRec?.let(SyncRecordIndexKeys::groupKeyFor)
            result += if (gk != null) {
                projectEntryGroup(gk, preservedPhotoFiles = preservedPhotoFiles, projectDependents = true)
            } else {
                projectSlotlessEntry(eUuid, eRec, preservedPhotoFiles = preservedPhotoFiles, projectDependents = true)
            }
        }
        if (targetEntryUuid == null && record != null && record.groups[SyncGroupNames.FIELDS] != null) {
            result += SyncProjectionResult(hasUnsupportedRecords = true)
        }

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
            val eRec = syncRecordDao.getRecord(SyncEntityType.ENTRY.name, entryUuid)?.toDomain()
            val gk = eRec?.let(SyncRecordIndexKeys::groupKeyFor)
            result += if (gk != null) {
                projectEntryGroup(gk, preservedPhotoFiles = emptyMap(), projectDependents = true)
            } else {
                projectSlotlessEntry(entryUuid, eRec, preservedPhotoFiles = emptyMap(), projectDependents = true)
            }
        }
        if (targetItemUuid == null && record != null && record.groups[SyncGroupNames.FIELDS] != null) {
            result += SyncProjectionResult(hasUnsupportedRecords = true)
        }
        return result
    }

    private suspend fun projectEntryGroup(
        groupKey: String,
        preservedPhotoFiles: Map<String, PreservedPhotoFile>,
        projectDependents: Boolean
    ): SyncProjectionResult {
        val groupRecords = syncRecordDao
            .getRecordsByGroupKey(groupKey)
            .filter { it.entityType == SyncEntityType.ENTRY.name }
            .map { it.toDomain() }

        var hasUnsupported = false
        val visibleMembers = ArrayList<VisibleEntryMember>()
        val allGroupMemberUuids = LinkedHashSet<String>()
        for (entryRecord in groupRecords) {
            allGroupMemberUuids += entryRecord.entityKey
            val childItems = syncRecordDao
                .getRecordsByParentKey(SyncRecordIndexKeys.entryParentKey(entryRecord.entityKey))
                .filter { it.entityType == SyncEntityType.ITEM.name }
                .map { it.toDomain() }
            if (!SyncVisibility.isEntryVisible(entryRecord, childItems)) continue
            val headerReg = entryRecord.groups[SyncGroupNames.HEADER] ?: continue
            when (val decoded = SyncRecordMappers.decodeEntryHeader(headerReg.value)) {
                is SyncDecodeResult.Unsupported -> hasUnsupported = true

                is SyncDecodeResult.Ok -> visibleMembers += VisibleEntryMember(
                    record = entryRecord,
                    header = decoded.value,
                    headerHlc = headerReg.hlc,
                    childItemRecords = childItems
                )
            }
        }

        if (visibleMembers.isEmpty()) {
            var deleted = SyncProjectionResult(hasUnsupportedRecords = hasUnsupported)
            for (uuid in allGroupMemberUuids) {
                deleted += deleteProjectedEntry(entryDao.getEntryWithItemsAndPhotosByUuid(uuid))
            }
            if (projectDependents) {
                deleted += reprojectDependentPlansForEntries(allGroupMemberUuids)
            }
            return deleted
        }

        // Canonical member = smallest (createdAt, entityKey) per Section 5.5 step 2.
        visibleMembers.sortWith(compareBy<VisibleEntryMember> { it.header.createdAt }.thenBy { it.record.entityKey })
        val canonical = visibleMembers.first()

        // Location from member with greatest header.hlc (tie-break: entityKey) among those with non-null location.
        val chosenLocation = visibleMembers
            .filter { it.header.location != null }
            .maxWithOrNull(compareBy<VisibleEntryMember> { it.headerHlc }.thenBy { it.record.entityKey })
            ?.header
            ?.location

        val groupUpdatedAt = visibleMembers.maxOf { SyncVisibility.updatedAtMs(it.record) }
        val mergedHeader = canonical.header.copy(location = chosenLocation)

        val combinedPreservedPhotos = LinkedHashMap<String, PreservedPhotoFile>(preservedPhotoFiles)
        var removedCount = 0
        val removedPhotoFiles = LinkedHashSet<String>()
        for (uuid in allGroupMemberUuids) {
            if (uuid == canonical.record.entityKey) continue
            val staleRow = entryDao.getEntryWithItemsAndPhotosByUuid(uuid) ?: continue
            for (itemWithPhotos in staleRow.items) {
                for (photo in itemWithPhotos.photos) {
                    val fileName = photo.fileName ?: continue
                    combinedPreservedPhotos.putIfAbsent(
                        photo.uuid,
                        PreservedPhotoFile(blobId = photo.blobId, fileName = fileName)
                    )
                    removedPhotoFiles += fileName
                }
                mealBalanceDao.deleteItemOverrideByItemId(itemWithPhotos.item.id)
            }
            removedCount += entryDao.deleteEntryById(staleRow.entry.id)
        }

        val allChildItems = visibleMembers.flatMap { it.childItemRecords }
        var result = projectSingleEntryRow(
            canonicalUuid = canonical.record.entityKey,
            header = mergedHeader,
            entryUpdatedAt = groupUpdatedAt,
            childItemRecords = allChildItems,
            preservedPhotoFiles = combinedPreservedPhotos,
            projectItemOverrides = projectDependents
        )
        result += SyncProjectionResult(
            deletedCount = removedCount,
            hasUnsupportedRecords = hasUnsupported,
            removedPhotoFileNames = removedPhotoFiles
        )
        if (projectDependents) {
            result += reprojectDependentPlansForEntries(allGroupMemberUuids)
        }

        val survivingFiles = entryDao.getAllPhotoFileNames().toSet()
        return result.copy(removedPhotoFileNames = result.removedPhotoFileNames - survivingFiles)
    }

    private suspend fun projectSlotlessEntry(
        entryUuid: String,
        entryRecord: SyncRecord?,
        preservedPhotoFiles: Map<String, PreservedPhotoFile>,
        projectDependents: Boolean
    ): SyncProjectionResult {
        val existingEntryWithItems = entryDao.getEntryWithItemsAndPhotosByUuid(entryUuid)
        val childItemRecords = syncRecordDao
            .getRecordsByParentKey(SyncRecordIndexKeys.entryParentKey(entryUuid))
            .filter { it.entityType == SyncEntityType.ITEM.name }
            .map { it.toDomain() }

        if (entryRecord == null || !SyncVisibility.isEntryVisible(entryRecord, childItemRecords)) {
            var res = deleteProjectedEntry(existingEntryWithItems)
            if (projectDependents) {
                res += reprojectDependentPlansForEntries(setOf(entryUuid))
            }
            return res
        }

        val headerReg = entryRecord.groups[SyncGroupNames.HEADER]
            ?: return deleteProjectedEntry(existingEntryWithItems)
        val header = when (val decoded = SyncRecordMappers.decodeEntryHeader(headerReg.value)) {
            is SyncDecodeResult.Unsupported ->
                return deleteProjectedEntry(existingEntryWithItems) + SyncProjectionResult(hasUnsupportedRecords = true)

            is SyncDecodeResult.Ok -> decoded.value
        }

        var result = projectSingleEntryRow(
            canonicalUuid = entryUuid,
            header = header,
            entryUpdatedAt = SyncVisibility.updatedAtMs(entryRecord),
            childItemRecords = childItemRecords,
            preservedPhotoFiles = preservedPhotoFiles,
            projectItemOverrides = projectDependents
        )
        if (projectDependents) {
            result += reprojectDependentPlansForEntries(setOf(entryUuid))
        }
        return result
    }

    private suspend fun projectSingleEntryRow(
        canonicalUuid: String,
        header: EntryHeaderPayload,
        entryUpdatedAt: Long,
        childItemRecords: List<SyncRecord>,
        preservedPhotoFiles: Map<String, PreservedPhotoFile>,
        projectItemOverrides: Boolean
    ): SyncProjectionResult {
        val existingEntryWithItems = entryDao.getEntryWithItemsAndPhotosByUuid(canonicalUuid)
        val entryId = if (existingEntryWithItems != null) {
            entryDao.updateEntry(
                header.toEntity(uuid = canonicalUuid, updatedAt = entryUpdatedAt, id = existingEntryWithItems.entry.id)
            )
            existingEntryWithItems.entry.id
        } else {
            entryDao.insertEntry(header.toEntity(uuid = canonicalUuid, updatedAt = entryUpdatedAt))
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

        for ((existingUuid, existingWithPhotos) in existingItemsByUuid) {
            if (existingUuid !in visibleItemUuids) {
                for (photo in existingWithPhotos.photos) {
                    photo.fileName?.let(removedPhotoFiles::add)
                }
                mealBalanceDao.deleteItemOverrideByItemId(existingWithPhotos.item.id)
                deletedCount += entryDao.deleteItemById(existingWithPhotos.item.id)
            }
        }

        var tempPos = -1
        for ((existingUuid, existingWithPhotos) in existingItemsByUuid) {
            if (existingUuid in visibleItemUuids) {
                entryDao.updateItem(existingWithPhotos.item.copy(position = tempPos--))
            }
        }

        val pendingDownloads = LinkedHashSet<PendingPhotoDownload>()
        var projectedCount = 1

        visibleItems.forEachIndexed { compactedPos, visibleItem ->
            val existingItemWithPhotos: ItemWithPhotos? = existingItemsByUuid[visibleItem.uuid]
            val relocatedItem = if (existingItemWithPhotos == null) {
                entryDao.getItemByUuid(visibleItem.uuid)
            } else {
                null
            }
            val itemId = when {
                existingItemWithPhotos != null -> {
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
                }

                relocatedItem != null -> {
                    entryDao.updateItem(
                        visibleItem.payload.toEntity(
                            uuid = visibleItem.uuid,
                            entryId = entryId,
                            updatedAt = visibleItem.updatedAt,
                            position = compactedPos,
                            id = relocatedItem.id
                        )
                    )
                    relocatedItem.id
                }

                else -> {
                    entryDao.insertItem(
                        visibleItem.payload.toEntity(
                            uuid = visibleItem.uuid,
                            entryId = entryId,
                            updatedAt = visibleItem.updatedAt,
                            position = compactedPos
                        )
                    )
                }
            }
            projectedCount += 1

            val currentPhotosForItem = existingItemWithPhotos?.photos
                ?: if (relocatedItem != null) {
                    entryDao.getAllPhotos().filter { it.itemId == itemId }
                } else {
                    emptyList()
                }
            val photoResult = projectPhotosForItem(
                itemUuid = visibleItem.uuid,
                itemId = itemId,
                existingPhotos = currentPhotosForItem,
                preservedPhotoFiles = preservedPhotoFiles
            )
            projectedCount += photoResult.projectedCount
            deletedCount += photoResult.deletedCount
            hasUnsupported = hasUnsupported || photoResult.hasUnsupportedRecords
            pendingDownloads += photoResult.pendingPhotoDownloads
            removedPhotoFiles += photoResult.removedPhotoFileNames

            if (projectItemOverrides) {
                val overrideKey = SyncOverrideKey.loggedItem(visibleItem.uuid).encode()
                val overrideRecord = syncRecordDao
                    .getRecord(SyncEntityType.ITEM_PLATE_OVERRIDE.name, overrideKey)
                    ?.toDomain()
                if (overrideRecord != null) {
                    val ovResult = projectItemPlateOverride(overrideKey, overrideRecord)
                    projectedCount += ovResult.projectedCount
                    deletedCount += ovResult.deletedCount
                    hasUnsupported = hasUnsupported || ovResult.hasUnsupportedRecords
                }
            }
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

    private suspend fun projectPlannedEntryKey(
        planUuid: String,
        record: SyncRecord?,
        previousGroupKey: String?
    ): SyncProjectionResult {
        val currentGroupKey = record?.let(SyncRecordIndexKeys::groupKeyFor)
        val existingRow = plannedEntryDao.getPlannedEntryByUuid(planUuid)
        val existingRowGroupKey = existingRow?.plannedEntry?.let { plan ->
            SyncRecordIndexKeys.plannedEntryGroupKey(plan.plannedDate, plan.slot)
        }

        val oldGroupKeys = LinkedHashSet<String>()
        if (previousGroupKey != null && previousGroupKey != currentGroupKey) oldGroupKeys += previousGroupKey
        if (existingRowGroupKey != null && existingRowGroupKey != currentGroupKey) oldGroupKeys += existingRowGroupKey

        var result = SyncProjectionResult()
        for (oldGroup in oldGroupKeys) {
            result += projectPlannedEntryGroup(oldGroup, projectDependents = true)
        }
        if (currentGroupKey != null) {
            result += projectPlannedEntryGroup(currentGroupKey, projectDependents = true)
        } else {
            if (existingRow != null) {
                result += deleteProjectedPlannedEntry(existingRow)
            }
            val content = record?.groups?.get(SyncGroupNames.CONTENT)?.value
            if (content != null &&
                SyncRecordMappers.decodePlannedEntryContent(content) is SyncDecodeResult.Unsupported
            ) {
                result += SyncProjectionResult(hasUnsupportedRecords = true)
            }
        }
        return result
    }

    private suspend fun projectPlannedEntryGroup(groupKey: String, projectDependents: Boolean): SyncProjectionResult {
        val groupRecords = syncRecordDao
            .getRecordsByGroupKey(groupKey)
            .filter { it.entityType == SyncEntityType.PLANNED_ENTRY.name }
            .map { it.toDomain() }

        var hasUnsupported = false
        val visibleMembers = ArrayList<VisiblePlanMember>()
        val allGroupMemberUuids = LinkedHashSet<String>()
        for (planRecord in groupRecords) {
            allGroupMemberUuids += planRecord.entityKey
            if (!SyncVisibility.isAlive(planRecord)) continue
            val contentReg = planRecord.groups[SyncGroupNames.CONTENT] ?: continue
            val statusReg = planRecord.groups[SyncGroupNames.STATUS] ?: continue
            val contentDecoded = SyncRecordMappers.decodePlannedEntryContent(contentReg.value)
            val statusDecoded = SyncRecordMappers.decodePlannedEntryStatus(statusReg.value)
            if (contentDecoded is SyncDecodeResult.Unsupported || statusDecoded is SyncDecodeResult.Unsupported) {
                hasUnsupported = true
                continue
            }
            visibleMembers += VisiblePlanMember(
                record = planRecord,
                content = (contentDecoded as SyncDecodeResult.Ok).value,
                status = (statusDecoded as SyncDecodeResult.Ok).value,
                statusHlc = statusReg.hlc
            )
        }

        if (visibleMembers.isEmpty()) {
            var deleted = SyncProjectionResult(hasUnsupportedRecords = hasUnsupported)
            for (uuid in allGroupMemberUuids) {
                deleted += deleteProjectedPlannedEntry(plannedEntryDao.getPlannedEntryByUuid(uuid))
            }
            return deleted
        }

        // Canonical member = smallest (createdAt, entityKey) per Section 5.5 step 3.
        visibleMembers.sortWith(compareBy<VisiblePlanMember> { it.content.createdAt }.thenBy { it.record.entityKey })
        val canonical = visibleMembers.first()

        // Union planned items across members in (createdAt, entityKey) then item position order, deduplicated by UUID.
        val seenItemUuids = HashSet<String>()
        val unionedItems = ArrayList<PlannedItemPayload>()
        for (member in visibleMembers) {
            val memberItems = member.content.items.sortedWith(
                compareBy<PlannedItemPayload> { it.position }.thenBy { it.uuid }
            )
            for (item in memberItems) {
                if (seenItemUuids.add(item.uuid)) {
                    unionedItems += item
                }
            }
        }

        // Display-only status precedence: LOGGED > SKIPPED > PLANNED (tie-break: greatest status.hlc, then canonical).
        val chosenStatusMember = visibleMembers.maxWith(
            compareBy<VisiblePlanMember> { statusPrecedence(it.status.status) }
                .thenBy { it.statusHlc }
                .thenByDescending { it.content.createdAt }
                .thenByDescending { it.record.entityKey }
        )

        val resolvedLoggedEntryId = chosenStatusMember.status.loggedEntryUuid?.let { resolveEntryId(it) }
        val groupUpdatedAt = visibleMembers.maxOf { SyncVisibility.updatedAtMs(it.record) }

        var deletedCount = 0
        for (uuid in allGroupMemberUuids) {
            if (uuid == canonical.record.entityKey) continue
            val staleRow = plannedEntryDao.getPlannedEntryByUuid(uuid) ?: continue
            deletedCount += deleteProjectedPlannedEntry(staleRow).deletedCount
        }

        val existingCanonical = plannedEntryDao.getPlannedEntryByUuid(canonical.record.entityKey)
        val planEntity = PlannedEntryEntity(
            id = existingCanonical?.plannedEntry?.id ?: 0L,
            uuid = canonical.record.entityKey,
            batchId = canonical.content.batchId,
            plannedDate = canonical.content.plannedDate,
            slot = canonical.content.slot.name,
            plannedTime = canonical.content.plannedTime,
            status = chosenStatusMember.status.status.name,
            loggedEntryId = resolvedLoggedEntryId,
            loggedAsPlanned = chosenStatusMember.status.loggedAsPlanned,
            createdAt = canonical.content.createdAt,
            updatedAt = groupUpdatedAt
        )

        val plannedEntryId = if (existingCanonical != null) {
            plannedEntryDao.updatePlannedEntry(planEntity)
            existingCanonical.plannedEntry.id
        } else {
            plannedEntryDao.insertPlannedEntry(planEntity)
        }

        val existingItemsByUuid = existingCanonical?.items?.associateBy { it.uuid }.orEmpty()
        val visibleItemUuids = unionedItems.mapTo(HashSet()) { it.uuid }

        for ((existingUuid, existingItem) in existingItemsByUuid) {
            if (existingUuid !in visibleItemUuids) {
                mealBalanceDao.deleteItemOverrideByPlannedItemId(existingItem.id)
                deletedCount += plannedEntryDao.deletePlannedEntryItemById(existingItem.id)
            }
        }

        var tempPos = -1
        for ((existingUuid, existingItem) in existingItemsByUuid) {
            if (existingUuid in visibleItemUuids) {
                plannedEntryDao.updatePlannedEntryItem(existingItem.copy(position = tempPos--))
            }
        }

        val toInsert = ArrayList<PlannedEntryItemEntity>()
        unionedItems.forEachIndexed { compactedPos, item ->
            val existingItem = existingItemsByUuid[item.uuid]
                ?: plannedEntryDao.getPlannedEntryItemByUuid(item.uuid)
            if (existingItem != null) {
                plannedEntryDao.updatePlannedEntryItem(
                    item.toEntity(
                        plannedEntryId = plannedEntryId,
                        position = compactedPos,
                        id = existingItem.id
                    )
                )
            } else {
                toInsert += item.toEntity(plannedEntryId = plannedEntryId, position = compactedPos)
            }
        }
        if (toInsert.isNotEmpty()) {
            plannedEntryDao.insertPlannedEntryItems(toInsert)
        }

        var projectedCount = 1 + unionedItems.size
        if (projectDependents) {
            for (item in unionedItems) {
                val overrideKey = SyncOverrideKey.plannedItem(item.uuid).encode()
                val overrideRecord = syncRecordDao
                    .getRecord(SyncEntityType.ITEM_PLATE_OVERRIDE.name, overrideKey)
                    ?.toDomain()
                if (overrideRecord != null) {
                    val ovResult = projectItemPlateOverride(overrideKey, overrideRecord)
                    projectedCount += ovResult.projectedCount
                    deletedCount += ovResult.deletedCount
                    hasUnsupported = hasUnsupported || ovResult.hasUnsupportedRecords
                }
            }
        }

        return SyncProjectionResult(
            projectedCount = projectedCount,
            deletedCount = deletedCount,
            hasUnsupportedRecords = hasUnsupported
        )
    }

    private suspend fun resolveEntryId(entryUuid: String): Long? {
        val entryRecord = syncRecordDao.getRecord(SyncEntityType.ENTRY.name, entryUuid)?.toDomain() ?: return null
        val childItems = syncRecordDao
            .getRecordsByParentKey(SyncRecordIndexKeys.entryParentKey(entryUuid))
            .filter { it.entityType == SyncEntityType.ITEM.name }
            .map { it.toDomain() }
        if (!SyncVisibility.isEntryVisible(entryRecord, childItems)) return null

        val groupKey = SyncRecordIndexKeys.groupKeyFor(entryRecord)
        if (groupKey == null) {
            return entryDao.getEntryWithItemsAndPhotosByUuid(entryUuid)?.entry?.id
        }

        val canonicalUuid = syncRecordDao
            .getRecordsByGroupKey(groupKey)
            .filter { it.entityType == SyncEntityType.ENTRY.name }
            .map { it.toDomain() }
            .mapNotNull { candidate ->
                val candidateChildren = syncRecordDao
                    .getRecordsByParentKey(SyncRecordIndexKeys.entryParentKey(candidate.entityKey))
                    .filter { it.entityType == SyncEntityType.ITEM.name }
                    .map { it.toDomain() }
                if (!SyncVisibility.isEntryVisible(candidate, candidateChildren)) return@mapNotNull null
                val headerReg = candidate.groups[SyncGroupNames.HEADER] ?: return@mapNotNull null
                val header = (SyncRecordMappers.decodeEntryHeader(headerReg.value) as? SyncDecodeResult.Ok)?.value
                    ?: return@mapNotNull null
                header.createdAt to candidate.entityKey
            }
            .minWithOrNull(compareBy<Pair<Long, String>> { it.first }.thenBy { it.second })
            ?.second
            ?: return null

        return entryDao.getEntryWithItemsAndPhotosByUuid(canonicalUuid)?.entry?.id
    }

    private suspend fun reprojectDependentPlansForEntries(entryUuids: Set<String>): SyncProjectionResult {
        val planGroupKeys = LinkedHashSet<String>()
        for (entryUuid in entryUuids) {
            val referencingPlans = syncRecordDao
                .getRecordsByParentKey(SyncRecordIndexKeys.entryParentKey(entryUuid))
                .filter { it.entityType == SyncEntityType.PLANNED_ENTRY.name }
            for (planEntity in referencingPlans) {
                planEntity.groupKey?.let(planGroupKeys::add)
            }
        }
        var result = SyncProjectionResult()
        for (groupKey in planGroupKeys) {
            result += projectPlannedEntryGroup(groupKey, projectDependents = false)
        }
        return result
    }

    private suspend fun projectItemPlateOverride(entityKey: String, record: SyncRecord?): SyncProjectionResult {
        val parsedKey = SyncOverrideKey.parse(entityKey)
            ?: return SyncProjectionResult(hasUnsupportedRecords = record != null)

        val targetItemId: Long? = if (parsedKey.targetType == SyncOverrideTargetType.LOGGED_ITEM) {
            entryDao.getItemByUuid(parsedKey.targetUuid)?.id
        } else {
            null
        }
        val targetPlannedItemId: Long? = if (parsedKey.targetType == SyncOverrideTargetType.PLANNED_ITEM) {
            plannedEntryDao.getPlannedEntryItemByUuid(parsedKey.targetUuid)?.id
        } else {
            null
        }

        if (record == null || !SyncVisibility.isAlive(record)) {
            return SyncProjectionResult(deletedCount = deleteItemOverrideForTarget(targetItemId, targetPlannedItemId))
        }
        val fieldsReg = record.groups[SyncGroupNames.FIELDS]
            ?: return SyncProjectionResult(
                deletedCount = deleteItemOverrideForTarget(targetItemId, targetPlannedItemId)
            )

        return when (val decoded = SyncRecordMappers.decodeItemPlateOverrideFields(fieldsReg.value)) {
            is SyncDecodeResult.Unsupported -> SyncProjectionResult(
                deletedCount = deleteItemOverrideForTarget(targetItemId, targetPlannedItemId),
                hasUnsupportedRecords = true
            )

            is SyncDecodeResult.Ok -> {
                if (targetItemId == null && targetPlannedItemId == null) {
                    return SyncProjectionResult()
                }
                val existing = when {
                    targetItemId != null -> mealBalanceDao.getItemOverrideByItemId(targetItemId)
                    else -> mealBalanceDao.getItemOverrideByPlannedItemId(checkNotNull(targetPlannedItemId))
                }
                val updatedAt = SyncVisibility.updatedAtMs(record)
                mealBalanceDao.upsertItemOverride(
                    decoded.value.toEntity(
                        itemId = targetItemId,
                        plannedItemId = targetPlannedItemId,
                        updatedAt = updatedAt,
                        id = existing?.id ?: 0L
                    )
                )
                SyncProjectionResult(projectedCount = 1)
            }
        }
    }

    private suspend fun deleteItemOverrideForTarget(itemId: Long?, plannedItemId: Long?): Int = when {
        itemId != null -> mealBalanceDao.deleteItemOverrideByItemId(itemId)
        plannedItemId != null -> mealBalanceDao.deleteItemOverrideByPlannedItemId(plannedItemId)
        else -> 0
    }

    private suspend fun snapshotPhotoFilesForEntryUuid(
        entryUuid: String,
        existingRow: EntryWithItemsAndPhotos?
    ): Map<String, PreservedPhotoFile> {
        val preserved = LinkedHashMap<String, PreservedPhotoFile>()
        if (existingRow != null) {
            for (item in existingRow.items) {
                for (photo in item.photos) {
                    val fileName = photo.fileName ?: continue
                    preserved[photo.uuid] = PreservedPhotoFile(blobId = photo.blobId, fileName = fileName)
                }
            }
        }
        val childItemUuids = syncRecordDao
            .getRecordsByParentKey(SyncRecordIndexKeys.entryParentKey(entryUuid))
            .filter { it.entityType == SyncEntityType.ITEM.name }
            .map { it.entityKey }
        for (itemUuid in childItemUuids) {
            val itemEntity = entryDao.getItemByUuid(itemUuid) ?: continue
            val parentWithItems = entryDao.getEntryWithItemsAndPhotos(itemEntity.entryId) ?: continue
            val itemWithPhotos = parentWithItems.items.firstOrNull { it.item.id == itemEntity.id } ?: continue
            for (photo in itemWithPhotos.photos) {
                val fileName = photo.fileName ?: continue
                preserved.putIfAbsent(photo.uuid, PreservedPhotoFile(blobId = photo.blobId, fileName = fileName))
            }
        }
        return preserved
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

    private suspend fun deleteProjectedEntry(existing: EntryWithItemsAndPhotos?): SyncProjectionResult {
        if (existing == null) return SyncProjectionResult()
        val removedFiles = existing.items
            .flatMap { it.photos }
            .mapNotNull { it.fileName }
            .toSet()
        for (item in existing.items) {
            mealBalanceDao.deleteItemOverrideByItemId(item.item.id)
        }
        val deleted = entryDao.deleteEntryById(existing.entry.id)
        return SyncProjectionResult(deletedCount = deleted, removedPhotoFileNames = removedFiles)
    }

    private suspend fun deleteProjectedPlannedEntry(existing: PlannedEntryWithItems?): SyncProjectionResult {
        if (existing == null) return SyncProjectionResult()
        for (item in existing.items) {
            mealBalanceDao.deleteItemOverrideByPlannedItemId(item.id)
        }
        val deleted = plannedEntryDao.deletePlannedEntryById(existing.plannedEntry.id)
        return SyncProjectionResult(deletedCount = deleted)
    }

    private fun statusPrecedence(status: PlannedEntryStatus): Int = when (status) {
        PlannedEntryStatus.LOGGED -> 2
        PlannedEntryStatus.SKIPPED -> 1
        PlannedEntryStatus.PLANNED -> 0
    }

    private data class PreservedPhotoFile(val blobId: String?, val fileName: String)

    private data class VisibleEntryMember(
        val record: SyncRecord,
        val header: EntryHeaderPayload,
        val headerHlc: String,
        val childItemRecords: List<SyncRecord>
    )

    private data class VisiblePlanMember(
        val record: SyncRecord,
        val content: PlannedEntryContentPayload,
        val status: PlannedEntryStatusPayload,
        val statusHlc: String
    )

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
