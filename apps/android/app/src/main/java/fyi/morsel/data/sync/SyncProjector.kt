package fyi.morsel.data.sync

import fyi.morsel.data.db.EntryDao
import fyi.morsel.data.db.GoalDao
import fyi.morsel.data.db.MealBalanceDao
import fyi.morsel.data.db.PlannedEntryDao
import fyi.morsel.data.db.SavedMealDao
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
    private val mealBalanceDao: MealBalanceDao,
    private val savedMealDao: SavedMealDao? = null
) {
    private val simpleEntityProjector = SyncSimpleEntityProjector(
        entryDao = entryDao,
        plannedEntryDao = plannedEntryDao,
        savedPlaceDao = savedPlaceDao,
        goalDao = goalDao,
        mealBalanceDao = mealBalanceDao,
        savedMealDao = savedMealDao
    )

    private val plannedEntryProjector = SyncPlannedEntryProjector(
        syncRecordDao = syncRecordDao,
        entryDao = entryDao,
        plannedEntryDao = plannedEntryDao,
        mealBalanceDao = mealBalanceDao,
        projectItemPlateOverride = simpleEntityProjector::projectItemPlateOverride
    )

    private val entryProjector = SyncEntryProjector(
        syncRecordDao = syncRecordDao,
        entryDao = entryDao,
        mealBalanceDao = mealBalanceDao,
        projectItemPlateOverride = simpleEntityProjector::projectItemPlateOverride,
        reprojectDependentPlansForEntries = plannedEntryProjector::reprojectDependentPlansForEntries
    )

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
            SyncEntityType.ENTRY -> entryProjector.projectEntryKey(entityKey, record, previousGroupKey)

            SyncEntityType.ITEM -> entryProjector.projectItemKey(entityKey, record)

            SyncEntityType.ITEM_PHOTO -> entryProjector.projectItemPhotoKey(entityKey, record)

            SyncEntityType.PLANNED_ENTRY ->
                plannedEntryProjector.projectPlannedEntryKey(entityKey, record, previousGroupKey)

            SyncEntityType.SAVED_PLACE -> simpleEntityProjector.projectSavedPlace(entityKey, record)

            SyncEntityType.SAVED_MEAL -> simpleEntityProjector.projectSavedMeal(entityKey, record)

            SyncEntityType.GOAL -> simpleEntityProjector.projectGoal(entityKey, record)

            SyncEntityType.ITEM_PLATE_OVERRIDE -> simpleEntityProjector.projectItemPlateOverride(entityKey, record)

            SyncEntityType.PHRASE_PLATE_OVERRIDE ->
                simpleEntityProjector.projectPhrasePlateOverride(entityKey, record)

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
        val preservedPhotoFiles = entryProjector.snapshotAllPhotoFiles()

        mealBalanceDao.deleteAllItemOverrides()
        plannedEntryDao.deleteAllPlannedEntries()
        entryDao.deleteAllEntries()
        savedPlaceDao.deleteAllSavedPlaces()
        savedMealDao?.deleteAllSavedMeals()
        goalDao.deleteAllGoals()
        mealBalanceDao.deleteAllPhraseOverrides()

        val allRecords = syncRecordDao.getAllRecords()
            .map { it.toDomain() }
            .sortedWith(SyncBuckets::compareRecordOrder)

        var total = SyncProjectionResult()

        // 1. Independent entities + track unknown entity types.
        for (record in allRecords) {
            total += when (record.knownEntityType) {
                SyncEntityType.SAVED_PLACE -> simpleEntityProjector.projectSavedPlace(record.entityKey, record)

                SyncEntityType.SAVED_MEAL -> simpleEntityProjector.projectSavedMeal(record.entityKey, record)

                SyncEntityType.GOAL -> simpleEntityProjector.projectGoal(record.entityKey, record)

                SyncEntityType.PHRASE_PLATE_OVERRIDE ->
                    simpleEntityProjector.projectPhrasePlateOverride(record.entityKey, record)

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
                    total += entryProjector.projectEntryGroup(
                        groupKey = groupKey,
                        preservedPhotoFiles = preservedPhotoFiles,
                        projectDependents = false
                    )
                }
            } else {
                total += entryProjector.projectSlotlessEntry(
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
                    total += plannedEntryProjector.projectPlannedEntryGroup(
                        groupKey = groupKey,
                        projectDependents = false
                    )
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
            total += simpleEntityProjector.projectItemPlateOverride(record.entityKey, record)
        }

        val survivingFileNames = entryDao.getAllPhotoFileNames().toSet()
        val orphanedFileNames = preservedPhotoFiles.values.mapTo(HashSet()) { it.fileName } - survivingFileNames
        return total.copy(removedPhotoFileNames = total.removedPhotoFileNames + orphanedFileNames)
    }
}
