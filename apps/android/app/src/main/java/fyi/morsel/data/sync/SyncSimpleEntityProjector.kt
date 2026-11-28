package fyi.morsel.data.sync

import fyi.morsel.data.db.EntryDao
import fyi.morsel.data.db.GoalDao
import fyi.morsel.data.db.MealBalanceDao
import fyi.morsel.data.db.PlannedEntryDao
import fyi.morsel.data.db.SavedMealDao
import fyi.morsel.data.db.SavedPlaceDao

internal class SyncSimpleEntityProjector(
    private val entryDao: EntryDao,
    private val plannedEntryDao: PlannedEntryDao,
    private val savedPlaceDao: SavedPlaceDao,
    private val goalDao: GoalDao,
    private val mealBalanceDao: MealBalanceDao,
    private val savedMealDao: SavedMealDao? = null
) {
    suspend fun projectSavedPlace(uuid: String, record: SyncRecord?): SyncProjectionResult {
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

    suspend fun projectSavedMeal(uuid: String, record: SyncRecord?): SyncProjectionResult {
        val dao = savedMealDao ?: return SyncProjectionResult()
        if (record == null || !SyncVisibility.isAlive(record)) {
            return SyncProjectionResult(deletedCount = dao.deleteSavedMealByUuid(uuid))
        }
        val fieldsReg = record.groups[SyncGroupNames.FIELDS]
            ?: return SyncProjectionResult(deletedCount = dao.deleteSavedMealByUuid(uuid))
        return when (val decoded = SyncEntryRecordMappers.decodeSavedMealFields(fieldsReg.value)) {
            is SyncDecodeResult.Unsupported -> SyncProjectionResult(
                deletedCount = dao.deleteSavedMealByUuid(uuid),
                hasUnsupportedRecords = true
            )

            is SyncDecodeResult.Ok -> {
                val payload = decoded.value
                val updatedAt = SyncVisibility.updatedAtMs(record)
                val existingByUuid = dao.getSavedMealByUuid(uuid)
                val existingByKey = dao.getSavedMealByNormalizedKey(payload.normalizedKey)

                if (existingByKey != null && existingByKey.uuid != uuid) {
                    val mergedFavorite = payload.isFavorite || existingByKey.isFavorite
                    val incomingWins = updatedAt > existingByKey.updatedAt ||
                        (updatedAt == existingByKey.updatedAt && uuid > existingByKey.uuid)
                    if (incomingWins) {
                        if (existingByUuid != null) {
                            dao.deleteSavedMealById(existingByUuid.id)
                        }
                        dao.updateSavedMeal(
                            payload.toEntity(
                                uuid = uuid,
                                updatedAt = updatedAt,
                                id = existingByKey.id,
                                isFavoriteOverride = mergedFavorite
                            )
                        )
                    } else {
                        if (existingByUuid != null) {
                            dao.deleteSavedMealById(existingByUuid.id)
                        }
                        if (existingByKey.isFavorite != mergedFavorite) {
                            dao.updateSavedMeal(existingByKey.copy(isFavorite = mergedFavorite))
                        }
                    }
                    return SyncProjectionResult(projectedCount = 1)
                }

                if (existingByUuid != null) {
                    dao.updateSavedMeal(payload.toEntity(uuid = uuid, updatedAt = updatedAt, id = existingByUuid.id))
                } else {
                    dao.insertSavedMeal(payload.toEntity(uuid = uuid, updatedAt = updatedAt))
                }
                SyncProjectionResult(projectedCount = 1)
            }
        }
    }

    suspend fun projectGoal(uuid: String, record: SyncRecord?): SyncProjectionResult {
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

    suspend fun projectPhrasePlateOverride(normalizedPhrase: String, record: SyncRecord?): SyncProjectionResult {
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

    suspend fun projectItemPlateOverride(entityKey: String, record: SyncRecord?): SyncProjectionResult {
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
}
