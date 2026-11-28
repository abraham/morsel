package fyi.morsel.data.sync

import fyi.morsel.data.PlannedEntryStatus
import fyi.morsel.data.db.EntryDao
import fyi.morsel.data.db.MealBalanceDao
import fyi.morsel.data.db.PlannedEntryDao
import fyi.morsel.data.db.PlannedEntryEntity
import fyi.morsel.data.db.PlannedEntryItemEntity
import fyi.morsel.data.db.PlannedEntryWithItems
import fyi.morsel.data.db.SyncRecordDao

internal class SyncPlannedEntryProjector(
    private val syncRecordDao: SyncRecordDao,
    private val entryDao: EntryDao,
    private val plannedEntryDao: PlannedEntryDao,
    private val mealBalanceDao: MealBalanceDao,
    private val projectItemPlateOverride: suspend (String, SyncRecord?) -> SyncProjectionResult
) {
    suspend fun projectPlannedEntryKey(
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

    suspend fun projectPlannedEntryGroup(groupKey: String, projectDependents: Boolean): SyncProjectionResult {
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

    suspend fun reprojectDependentPlansForEntries(entryUuids: Set<String>): SyncProjectionResult {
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

    private data class VisiblePlanMember(
        val record: SyncRecord,
        val content: PlannedEntryContentPayload,
        val status: PlannedEntryStatusPayload,
        val statusHlc: String
    )
}
