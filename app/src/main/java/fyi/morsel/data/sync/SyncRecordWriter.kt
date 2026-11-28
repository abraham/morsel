package fyi.morsel.data.sync

import fyi.morsel.data.db.GoalEntity
import fyi.morsel.data.db.ItemPlateOverrideEntity
import fyi.morsel.data.db.PhrasePlateOverrideEntity
import fyi.morsel.data.db.SavedPlaceEntity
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
    private val onLocalMutation: () -> Unit = {}
) {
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
            existing?.copy(dirty = true) ?: SyncBucketStateEntity(bucket = bucket, dirty = true)
        )
    }
}
