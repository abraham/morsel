package fyi.morsel.data.sync

import fyi.morsel.data.db.EntryEntity
import fyi.morsel.data.db.GoalEntity
import fyi.morsel.data.db.ItemEntity
import fyi.morsel.data.db.ItemPhotoEntity
import fyi.morsel.data.db.ItemPlateOverrideEntity
import fyi.morsel.data.db.PhrasePlateOverrideEntity
import fyi.morsel.data.db.PlannedEntryEntity
import fyi.morsel.data.db.PlannedEntryItemEntity
import fyi.morsel.data.db.SavedMealEntity
import fyi.morsel.data.db.SavedPlaceEntity
import fyi.morsel.data.db.SyncBlobQueueDao
import fyi.morsel.data.db.SyncBlobQueueEntity
import fyi.morsel.data.db.SyncBucketStateDao
import fyi.morsel.data.db.SyncBucketStateEntity
import fyi.morsel.data.db.SyncRecordDao
import kotlinx.serialization.json.JsonObject

/**
 * Captures local repository mutations into `sync_records` inside the caller's Room transaction
 * (specs/device-sync.md Section 7.2).
 *
 * - Compares each affected group's canonical value against the stored group and bumps the HLC ONLY for groups
 *   whose canonical bytes changed.
 * - Preserves unknown groups and unknown fields inside known groups verbatim (Section 5.6).
 * - Marks affected buckets dirty in `sync_bucket_state` and notifies [onLocalMutation].
 * - When [isSyncEnabled] is `false`, every capture method is a strict no-op (zero sync rows accumulated).
 */
class SyncRecordWriter(
    private val syncRecordDao: SyncRecordDao,
    private val syncBucketStateDao: SyncBucketStateDao,
    private val hlcClock: PersistentHlcClock,
    private val isSyncEnabled: () -> Boolean,
    private val selfDeviceIdProvider: () -> String?,
    private val onLocalMutation: () -> Unit = {},
    private val syncBlobQueueDao: SyncBlobQueueDao? = null
) {
    val isEnabled: Boolean
        get() = isSyncEnabled()

    // ---- ENTRY / ITEM / ITEM_PHOTO ----

    suspend fun captureEntry(entry: EntryEntity): Boolean = captureAliveRecord(
        entityType = SyncEntityType.ENTRY.name,
        entityKey = entry.uuid
    ) { existing ->
        mapOf(
            SyncGroupNames.HEADER to SyncRecordMappers.encodeEntryHeader(
                entry = entry,
                existingValue = existing?.groups?.get(SyncGroupNames.HEADER)?.value
            )
        )
    }

    /**
     * Deletes every other visible `ENTRY` member in `(localDate, slot)` except [canonicalUuid].
     * Used when moving a merged entry to a new date/slot, clearing a merged entry's location, or absorbing
     * a collided entry group into [canonicalUuid] (Section 5.5 step 2).
     */
    suspend fun absorbOtherEntryMembers(localDate: String, slot: String?, canonicalUuid: String): Boolean {
        if (!isSyncEnabled() || slot == null) return false
        val groupKey = SyncRecordIndexKeys.entryGroupKey(localDate, slot)
        val groupRecords = syncRecordDao
            .getRecordsByGroupKey(groupKey)
            .filter { it.entityType == SyncEntityType.ENTRY.name && it.entityKey != canonicalUuid }
            .map { it.toDomain() }

        var anyChanged = false
        for (member in groupRecords) {
            val childItems = syncRecordDao
                .getRecordsByParentKey(SyncRecordIndexKeys.entryParentKey(member.entityKey))
                .filter { it.entityType == SyncEntityType.ITEM.name }
                .map { it.toDomain() }
            if (SyncVisibility.isEntryVisible(member, childItems)) {
                if (captureDelete(SyncEntityType.ENTRY.name, member.entityKey)) {
                    anyChanged = true
                }
            }
        }
        return anyChanged
    }

    /**
     * Deletes [entry] and every other visible member in its `(localDate, slot)` group (Section 5.5 step 2).
     * Cascaded child items/photos/overrides are intentionally NOT captured individually (Section 7.2).
     */
    suspend fun captureDeleteEntry(entry: EntryEntity): Boolean {
        if (!isSyncEnabled()) return false
        var changed = captureDelete(SyncEntityType.ENTRY.name, entry.uuid)
        if (entry.slot != null) {
            if (absorbOtherEntryMembers(entry.localDate, entry.slot, canonicalUuid = entry.uuid)) {
                changed = true
            }
        }
        return changed
    }

    suspend fun captureItem(item: ItemEntity, entryUuid: String): Boolean = captureAliveRecord(
        entityType = SyncEntityType.ITEM.name,
        entityKey = item.uuid
    ) { existing ->
        mapOf(
            SyncGroupNames.FIELDS to SyncRecordMappers.encodeItemFields(
                item = item,
                entryUuid = entryUuid,
                existingValue = existing?.groups?.get(SyncGroupNames.FIELDS)?.value
            )
        )
    }

    suspend fun captureDeleteItem(itemUuid: String): Boolean = captureDelete(SyncEntityType.ITEM.name, itemUuid)

    suspend fun captureItemPhoto(photo: ItemPhotoEntity, itemUuid: String): Boolean {
        val blobId = photo.blobId ?: return false
        val captured = captureAliveRecord(
            entityType = SyncEntityType.ITEM_PHOTO.name,
            entityKey = photo.uuid
        ) { existing ->
            mapOf(
                SyncGroupNames.FIELDS to SyncRecordMappers.encodeItemPhotoFields(
                    photo = photo,
                    itemUuid = itemUuid,
                    blobId = blobId,
                    existingValue = existing?.groups?.get(SyncGroupNames.FIELDS)?.value
                )
            )
        }
        if (captured && photo.fileName != null) {
            syncBlobQueueDao?.insertIfAbsent(
                SyncBlobQueueEntity(
                    blobId = blobId,
                    photoUuid = photo.uuid,
                    direction = SyncBlobDirections.UPLOAD,
                    state = SyncBlobStates.PENDING
                )
            )
        }
        return captured
    }

    suspend fun captureDeleteItemPhoto(photoUuid: String): Boolean =
        captureDelete(SyncEntityType.ITEM_PHOTO.name, photoUuid)

    /**
     * Returns alive `ITEM_PHOTO` entities from `sync_records` for [itemUuid] not present in [existingPhotoUuids],
     * so Undo (`restoreEntry`) re-attaches undownloaded (`fileName = null`) synced photos cleanly.
     */
    suspend fun pendingPhotosForRestoredItem(
        itemUuid: String,
        itemId: Long,
        existingPhotoUuids: Set<String>,
        startPosition: Int
    ): List<ItemPhotoEntity> {
        if (!isSyncEnabled()) return emptyList()
        val photoRecords = syncRecordDao
            .getRecordsByParentKey(SyncRecordIndexKeys.itemParentKey(itemUuid))
            .filter { it.entityType == SyncEntityType.ITEM_PHOTO.name && it.entityKey !in existingPhotoUuids }
            .map { it.toDomain() }
            .filter { SyncVisibility.isAlive(it) }

        val payloads = photoRecords.mapNotNull { record ->
            val fields = record.groups[SyncGroupNames.FIELDS]?.value ?: return@mapNotNull null
            val decoded = (SyncRecordMappers.decodeItemPhotoFields(fields) as? SyncDecodeResult.Ok)?.value
                ?: return@mapNotNull null
            record.entityKey to decoded
        }.sortedWith(
            compareBy<Pair<String, ItemPhotoFieldsPayload>> {
                it.second.position
            }.thenBy { it.second.createdAt }.thenBy { it.first }
        )

        return payloads.mapIndexed { offset, (uuid, payload) ->
            payload.toEntity(uuid = uuid, itemId = itemId, fileName = null, position = startPosition + offset)
        }
    }

    // ---- PLANNED_ENTRY ----

    /**
     * Captures a local action on a `PLANNED_ENTRY`: absorbs any other visible members in [previousGroupDate]/[previousGroupSlot]
     * (and in the plan's current `(plannedDate, slot)`) by writing the plan's current unioned [items] into the
     * canonical member's `content` and deleting the non-canonical members in the same transaction (Section 5.5 step 3).
     */
    suspend fun capturePlannedEntry(
        plan: PlannedEntryEntity,
        items: List<PlannedEntryItemEntity>,
        loggedEntryUuid: String?,
        previousPlannedDate: String = plan.plannedDate,
        previousSlot: String = plan.slot
    ): Boolean {
        if (!isSyncEnabled()) return false
        var changed = captureAliveRecord(
            entityType = SyncEntityType.PLANNED_ENTRY.name,
            entityKey = plan.uuid
        ) { existing ->
            mapOf(
                SyncGroupNames.CONTENT to SyncRecordMappers.encodePlannedEntryContent(
                    plan = plan,
                    items = items,
                    existingValue = existing?.groups?.get(SyncGroupNames.CONTENT)?.value
                ),
                SyncGroupNames.STATUS to SyncRecordMappers.encodePlannedEntryStatus(
                    plan = plan,
                    loggedEntryUuid = loggedEntryUuid,
                    existingValue = existing?.groups?.get(SyncGroupNames.STATUS)?.value
                )
            )
        }

        if (absorbOtherPlanMembers(previousPlannedDate, previousSlot, canonicalUuid = plan.uuid)) {
            changed = true
        }
        if (plan.plannedDate != previousPlannedDate || plan.slot != previousSlot) {
            if (absorbOtherPlanMembers(plan.plannedDate, plan.slot, canonicalUuid = plan.uuid)) {
                changed = true
            }
        }
        return changed
    }

    /** Deletes [plan] and every other visible member in its `(plannedDate, slot)` group (Section 5.5 step 3). */
    suspend fun captureDeletePlannedEntry(plan: PlannedEntryEntity): Boolean {
        if (!isSyncEnabled()) return false
        var changed = captureDelete(SyncEntityType.PLANNED_ENTRY.name, plan.uuid)
        if (absorbOtherPlanMembers(plan.plannedDate, plan.slot, canonicalUuid = plan.uuid)) {
            changed = true
        }
        return changed
    }

    private suspend fun absorbOtherPlanMembers(plannedDate: String, slot: String, canonicalUuid: String): Boolean {
        val groupKey = SyncRecordIndexKeys.plannedEntryGroupKey(plannedDate, slot)
        val otherMembers = syncRecordDao
            .getRecordsByGroupKey(groupKey)
            .filter { it.entityType == SyncEntityType.PLANNED_ENTRY.name && it.entityKey != canonicalUuid }
            .map { it.toDomain() }
        var anyChanged = false
        for (member in otherMembers) {
            if (SyncVisibility.isAlive(member)) {
                if (captureDelete(SyncEntityType.PLANNED_ENTRY.name, member.entityKey)) {
                    anyChanged = true
                }
            }
        }
        return anyChanged
    }

    // ---- SAVED_PLACE ----

    suspend fun captureSavedPlace(place: SavedPlaceEntity): Boolean = captureAliveRecord(
        entityType = SyncEntityType.SAVED_PLACE.name,
        entityKey = place.uuid
    ) { existing ->
        mapOf(
            SyncGroupNames.FIELDS to SyncRecordMappers.encodeSavedPlaceFields(
                place = place,
                existingValue = existing?.groups?.get(SyncGroupNames.FIELDS)?.value
            )
        )
    }

    suspend fun captureDeleteSavedPlace(uuid: String): Boolean = captureDelete(SyncEntityType.SAVED_PLACE.name, uuid)

    // ---- SAVED_MEAL ----

    suspend fun captureSavedMeal(meal: SavedMealEntity): Boolean = captureAliveRecord(
        entityType = SyncEntityType.SAVED_MEAL.name,
        entityKey = meal.uuid
    ) { existing ->
        mapOf(
            SyncGroupNames.FIELDS to SyncEntryRecordMappers.encodeSavedMealFields(
                meal = meal,
                existingValue = existing?.groups?.get(SyncGroupNames.FIELDS)?.value
            )
        )
    }

    suspend fun captureDeleteSavedMeal(uuid: String): Boolean = captureDelete(SyncEntityType.SAVED_MEAL.name, uuid)

    // ---- GOAL ----

    suspend fun captureGoal(goal: GoalEntity): Boolean = captureAliveRecord(
        entityType = SyncEntityType.GOAL.name,
        entityKey = goal.uuid
    ) { existing ->
        mapOf(
            SyncGroupNames.DEFINITION to SyncRecordMappers.encodeGoalDefinition(
                goal = goal,
                existingValue = existing?.groups?.get(SyncGroupNames.DEFINITION)?.value
            ),
            SyncGroupNames.STATE to SyncRecordMappers.encodeGoalState(
                goal = goal,
                existingValue = existing?.groups?.get(SyncGroupNames.STATE)?.value
            )
        )
    }

    suspend fun captureDeleteGoal(uuid: String): Boolean = captureDelete(SyncEntityType.GOAL.name, uuid)

    // ---- ITEM_PLATE_OVERRIDE ----

    suspend fun captureItemPlateOverride(overrideKey: SyncOverrideKey, override: ItemPlateOverrideEntity): Boolean =
        captureAliveRecord(
            entityType = SyncEntityType.ITEM_PLATE_OVERRIDE.name,
            entityKey = overrideKey.encode()
        ) { existing ->
            mapOf(
                SyncGroupNames.FIELDS to SyncRecordMappers.encodeItemPlateOverrideFields(
                    override = override,
                    existingValue = existing?.groups?.get(SyncGroupNames.FIELDS)?.value
                )
            )
        }

    suspend fun captureDeleteItemPlateOverride(overrideKey: SyncOverrideKey): Boolean =
        captureDelete(SyncEntityType.ITEM_PLATE_OVERRIDE.name, overrideKey.encode())

    // ---- PHRASE_PLATE_OVERRIDE ----

    suspend fun capturePhrasePlateOverride(override: PhrasePlateOverrideEntity): Boolean = captureAliveRecord(
        entityType = SyncEntityType.PHRASE_PLATE_OVERRIDE.name,
        entityKey = override.normalizedPhrase
    ) { existing ->
        mapOf(
            SyncGroupNames.FIELDS to SyncRecordMappers.encodePhrasePlateOverrideFields(
                override = override,
                existingValue = existing?.groups?.get(SyncGroupNames.FIELDS)?.value
            )
        )
    }

    suspend fun captureDeletePhrasePlateOverride(normalizedPhrase: String): Boolean =
        captureDelete(SyncEntityType.PHRASE_PLATE_OVERRIDE.name, normalizedPhrase)

    // ---- Core capture primitives ----

    internal suspend fun captureAliveRecord(
        entityType: String,
        entityKey: String,
        buildNonLifecycleGroups: (existing: SyncRecord?) -> Map<String, JsonObject>
    ): Boolean {
        if (!isSyncEnabled()) return false
        val deviceId = selfDeviceIdProvider() ?: return false

        val existingRecord = syncRecordDao.getRecord(entityType, entityKey)?.toDomain()
        val desiredGroups = LinkedHashMap<String, JsonObject>()
        desiredGroups[SyncGroupNames.LIFECYCLE] = SyncRecordMappers.encodeLifecycle(
            deleted = false,
            existingValue = existingRecord?.groups?.get(SyncGroupNames.LIFECYCLE)?.value
        )
        desiredGroups.putAll(buildNonLifecycleGroups(existingRecord))

        val updatedGroups = LinkedHashMap<String, SyncGroupRegister>(existingRecord?.groups.orEmpty())
        var anyChanged = false
        for ((groupName, newValue) in desiredGroups) {
            val existingBytes = updatedGroups[groupName]?.canonicalValueBytes()
            val newBytes = CanonicalJson.encodeToBytes(newValue)
            if (existingBytes == null || !existingBytes.contentEquals(newBytes)) {
                val hlc = hlcClock.nextLocal(deviceId)
                updatedGroups[groupName] = SyncGroupRegister(hlc = hlc.encode(), value = newValue)
                anyChanged = true
            }
        }
        if (!anyChanged) return false

        val nextRecord = SyncRecord(
            entityType = entityType,
            entityKey = entityKey,
            groups = updatedGroups
        )
        syncRecordDao.upsertRecord(nextRecord.toEntity())
        markBucketDirty(nextRecord.bucket)
        onLocalMutation()
        return true
    }

    internal suspend fun captureDelete(entityType: String, entityKey: String): Boolean {
        if (!isSyncEnabled()) return false
        val deviceId = selfDeviceIdProvider() ?: return false

        val existingRecord = syncRecordDao.getRecord(entityType, entityKey)?.toDomain()
        val updatedGroups = LinkedHashMap<String, SyncGroupRegister>(existingRecord?.groups.orEmpty())
        val deleteValue = SyncRecordMappers.encodeLifecycle(
            deleted = true,
            existingValue = existingRecord?.groups?.get(SyncGroupNames.LIFECYCLE)?.value
        )
        // Always bump lifecycle.hlc on delete so a record previously restored by a concurrent edit
        // (where lifecycle.deleted was already true with an older HLC) transitions cleanly to deleted.
        val hlc = hlcClock.nextLocal(deviceId)
        updatedGroups[SyncGroupNames.LIFECYCLE] = SyncGroupRegister(hlc = hlc.encode(), value = deleteValue)

        val nextRecord = SyncRecord(
            entityType = entityType,
            entityKey = entityKey,
            groups = updatedGroups
        )
        syncRecordDao.upsertRecord(nextRecord.toEntity())
        markBucketDirty(nextRecord.bucket)
        onLocalMutation()
        return true
    }

    private suspend fun markBucketDirty(bucket: String) {
        val existing = syncBucketStateDao.getBucket(bucket)
        syncBucketStateDao.upsertBucket(
            existing?.copy(dirty = true, contentHash = null) ?: SyncBucketStateEntity(bucket = bucket, dirty = true)
        )
    }
}
