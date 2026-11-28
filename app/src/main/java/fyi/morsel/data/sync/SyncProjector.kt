package fyi.morsel.data.sync

import fyi.morsel.data.db.GoalDao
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

data class SyncProjectionResult(
    val projectedCount: Int = 0,
    val deletedCount: Int = 0,
    val hasUnsupportedRecords: Boolean = false
) {
    operator fun plus(other: SyncProjectionResult): SyncProjectionResult = SyncProjectionResult(
        projectedCount = projectedCount + other.projectedCount,
        deletedCount = deletedCount + other.deletedCount,
        hasUnsupportedRecords = hasUnsupportedRecords || other.hasUnsupportedRecords
    )
}

/**
 * Deterministically projects `sync_records` into Morsel's Room tables (specs/device-sync.md Section 5.5).
 *
 * Projection is a pure function of `sync_records`: it NEVER captures back into `sync_records` (no echo) and
 * NEVER emits `signal_events`. Callers MUST run projection inside a Room transaction.
 */
class SyncProjector(
    private val syncRecordDao: SyncRecordDao,
    private val savedPlaceDao: SavedPlaceDao,
    private val goalDao: GoalDao,
    private val mealBalanceDao: MealBalanceDao
) {
    /** Projects a single `(entityType, entityKey)` from `sync_records` into its target Room table. */
    suspend fun projectKey(entityType: String, entityKey: String): SyncProjectionResult {
        val record = syncRecordDao.getRecord(entityType, entityKey)?.toDomain()
        return when (SyncEntityType.fromWireName(entityType)) {
            SyncEntityType.SAVED_PLACE -> projectSavedPlace(entityKey, record)

            SyncEntityType.GOAL -> projectGoal(entityKey, record)

            SyncEntityType.PHRASE_PLATE_OVERRIDE -> projectPhrasePlateOverride(entityKey, record)

            null -> SyncProjectionResult(hasUnsupportedRecords = record != null)

            SyncEntityType.ENTRY,
            SyncEntityType.ITEM,
            SyncEntityType.ITEM_PHOTO,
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
        savedPlaceDao.deleteAllSavedPlaces()
        goalDao.deleteAllGoals()
        mealBalanceDao.deleteAllPhraseOverrides()

        val allRecords = syncRecordDao.getAllRecords()
            .map { it.toDomain() }
            .sortedWith(SyncBuckets::compareRecordOrder)

        var total = SyncProjectionResult()
        for (record in allRecords) {
            total += when (record.knownEntityType) {
                SyncEntityType.SAVED_PLACE -> projectSavedPlace(record.entityKey, record)

                SyncEntityType.GOAL -> projectGoal(record.entityKey, record)

                SyncEntityType.PHRASE_PLATE_OVERRIDE -> projectPhrasePlateOverride(record.entityKey, record)

                null -> SyncProjectionResult(hasUnsupportedRecords = true)

                SyncEntityType.ENTRY,
                SyncEntityType.ITEM,
                SyncEntityType.ITEM_PHOTO,
                SyncEntityType.PLANNED_ENTRY,
                SyncEntityType.ITEM_PLATE_OVERRIDE -> SyncProjectionResult()
            }
        }
        return total
    }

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
