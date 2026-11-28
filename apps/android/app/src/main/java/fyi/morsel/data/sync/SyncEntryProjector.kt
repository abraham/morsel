package fyi.morsel.data.sync

import fyi.morsel.data.db.EntryDao
import fyi.morsel.data.db.EntryWithItemsAndPhotos
import fyi.morsel.data.db.ItemPhotoEntity
import fyi.morsel.data.db.ItemWithPhotos
import fyi.morsel.data.db.MealBalanceDao
import fyi.morsel.data.db.SyncRecordDao

internal data class PreservedPhotoFile(val blobId: String?, val fileName: String)

internal class SyncEntryProjector(
    private val syncRecordDao: SyncRecordDao,
    private val entryDao: EntryDao,
    private val mealBalanceDao: MealBalanceDao,
    private val projectItemPlateOverride: suspend (String, SyncRecord?) -> SyncProjectionResult,
    private val reprojectDependentPlansForEntries: suspend (Set<String>) -> SyncProjectionResult
) {
    suspend fun snapshotAllPhotoFiles(): Map<String, PreservedPhotoFile> = entryDao.getAllPhotos()
        .mapNotNull { photo ->
            val fileName = photo.fileName ?: return@mapNotNull null
            photo.uuid to PreservedPhotoFile(blobId = photo.blobId, fileName = fileName)
        }
        .toMap()

    suspend fun projectEntryKey(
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

    suspend fun projectItemKey(itemUuid: String, record: SyncRecord?): SyncProjectionResult {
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

    suspend fun projectItemPhotoKey(photoUuid: String, record: SyncRecord?): SyncProjectionResult {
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

    suspend fun projectEntryGroup(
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

    suspend fun projectSlotlessEntry(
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

    private data class VisibleEntryMember(
        val record: SyncRecord,
        val header: EntryHeaderPayload,
        val headerHlc: String,
        val childItemRecords: List<SyncRecord>
    )

    private data class VisibleItem(val uuid: String, val payload: ItemFieldsPayload, val updatedAt: Long)

    private data class VisiblePhoto(val uuid: String, val payload: ItemPhotoFieldsPayload)
}
