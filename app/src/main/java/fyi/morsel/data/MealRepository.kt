package fyi.morsel.data

import androidx.room.withTransaction
import fyi.morsel.data.db.MealDao
import fyi.morsel.data.db.MealDraftEntity
import fyi.morsel.data.db.MealEntity
import fyi.morsel.data.db.MealPhotoEntity
import fyi.morsel.data.db.MealWithPhotos
import fyi.morsel.data.db.MorselDatabase
import java.time.Clock
import java.time.Duration
import java.time.Instant
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

interface TransactionRunner {
    suspend fun <T> runInTransaction(block: suspend () -> T): T
}

class RoomTransactionRunner(private val database: MorselDatabase) : TransactionRunner {
    override suspend fun <T> runInTransaction(block: suspend () -> T): T = database.withTransaction(block)
}

class MealRepository(
    private val mealDao: MealDao,
    private val transactionRunner: TransactionRunner,
    private val clock: Clock = Clock.systemUTC(),
    private val externalScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
) {
    fun observeMeals(): Flow<List<Meal>> = mealDao.observeMealsWithPhotos().map { meals -> meals.map { it.toDomain() } }

    fun observeMeal(mealId: Long): Flow<Meal?> = mealDao.observeMealWithPhotos(mealId).map { it?.toDomain() }

    suspend fun getMeal(mealId: Long): Meal? = mealDao.getMealWithPhotos(mealId)?.toDomain()

    /** Creates a meal; [discardDraftId] is deleted in the same transaction so a saved draft can't linger. */
    suspend fun createMeal(
        description: String,
        eatenAt: Instant? = null,
        photoFileNames: List<String> = emptyList(),
        discardDraftId: String? = null
    ): Long {
        val trimmedDescription = validateDescription(description)
        val validatedPhotos = validatePhotoFileNames(photoFileNames)
        val now = clock.instant()
        val nowMillis = now.toEpochMilli()
        val eatenAtMillis = (eatenAt ?: now).toEpochMilli()

        return transactionRunner.runInTransaction {
            val mealId = mealDao.insertMeal(
                MealEntity(
                    description = trimmedDescription,
                    eatenAt = eatenAtMillis,
                    createdAt = nowMillis,
                    updatedAt = nowMillis
                )
            )
            if (validatedPhotos.isNotEmpty()) {
                mealDao.insertPhotos(
                    validatedPhotos.mapIndexed { index, fileName ->
                        MealPhotoEntity(
                            mealId = mealId,
                            fileName = fileName,
                            position = index,
                            createdAt = nowMillis
                        )
                    }
                )
            }
            discardDraftId?.let { mealDao.deleteDraft(it) }
            mealId
        }
    }

    suspend fun updateMeal(
        mealId: Long,
        description: String,
        eatenAt: Instant,
        photoFileNames: List<String>,
        discardDraftId: String? = null
    ): UpdateMealResult {
        val trimmedDescription = validateDescription(description)
        val validatedPhotos = validatePhotoFileNames(photoFileNames)
        val nowMillis = clock.instant().toEpochMilli()

        return transactionRunner.runInTransaction {
            val existing = mealDao.getMealWithPhotos(mealId)
                ?: throw NoSuchElementException("Meal $mealId not found")

            val existingCreatedAtByFileName = existing.photos.associate { it.fileName to it.createdAt }
            val nextFileNameSet = validatedPhotos.toSet()
            val removedFileNames = existing.photos
                .sortedBy { it.position }
                .map { it.fileName }
                .filter { it !in nextFileNameSet }

            mealDao.updateMeal(
                existing.meal.copy(
                    description = trimmedDescription,
                    eatenAt = eatenAt.toEpochMilli(),
                    updatedAt = nowMillis
                )
            )

            // Most edits only change text or time; leave photo rows alone unless the ordered list changed.
            val existingOrder = existing.photos.sortedBy { it.position }.map { it.fileName }
            if (existingOrder != validatedPhotos) {
                mealDao.deletePhotosForMeal(mealId)
                if (validatedPhotos.isNotEmpty()) {
                    mealDao.insertPhotos(
                        validatedPhotos.mapIndexed { index, fileName ->
                            MealPhotoEntity(
                                mealId = mealId,
                                fileName = fileName,
                                position = index,
                                createdAt = existingCreatedAtByFileName[fileName] ?: nowMillis
                            )
                        }
                    )
                }
            }

            discardDraftId?.let { mealDao.deleteDraft(it) }
            UpdateMealResult(removedPhotoFileNames = removedFileNames)
        }
    }

    suspend fun removePhoto(mealId: Long, fileName: String): Boolean {
        val nowMillis = clock.instant().toEpochMilli()

        return transactionRunner.runInTransaction {
            val existing = mealDao.getMealWithPhotos(mealId)
                ?: throw NoSuchElementException("Meal $mealId not found")
            val orderedPhotos = existing.photos.sortedBy { it.position }
            val remainingPhotos = orderedPhotos.filterNot { it.fileName == fileName }
            if (remainingPhotos.size == orderedPhotos.size) {
                return@runInTransaction false
            }

            mealDao.updateMeal(existing.meal.copy(updatedAt = nowMillis))
            mealDao.deletePhotosForMeal(mealId)
            if (remainingPhotos.isNotEmpty()) {
                mealDao.insertPhotos(
                    remainingPhotos.mapIndexed { index, photo ->
                        MealPhotoEntity(
                            mealId = mealId,
                            fileName = photo.fileName,
                            position = index,
                            createdAt = photo.createdAt
                        )
                    }
                )
            }
            true
        }
    }

    suspend fun deleteMeal(mealId: Long, discardDraftId: String? = null): Meal? = transactionRunner.runInTransaction {
        discardDraftId?.let { mealDao.deleteDraft(it) }
        val existing = mealDao.getMealWithPhotos(mealId) ?: return@runInTransaction null
        mealDao.deleteMealById(mealId)
        existing.toDomain()
    }

    suspend fun restoreMeal(meal: Meal): Long {
        val trimmedDescription = validateDescription(meal.description)
        val sortedPhotos = meal.photos.sortedBy { it.position }
        validatePhotoFileNames(sortedPhotos.map { it.fileName })

        return transactionRunner.runInTransaction {
            val mealId = mealDao.insertMeal(
                MealEntity(
                    id = meal.id,
                    description = trimmedDescription,
                    eatenAt = meal.eatenAt.toEpochMilli(),
                    createdAt = meal.createdAt.toEpochMilli(),
                    updatedAt = meal.updatedAt.toEpochMilli()
                )
            )
            if (sortedPhotos.isNotEmpty()) {
                mealDao.insertPhotos(
                    sortedPhotos.mapIndexed { index, photo ->
                        MealPhotoEntity(
                            mealId = mealId,
                            fileName = photo.fileName,
                            position = index,
                            createdAt = photo.createdAt.toEpochMilli()
                        )
                    }
                )
            }
            mealId
        }
    }

    suspend fun getAllReferencedPhotoFileNames(): Set<String> = mealDao.getAllPhotoFileNames().toSet()

    suspend fun getDraft(draftId: String): MealDraft? = mealDao.getDraft(draftId)?.let { draft ->
        MealDraft(
            id = draft.id,
            mealId = draft.mealId,
            description = draft.description,
            eatenAt = Instant.ofEpochMilli(draft.eatenAt),
            initialEatenAt = Instant.ofEpochMilli(draft.initialEatenAt)
        )
    }

    suspend fun saveDraft(draft: MealDraft) {
        mealDao.upsertDraft(
            MealDraftEntity(
                id = draft.id,
                mealId = draft.mealId,
                description = draft.description,
                eatenAt = draft.eatenAt.toEpochMilli(),
                initialEatenAt = draft.initialEatenAt.toEpochMilli(),
                updatedAt = clock.millis()
            )
        )
    }

    /**
     * Deletes a draft on [externalScope] so it completes even when the caller's scope (e.g. a cleared
     * `viewModelScope`) is cancelled. [pendingWrites] is cancelled and joined first so an in-flight save
     * can't recreate the draft afterwards.
     */
    fun discardDraft(draftId: String, pendingWrites: Job? = null): Job = externalScope.launch {
        pendingWrites?.cancelAndJoin()
        mealDao.deleteDraft(draftId)
    }

    /** Deletes drafts untouched for [minAge]; recent ones may belong to an editor restored after process death. */
    suspend fun sweepAbandonedDrafts(minAge: Duration = ABANDONED_DRAFT_MIN_AGE): Int =
        mealDao.deleteDraftsUpdatedBefore(clock.millis() - minAge.toMillis())

    private fun validateDescription(description: String): String {
        val trimmed = description.trim()
        require(trimmed.isNotEmpty()) { "Meal description must not be blank" }
        return trimmed
    }

    private fun validatePhotoFileNames(photoFileNames: List<String>): List<String> {
        require(photoFileNames.size <= MAX_PHOTOS_PER_MEAL) {
            "A meal can have at most $MAX_PHOTOS_PER_MEAL photos (got ${photoFileNames.size})"
        }
        val seen = HashSet<String>(photoFileNames.size)
        for (fileName in photoFileNames) {
            require(fileName.isNotBlank()) { "Photo file name must not be blank" }
            require(seen.add(fileName)) { "Duplicate photo file name: $fileName" }
        }
        return photoFileNames
    }

    private fun MealWithPhotos.toDomain(): Meal = Meal(
        id = meal.id,
        description = meal.description,
        eatenAt = Instant.ofEpochMilli(meal.eatenAt),
        createdAt = Instant.ofEpochMilli(meal.createdAt),
        updatedAt = Instant.ofEpochMilli(meal.updatedAt),
        photos = photos
            .sortedBy { it.position }
            .map { photo ->
                MealPhoto(
                    id = photo.id,
                    mealId = photo.mealId,
                    fileName = photo.fileName,
                    position = photo.position,
                    createdAt = Instant.ofEpochMilli(photo.createdAt)
                )
            }
    )

    companion object {
        const val MAX_PHOTOS_PER_MEAL = 5
        val ABANDONED_DRAFT_MIN_AGE: Duration = Duration.ofHours(24)
    }
}
