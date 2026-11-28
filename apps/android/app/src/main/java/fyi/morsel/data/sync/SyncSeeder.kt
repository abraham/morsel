package fyi.morsel.data.sync

import fyi.morsel.data.OsmElementType
import fyi.morsel.data.PlaceKey
import fyi.morsel.data.db.EntryDao
import fyi.morsel.data.db.EntryEntity
import fyi.morsel.data.db.GoalDao
import fyi.morsel.data.db.GoalEntity
import fyi.morsel.data.db.ItemEntity
import fyi.morsel.data.db.ItemPhotoEntity
import fyi.morsel.data.db.ItemPlateOverrideEntity
import fyi.morsel.data.db.MealBalanceDao
import fyi.morsel.data.db.PhrasePlateOverrideEntity
import fyi.morsel.data.db.PlannedEntryDao
import fyi.morsel.data.db.PlannedEntryEntity
import fyi.morsel.data.db.PlannedEntryItemEntity
import fyi.morsel.data.db.SavedMealDao
import fyi.morsel.data.db.SavedPlaceDao
import fyi.morsel.data.db.SavedPlaceEntity
import fyi.morsel.data.db.SyncBlobQueueDao
import fyi.morsel.data.db.SyncBlobQueueEntity
import fyi.morsel.data.db.SyncBucketStateDao
import fyi.morsel.data.db.SyncBucketStateEntity
import fyi.morsel.data.db.SyncRecordDao
import kotlinx.serialization.json.JsonObject

object SyncBlobDirections {
    const val UPLOAD = "UPLOAD"
    const val DOWNLOAD = "DOWNLOAD"
}

object SyncBlobStates {
    const val PENDING = "PENDING"
    const val IN_PROGRESS = "IN_PROGRESS"
    const val DONE = "DONE"
    const val FAILED = "FAILED"
}

/**
 * Snapshot of imported rows from a `.morsel` archive to seed and merge when sync is enabled
 * (specs/device-sync.md Sections 7.3 & 7.4 step 4).
 */
data class SyncImportBatch(
    val entries: List<ImportedEntry> = emptyList(),
    val savedPlaces: List<SavedPlaceEntity> = emptyList(),
    val plannedEntries: List<ImportedPlannedEntry> = emptyList(),
    val goals: List<GoalEntity> = emptyList(),
    val itemPlateOverrides: List<ImportedItemPlateOverride> = emptyList(),
    val phrasePlateOverrides: List<PhrasePlateOverrideEntity> = emptyList()
)

data class ImportedEntry(val entry: EntryEntity, val items: List<ImportedItem> = emptyList())

data class ImportedItem(val item: ItemEntity, val photos: List<ItemPhotoEntity> = emptyList())

data class ImportedPlannedEntry(
    val plan: PlannedEntryEntity,
    val items: List<PlannedEntryItemEntity>,
    val loggedEntryUuid: String? = null
)

data class ImportedItemPlateOverride(val key: SyncOverrideKey, val override: ItemPlateOverrideEntity)

data class SyncSeedResult(
    val seededRecordCount: Int,
    val changedRecordCount: Int,
    val adoptedSavedPlaceCount: Int,
    val enqueuedPhotoUploadCount: Int,
    val dirtyBuckets: Set<String>
) {
    companion object {
        val EMPTY = SyncSeedResult(
            seededRecordCount = 0,
            changedRecordCount = 0,
            adoptedSavedPlaceCount = 0,
            enqueuedPhotoUploadCount = 0,
            dirtyBuckets = emptySet()
        )
    }
}

/**
 * Seeds `sync_records` from pre-existing local Room tables (vault creation, Merge join) or imported `.morsel`
 * archive rows using historical HLCs `(row.updated_at, 0, selfDeviceId)` (or `created_at` where no `updated_at`
 * exists), merging by the standard CRDT rule so historical rows NEVER override newer vault edits or deletions
 * (specs/device-sync.md Sections 7.3 & 7.4).
 */
class SyncSeeder(
    private val syncRecordDao: SyncRecordDao,
    private val syncBucketStateDao: SyncBucketStateDao,
    private val syncBlobQueueDao: SyncBlobQueueDao,
    private val hlcClock: PersistentHlcClock,
    private val projector: SyncProjector,
    private val entryDao: EntryDao,
    private val savedPlaceDao: SavedPlaceDao,
    private val plannedEntryDao: PlannedEntryDao,
    private val goalDao: GoalDao,
    private val mealBalanceDao: MealBalanceDao,
    private val isSyncEnabled: () -> Boolean = { true },
    private val savedMealDao: SavedMealDao? = null
) {
    /**
     * Seeds all synced Room tables into `sync_records` (for vault creation or Merge join).
     *
     * When [adoptRemoteSavedPlaceKeys] is `true` (Merge join, Section 7.4 step 3), local `saved_places` matching
     * a visible remote `SAVED_PLACE` in `sync_records` by [PlaceKey] adopt the remote UUID instead of duplicating.
     * Callers MUST execute this inside a Room transaction.
     */
    suspend fun seedFromLocalDatabase(
        selfDeviceId: String,
        adoptRemoteSavedPlaceKeys: Boolean = false,
        photoBlobIdResolver: suspend (fileName: String) -> String? = { null }
    ): SyncSeedResult {
        SyncCrypto.requireCanonicalUuid(selfDeviceId, "selfDeviceId")

        val remotePlacesByKey = if (adoptRemoteSavedPlaceKeys) {
            loadVisibleSavedPlaceUuidsByPlaceKey()
        } else {
            emptyMap()
        }
        val existingRemoteBlobIds = loadAliveItemPhotoBlobIds()

        val seededHlcs = ArrayList<Hlc>()
        val dirtyBuckets = LinkedHashSet<String>()
        var seededCount = 0
        var changedCount = 0
        var adoptedPlaces = 0
        var enqueuedUploads = 0

        // 1. Entries, items, and item photos.
        val allEntries = entryDao.getAllEntriesWithItemsAndPhotos()
        val entryUuidById = HashMap<Long, String>(allEntries.size)
        val itemUuidById = HashMap<Long, String>()

        for (entryWithItems in allEntries) {
            val entry = entryWithItems.entry
            entryUuidById[entry.id] = entry.uuid

            val entryHlc = seededHlc(entry.updatedAt, selfDeviceId)
            val entryRecord = SyncRecord(
                entityType = SyncEntityType.ENTRY.name,
                entityKey = entry.uuid,
                groups = mapOf(
                    SyncGroupNames.LIFECYCLE to SyncGroupRegister(
                        entryHlc.encode(),
                        SyncRecordMappers.encodeLifecycle(false)
                    ),
                    SyncGroupNames.HEADER to SyncGroupRegister(
                        entryHlc.encode(),
                        SyncRecordMappers.encodeEntryHeader(entry)
                    )
                )
            )
            seededHlcs += entryHlc
            seededCount += 1
            if (mergeSeededRecord(entryRecord, dirtyBuckets).changed) changedCount += 1

            for (itemWithPhotos in entryWithItems.items) {
                val item = itemWithPhotos.item
                itemUuidById[item.id] = item.uuid

                val itemHlc = seededHlc(item.updatedAt, selfDeviceId)
                val itemRecord = SyncRecord(
                    entityType = SyncEntityType.ITEM.name,
                    entityKey = item.uuid,
                    groups = mapOf(
                        SyncGroupNames.LIFECYCLE to SyncGroupRegister(
                            itemHlc.encode(),
                            SyncRecordMappers.encodeLifecycle(false)
                        ),
                        SyncGroupNames.FIELDS to SyncGroupRegister(
                            itemHlc.encode(),
                            SyncRecordMappers.encodeItemFields(item, entryUuid = entry.uuid)
                        )
                    )
                )
                seededHlcs += itemHlc
                seededCount += 1
                if (mergeSeededRecord(itemRecord, dirtyBuckets).changed) changedCount += 1

                for (photo in itemWithPhotos.photos) {
                    val resolvedBlobId = photo.blobId ?: photo.fileName?.let { photoBlobIdResolver(it) }
                    if (resolvedBlobId == null) continue
                    if (photo.blobId == null) {
                        entryDao.updatePhoto(photo.copy(blobId = resolvedBlobId))
                    }
                    // ITEM_PHOTO has no updated_at column -> seed from created_at (Section 7.3).
                    val photoHlc = seededHlc(photo.createdAt, selfDeviceId)
                    val photoRecord = SyncRecord(
                        entityType = SyncEntityType.ITEM_PHOTO.name,
                        entityKey = photo.uuid,
                        groups = mapOf(
                            SyncGroupNames.LIFECYCLE to SyncGroupRegister(
                                photoHlc.encode(),
                                SyncRecordMappers.encodeLifecycle(false)
                            ),
                            SyncGroupNames.FIELDS to SyncGroupRegister(
                                photoHlc.encode(),
                                SyncRecordMappers.encodeItemPhotoFields(
                                    photo = photo.copy(blobId = resolvedBlobId),
                                    itemUuid = item.uuid,
                                    blobId = resolvedBlobId
                                )
                            )
                        )
                    )
                    seededHlcs += photoHlc
                    seededCount += 1
                    val photoMerge = mergeSeededRecord(photoRecord, dirtyBuckets)
                    if (photoMerge.changed) changedCount += 1

                    if (
                        photo.fileName != null &&
                        SyncVisibility.isAlive(photoMerge.record) &&
                        resolvedBlobId !in existingRemoteBlobIds &&
                        enqueuePhotoUpload(blobId = resolvedBlobId, photoUuid = photo.uuid)
                    ) {
                        enqueuedUploads += 1
                    }
                }
            }
        }

        // 2. Saved places (with PlaceKey adoption during Merge join).
        for (place in savedPlaceDao.getAllSavedPlaces()) {
            val placeKey = place.toPlaceKey()
            val adoptedUuid = remotePlacesByKey[placeKey]
            val targetUuid = if (adoptedUuid != null && adoptedUuid != place.uuid) {
                adoptedPlaces += 1
                adoptedUuid
            } else {
                place.uuid
            }

            val placeHlc = seededHlc(place.updatedAt, selfDeviceId)
            val placeRecord = SyncRecord(
                entityType = SyncEntityType.SAVED_PLACE.name,
                entityKey = targetUuid,
                groups = mapOf(
                    SyncGroupNames.LIFECYCLE to SyncGroupRegister(
                        placeHlc.encode(),
                        SyncRecordMappers.encodeLifecycle(false)
                    ),
                    SyncGroupNames.FIELDS to SyncGroupRegister(
                        placeHlc.encode(),
                        SyncRecordMappers.encodeSavedPlaceFields(place.copy(uuid = targetUuid))
                    )
                )
            )
            seededHlcs += placeHlc
            seededCount += 1
            if (mergeSeededRecord(placeRecord, dirtyBuckets).changed) changedCount += 1
        }

        // 2b. Saved meals.
        for (meal in savedMealDao?.getAllSavedMeals().orEmpty()) {
            val mealHlc = seededHlc(meal.updatedAt, selfDeviceId)
            val mealRecord = SyncRecord(
                entityType = SyncEntityType.SAVED_MEAL.name,
                entityKey = meal.uuid,
                groups = mapOf(
                    SyncGroupNames.LIFECYCLE to SyncGroupRegister(
                        mealHlc.encode(),
                        SyncRecordMappers.encodeLifecycle(false)
                    ),
                    SyncGroupNames.FIELDS to SyncGroupRegister(
                        mealHlc.encode(),
                        SyncEntryRecordMappers.encodeSavedMealFields(meal)
                    )
                )
            )
            seededHlcs += mealHlc
            seededCount += 1
            if (mergeSeededRecord(mealRecord, dirtyBuckets).changed) changedCount += 1
        }

        // 3. Planned entries & planned items.
        val plannedItemUuidById = HashMap<Long, String>()
        for (planWithItems in plannedEntryDao.getAllPlannedEntries()) {
            val plan = planWithItems.plannedEntry
            for (planItem in planWithItems.items) {
                plannedItemUuidById[planItem.id] = planItem.uuid
            }
            val loggedEntryUuid = plan.loggedEntryId?.let { entryUuidById[it] }
            val planHlc = seededHlc(plan.updatedAt, selfDeviceId)
            val planRecord = SyncRecord(
                entityType = SyncEntityType.PLANNED_ENTRY.name,
                entityKey = plan.uuid,
                groups = mapOf(
                    SyncGroupNames.LIFECYCLE to SyncGroupRegister(
                        planHlc.encode(),
                        SyncRecordMappers.encodeLifecycle(false)
                    ),
                    SyncGroupNames.CONTENT to SyncGroupRegister(
                        planHlc.encode(),
                        SyncRecordMappers.encodePlannedEntryContent(plan, planWithItems.items)
                    ),
                    SyncGroupNames.STATUS to SyncGroupRegister(
                        planHlc.encode(),
                        SyncRecordMappers.encodePlannedEntryStatus(plan, loggedEntryUuid)
                    )
                )
            )
            seededHlcs += planHlc
            seededCount += 1
            if (mergeSeededRecord(planRecord, dirtyBuckets).changed) changedCount += 1
        }

        // 4. Goals.
        for (goal in goalDao.getAllGoals()) {
            val goalHlc = seededHlc(goal.updatedAt, selfDeviceId)
            val goalRecord = SyncRecord(
                entityType = SyncEntityType.GOAL.name,
                entityKey = goal.uuid,
                groups = mapOf(
                    SyncGroupNames.LIFECYCLE to SyncGroupRegister(
                        goalHlc.encode(),
                        SyncRecordMappers.encodeLifecycle(false)
                    ),
                    SyncGroupNames.DEFINITION to SyncGroupRegister(
                        goalHlc.encode(),
                        SyncRecordMappers.encodeGoalDefinition(goal)
                    ),
                    SyncGroupNames.STATE to SyncGroupRegister(
                        goalHlc.encode(),
                        SyncRecordMappers.encodeGoalState(goal)
                    )
                )
            )
            seededHlcs += goalHlc
            seededCount += 1
            if (mergeSeededRecord(goalRecord, dirtyBuckets).changed) changedCount += 1
        }

        // 5. Item plate overrides & phrase plate overrides.
        for (override in mealBalanceDao.getAllItemOverrides()) {
            val key = when {
                override.itemId != null -> itemUuidById[override.itemId]?.let(SyncOverrideKey::loggedItem)

                override.plannedItemId != null ->
                    plannedItemUuidById[override.plannedItemId]?.let(SyncOverrideKey::plannedItem)

                else -> null
            } ?: continue
            val ovHlc = seededHlc(override.updatedAt, selfDeviceId)
            val ovRecord = SyncRecord(
                entityType = SyncEntityType.ITEM_PLATE_OVERRIDE.name,
                entityKey = key.encode(),
                groups = mapOf(
                    SyncGroupNames.LIFECYCLE to SyncGroupRegister(
                        ovHlc.encode(),
                        SyncRecordMappers.encodeLifecycle(false)
                    ),
                    SyncGroupNames.FIELDS to SyncGroupRegister(
                        ovHlc.encode(),
                        SyncRecordMappers.encodeItemPlateOverrideFields(override)
                    )
                )
            )
            seededHlcs += ovHlc
            seededCount += 1
            if (mergeSeededRecord(ovRecord, dirtyBuckets).changed) changedCount += 1
        }

        for (phraseOverride in mealBalanceDao.getAllPhraseOverrides()) {
            val phraseHlc = seededHlc(phraseOverride.updatedAt, selfDeviceId)
            val phraseRecord = SyncRecord(
                entityType = SyncEntityType.PHRASE_PLATE_OVERRIDE.name,
                entityKey = phraseOverride.normalizedPhrase,
                groups = mapOf(
                    SyncGroupNames.LIFECYCLE to SyncGroupRegister(
                        phraseHlc.encode(),
                        SyncRecordMappers.encodeLifecycle(false)
                    ),
                    SyncGroupNames.FIELDS to SyncGroupRegister(
                        phraseHlc.encode(),
                        SyncRecordMappers.encodePhrasePlateOverrideFields(phraseOverride)
                    )
                )
            )
            seededHlcs += phraseHlc
            seededCount += 1
            if (mergeSeededRecord(phraseRecord, dirtyBuckets).changed) changedCount += 1
        }

        if (seededHlcs.isNotEmpty()) {
            hlcClock.advancePast(seededHlcs)
        }
        markBucketsDirty(dirtyBuckets)

        return SyncSeedResult(
            seededRecordCount = seededCount,
            changedRecordCount = changedCount,
            adoptedSavedPlaceCount = adoptedPlaces,
            enqueuedPhotoUploadCount = enqueuedUploads,
            dirtyBuckets = dirtyBuckets
        )
    }

    /**
     * Imports a `.morsel` archive batch while sync is enabled (Section 7.4 step 4): seeds and merges all imported
     * rows with historical HLCs, advances the local HLC clock, re-projects all affected keys (preserving any newer
     * edits or deletions already in the vault), and enqueues imported photos for upload.
     */
    suspend fun seedAndProjectImport(
        batch: SyncImportBatch,
        selfDeviceId: String,
        photoBlobIdResolver: suspend (fileName: String) -> String? = { null }
    ): SyncSeedResult {
        if (!isSyncEnabled()) return SyncSeedResult.EMPTY
        SyncCrypto.requireCanonicalUuid(selfDeviceId, "selfDeviceId")

        val existingPlacesByKey = loadVisibleSavedPlaceUuidsByPlaceKey().toMutableMap()
        val existingRemoteBlobIds = loadAliveItemPhotoBlobIds()
        val seededHlcs = ArrayList<Hlc>()
        val dirtyBuckets = LinkedHashSet<String>()
        val affectedKeys = LinkedHashSet<Pair<String, String>>()
        val importedPhotoFilesByUuid = HashMap<String, Pair<String, String>>() // photoUuid -> (blobId, fileName)
        var seededCount = 0
        var changedCount = 0
        var adoptedPlaces = 0
        var enqueuedUploads = 0

        for (importedEntry in batch.entries) {
            val entry = importedEntry.entry
            val entryHlc = seededHlc(entry.updatedAt, selfDeviceId)
            val entryRecord = SyncRecord(
                entityType = SyncEntityType.ENTRY.name,
                entityKey = entry.uuid,
                groups = mapOf(
                    SyncGroupNames.LIFECYCLE to SyncGroupRegister(
                        entryHlc.encode(),
                        SyncRecordMappers.encodeLifecycle(false)
                    ),
                    SyncGroupNames.HEADER to SyncGroupRegister(
                        entryHlc.encode(),
                        SyncRecordMappers.encodeEntryHeader(entry)
                    )
                )
            )
            seededHlcs += entryHlc
            seededCount += 1
            affectedKeys += entryRecord.entityType to entryRecord.entityKey
            if (mergeSeededRecord(entryRecord, dirtyBuckets).changed) changedCount += 1

            for (importedItem in importedEntry.items) {
                val item = importedItem.item
                val itemHlc = seededHlc(item.updatedAt, selfDeviceId)
                val itemRecord = SyncRecord(
                    entityType = SyncEntityType.ITEM.name,
                    entityKey = item.uuid,
                    groups = mapOf(
                        SyncGroupNames.LIFECYCLE to SyncGroupRegister(
                            itemHlc.encode(),
                            SyncRecordMappers.encodeLifecycle(false)
                        ),
                        SyncGroupNames.FIELDS to SyncGroupRegister(
                            itemHlc.encode(),
                            SyncRecordMappers.encodeItemFields(item, entryUuid = entry.uuid)
                        )
                    )
                )
                seededHlcs += itemHlc
                seededCount += 1
                affectedKeys += itemRecord.entityType to itemRecord.entityKey
                if (mergeSeededRecord(itemRecord, dirtyBuckets).changed) changedCount += 1

                for (photo in importedItem.photos) {
                    val resolvedBlobId = photo.blobId ?: photo.fileName?.let { photoBlobIdResolver(it) } ?: continue
                    val photoHlc = seededHlc(photo.createdAt, selfDeviceId)
                    val photoRecord = SyncRecord(
                        entityType = SyncEntityType.ITEM_PHOTO.name,
                        entityKey = photo.uuid,
                        groups = mapOf(
                            SyncGroupNames.LIFECYCLE to SyncGroupRegister(
                                photoHlc.encode(),
                                SyncRecordMappers.encodeLifecycle(false)
                            ),
                            SyncGroupNames.FIELDS to SyncGroupRegister(
                                photoHlc.encode(),
                                SyncRecordMappers.encodeItemPhotoFields(
                                    photo = photo.copy(blobId = resolvedBlobId),
                                    itemUuid = item.uuid,
                                    blobId = resolvedBlobId
                                )
                            )
                        )
                    )
                    seededHlcs += photoHlc
                    seededCount += 1
                    affectedKeys += photoRecord.entityType to photoRecord.entityKey
                    val photoMerge = mergeSeededRecord(photoRecord, dirtyBuckets)
                    if (photoMerge.changed) changedCount += 1

                    if (photo.fileName != null && SyncVisibility.isAlive(photoMerge.record)) {
                        importedPhotoFilesByUuid[photo.uuid] = resolvedBlobId to photo.fileName
                        if (
                            resolvedBlobId !in existingRemoteBlobIds &&
                            enqueuePhotoUpload(blobId = resolvedBlobId, photoUuid = photo.uuid)
                        ) {
                            enqueuedUploads += 1
                        }
                    }
                }
            }
        }

        for (place in batch.savedPlaces) {
            val placeKey = place.toPlaceKey()
            val adoptedUuid = existingPlacesByKey[placeKey]
            val targetUuid = if (adoptedUuid != null && adoptedUuid != place.uuid) {
                adoptedPlaces += 1
                adoptedUuid
            } else {
                place.uuid
            }
            val placeHlc = seededHlc(place.updatedAt, selfDeviceId)
            val placeRecord = SyncRecord(
                entityType = SyncEntityType.SAVED_PLACE.name,
                entityKey = targetUuid,
                groups = mapOf(
                    SyncGroupNames.LIFECYCLE to SyncGroupRegister(
                        placeHlc.encode(),
                        SyncRecordMappers.encodeLifecycle(false)
                    ),
                    SyncGroupNames.FIELDS to SyncGroupRegister(
                        placeHlc.encode(),
                        SyncRecordMappers.encodeSavedPlaceFields(place.copy(uuid = targetUuid))
                    )
                )
            )
            seededHlcs += placeHlc
            seededCount += 1
            affectedKeys += placeRecord.entityType to placeRecord.entityKey
            val placeMerge = mergeSeededRecord(placeRecord, dirtyBuckets)
            if (placeMerge.changed) changedCount += 1
            if (SyncVisibility.isAlive(placeMerge.record)) {
                existingPlacesByKey.putIfAbsent(placeKey, targetUuid)
            }
        }

        for (importedPlan in batch.plannedEntries) {
            val plan = importedPlan.plan
            val planHlc = seededHlc(plan.updatedAt, selfDeviceId)
            val planRecord = SyncRecord(
                entityType = SyncEntityType.PLANNED_ENTRY.name,
                entityKey = plan.uuid,
                groups = mapOf(
                    SyncGroupNames.LIFECYCLE to SyncGroupRegister(
                        planHlc.encode(),
                        SyncRecordMappers.encodeLifecycle(false)
                    ),
                    SyncGroupNames.CONTENT to SyncGroupRegister(
                        planHlc.encode(),
                        SyncRecordMappers.encodePlannedEntryContent(plan, importedPlan.items)
                    ),
                    SyncGroupNames.STATUS to SyncGroupRegister(
                        planHlc.encode(),
                        SyncRecordMappers.encodePlannedEntryStatus(plan, importedPlan.loggedEntryUuid)
                    )
                )
            )
            seededHlcs += planHlc
            seededCount += 1
            affectedKeys += planRecord.entityType to planRecord.entityKey
            if (mergeSeededRecord(planRecord, dirtyBuckets).changed) changedCount += 1
        }

        for (goal in batch.goals) {
            val goalHlc = seededHlc(goal.updatedAt, selfDeviceId)
            val goalRecord = SyncRecord(
                entityType = SyncEntityType.GOAL.name,
                entityKey = goal.uuid,
                groups = mapOf(
                    SyncGroupNames.LIFECYCLE to SyncGroupRegister(
                        goalHlc.encode(),
                        SyncRecordMappers.encodeLifecycle(false)
                    ),
                    SyncGroupNames.DEFINITION to SyncGroupRegister(
                        goalHlc.encode(),
                        SyncRecordMappers.encodeGoalDefinition(goal)
                    ),
                    SyncGroupNames.STATE to SyncGroupRegister(
                        goalHlc.encode(),
                        SyncRecordMappers.encodeGoalState(goal)
                    )
                )
            )
            seededHlcs += goalHlc
            seededCount += 1
            affectedKeys += goalRecord.entityType to goalRecord.entityKey
            if (mergeSeededRecord(goalRecord, dirtyBuckets).changed) changedCount += 1
        }

        for (importedOv in batch.itemPlateOverrides) {
            val ovHlc = seededHlc(importedOv.override.updatedAt, selfDeviceId)
            val ovRecord = SyncRecord(
                entityType = SyncEntityType.ITEM_PLATE_OVERRIDE.name,
                entityKey = importedOv.key.encode(),
                groups = mapOf(
                    SyncGroupNames.LIFECYCLE to SyncGroupRegister(
                        ovHlc.encode(),
                        SyncRecordMappers.encodeLifecycle(false)
                    ),
                    SyncGroupNames.FIELDS to SyncGroupRegister(
                        ovHlc.encode(),
                        SyncRecordMappers.encodeItemPlateOverrideFields(importedOv.override)
                    )
                )
            )
            seededHlcs += ovHlc
            seededCount += 1
            affectedKeys += ovRecord.entityType to ovRecord.entityKey
            if (mergeSeededRecord(ovRecord, dirtyBuckets).changed) changedCount += 1
        }

        for (phraseOverride in batch.phrasePlateOverrides) {
            val phraseHlc = seededHlc(phraseOverride.updatedAt, selfDeviceId)
            val phraseRecord = SyncRecord(
                entityType = SyncEntityType.PHRASE_PLATE_OVERRIDE.name,
                entityKey = phraseOverride.normalizedPhrase,
                groups = mapOf(
                    SyncGroupNames.LIFECYCLE to SyncGroupRegister(
                        phraseHlc.encode(),
                        SyncRecordMappers.encodeLifecycle(false)
                    ),
                    SyncGroupNames.FIELDS to SyncGroupRegister(
                        phraseHlc.encode(),
                        SyncRecordMappers.encodePhrasePlateOverrideFields(phraseOverride)
                    )
                )
            )
            seededHlcs += phraseHlc
            seededCount += 1
            affectedKeys += phraseRecord.entityType to phraseRecord.entityKey
            if (mergeSeededRecord(phraseRecord, dirtyBuckets).changed) changedCount += 1
        }

        if (seededHlcs.isNotEmpty()) {
            hlcClock.advancePast(seededHlcs)
        }
        markBucketsDirty(dirtyBuckets)

        // Re-project affected keys in dependency order (independent + entries/items/photos -> plans -> overrides).
        val orderedKeys = affectedKeys.sortedBy { (type, _) -> projectionOrder(type) }
        projector.projectKeys(orderedKeys)

        // Attach local imported photo filenames to any newly projected photo rows whose blobId matches.
        for ((photoUuid, blobAndFile) in importedPhotoFilesByUuid) {
            val (blobId, fileName) = blobAndFile
            val projected = entryDao.getPhotoByUuid(photoUuid) ?: continue
            if (projected.fileName == null && projected.blobId == blobId) {
                entryDao.updatePhoto(projected.copy(fileName = fileName))
            }
        }

        return SyncSeedResult(
            seededRecordCount = seededCount,
            changedRecordCount = changedCount,
            adoptedSavedPlaceCount = adoptedPlaces,
            enqueuedPhotoUploadCount = enqueuedUploads,
            dirtyBuckets = dirtyBuckets
        )
    }

    private data class MergeOutcome(val record: SyncRecord, val changed: Boolean)

    private suspend fun mergeSeededRecord(seeded: SyncRecord, dirtyBuckets: MutableSet<String>): MergeOutcome {
        val existing = syncRecordDao.getRecord(seeded.entityType, seeded.entityKey)?.toDomain()
        val (merged, changed) = SyncRecordMerger.mergeInto(existing, seeded)
        if (changed) {
            syncRecordDao.upsertRecord(merged.toEntity())
            dirtyBuckets += merged.bucket
        }
        return MergeOutcome(record = merged, changed = changed)
    }

    private suspend fun markBucketsDirty(buckets: Set<String>) {
        for (bucket in buckets) {
            val existing = syncBucketStateDao.getBucket(bucket)
            syncBucketStateDao.upsertBucket(
                existing?.copy(dirty = true, contentHash = null) ?: SyncBucketStateEntity(bucket = bucket, dirty = true)
            )
        }
    }

    private suspend fun enqueuePhotoUpload(blobId: String, photoUuid: String): Boolean {
        if (syncBlobQueueDao.getByBlobId(blobId) != null) return false
        syncBlobQueueDao.insertIfAbsent(
            SyncBlobQueueEntity(
                blobId = blobId,
                photoUuid = photoUuid,
                direction = SyncBlobDirections.UPLOAD,
                state = SyncBlobStates.PENDING
            )
        )
        return true
    }

    private suspend fun loadVisibleSavedPlaceUuidsByPlaceKey(): Map<PlaceKey, String> {
        val byKey = LinkedHashMap<PlaceKey, String>()
        val records = syncRecordDao
            .getRecordsByType(SyncEntityType.SAVED_PLACE.name)
            .map { it.toDomain() }
            .sortedBy { it.entityKey }
        for (record in records) {
            if (!SyncVisibility.isAlive(record)) continue
            val fields = record.groups[SyncGroupNames.FIELDS]?.value ?: continue
            val payload = (SyncRecordMappers.decodeSavedPlaceFields(fields) as? SyncDecodeResult.Ok)?.value
                ?: continue
            val key = PlaceKey.of(
                label = payload.label,
                latitude = payload.latitudeE7?.let(SyncCoordinates::fromE7),
                longitude = payload.longitudeE7?.let(SyncCoordinates::fromE7),
                osmType = payload.osmType,
                osmId = payload.osmId
            )
            byKey.putIfAbsent(key, record.entityKey)
        }
        return byKey
    }

    private suspend fun loadAliveItemPhotoBlobIds(): Set<String> {
        val blobIds = HashSet<String>()
        for (entity in syncRecordDao.getRecordsByType(SyncEntityType.ITEM_PHOTO.name)) {
            val record = entity.toDomain()
            if (!SyncVisibility.isAlive(record)) continue
            val fields: JsonObject = record.groups[SyncGroupNames.FIELDS]?.value ?: continue
            val decoded = (SyncRecordMappers.decodeItemPhotoFields(fields) as? SyncDecodeResult.Ok)?.value ?: continue
            blobIds += decoded.blobId
        }
        return blobIds
    }

    private fun seededHlc(rawTimestampMs: Long, selfDeviceId: String): Hlc {
        val clampedWallMs = rawTimestampMs.coerceIn(0L, Hlc.MAX_WALL_MS - 1L)
        return Hlc(wallMs = clampedWallMs, counter = 0L, deviceId = selfDeviceId)
    }

    private fun SavedPlaceEntity.toPlaceKey(): PlaceKey = PlaceKey.of(
        label = label,
        latitude = latitude,
        longitude = longitude,
        osmType = osmType?.let { name -> OsmElementType.entries.firstOrNull { it.name == name } },
        osmId = osmId
    )

    private fun projectionOrder(entityType: String): Int = when (SyncEntityType.fromWireName(entityType)) {
        SyncEntityType.SAVED_PLACE,
        SyncEntityType.SAVED_MEAL,
        SyncEntityType.GOAL,
        SyncEntityType.PHRASE_PLATE_OVERRIDE -> 0

        SyncEntityType.ENTRY -> 1

        SyncEntityType.ITEM -> 2

        SyncEntityType.ITEM_PHOTO -> 3

        SyncEntityType.PLANNED_ENTRY -> 4

        SyncEntityType.ITEM_PLATE_OVERRIDE -> 5

        null -> 6
    }
}
