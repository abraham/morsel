package fyi.morsel.data

import fyi.morsel.data.db.MealDao
import fyi.morsel.data.db.MealDraftEntity
import fyi.morsel.data.db.MealEntity
import fyi.morsel.data.db.MealPhotoEntity
import fyi.morsel.data.db.MealWithPhotos
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map

class MutableClock(private var current: Instant, private val zone: ZoneId = ZoneOffset.UTC) : Clock() {
    fun advance(duration: Duration) {
        current = current.plus(duration)
    }

    override fun getZone(): ZoneId = zone
    override fun withZone(zone: ZoneId): Clock = MutableClock(current, zone)
    override fun instant(): Instant = current
}

class RecordingTransactionRunner : TransactionRunner {
    var transactionCount: Int = 0
        private set

    override suspend fun <T> runInTransaction(block: suspend () -> T): T {
        transactionCount += 1
        return block()
    }
}

class FakeMealDao : MealDao {
    private var nextMealId = 1L
    private var nextPhotoId = 1L
    private val meals = LinkedHashMap<Long, MealEntity>()
    private val photos = ArrayList<MealPhotoEntity>()
    val drafts = LinkedHashMap<String, MealDraftEntity>()
    private val state = MutableStateFlow(0)

    override fun observeMealsWithPhotos(): Flow<List<MealWithPhotos>> = state.map { snapshotAll() }

    override fun observeMealWithPhotos(mealId: Long): Flow<MealWithPhotos?> = state.map { snapshotOne(mealId) }

    override suspend fun getMealWithPhotos(mealId: Long): MealWithPhotos? = snapshotOne(mealId)

    override suspend fun insertMeal(meal: MealEntity): Long {
        val assignedId = if (meal.id > 0) meal.id else nextMealId++
        if (assignedId >= nextMealId) nextMealId = assignedId + 1
        check(!meals.containsKey(assignedId)) { "Duplicate meal id: $assignedId" }
        meals[assignedId] = meal.copy(id = assignedId)
        notifyChanged()
        return assignedId
    }

    override suspend fun updateMeal(meal: MealEntity): Int {
        if (!meals.containsKey(meal.id)) return 0
        meals[meal.id] = meal
        notifyChanged()
        return 1
    }

    override suspend fun deleteMealById(mealId: Long): Int {
        val removed = meals.remove(mealId) ?: return 0
        photos.removeAll { it.mealId == removed.id }
        notifyChanged()
        return 1
    }

    override suspend fun insertPhotos(photos: List<MealPhotoEntity>) {
        for (photo in photos) {
            check(meals.containsKey(photo.mealId)) { "Missing parent meal: ${photo.mealId}" }
            check(this.photos.none { it.fileName == photo.fileName }) {
                "UNIQUE constraint failed: meal_photos.file_name"
            }
            check(this.photos.none { it.mealId == photo.mealId && it.position == photo.position }) {
                "UNIQUE constraint failed: meal_photos.meal_id, meal_photos.position"
            }
            val assignedId = if (photo.id > 0) photo.id else nextPhotoId++
            if (assignedId >= nextPhotoId) nextPhotoId = assignedId + 1
            this.photos.add(photo.copy(id = assignedId))
        }
        notifyChanged()
    }

    override suspend fun deletePhotosForMeal(mealId: Long) {
        photos.removeAll { it.mealId == mealId }
        notifyChanged()
    }

    override suspend fun getAllPhotoFileNames(): List<String> = photos.map { it.fileName }

    override suspend fun upsertDraft(draft: MealDraftEntity) {
        drafts[draft.id] = draft
    }

    override suspend fun getDraft(draftId: String): MealDraftEntity? = drafts[draftId]

    override suspend fun deleteDraft(draftId: String) {
        drafts.remove(draftId)
    }

    override suspend fun deleteDraftsUpdatedBefore(cutoffMillis: Long): Int {
        val stale = drafts.values.filter { it.updatedAt <= cutoffMillis }.map { it.id }
        stale.forEach(drafts::remove)
        return stale.size
    }

    private fun snapshotAll(): List<MealWithPhotos> = meals.values
        .sortedWith(
            compareByDescending<MealEntity> { it.eatenAt }
                .thenByDescending { it.createdAt }
                .thenByDescending { it.id }
        )
        .map { meal ->
            MealWithPhotos(
                meal = meal,
                photos = photos.filter { it.mealId == meal.id }
            )
        }

    private fun snapshotOne(mealId: Long): MealWithPhotos? {
        val meal = meals[mealId] ?: return null
        return MealWithPhotos(
            meal = meal,
            photos = photos.filter { it.mealId == mealId }
        )
    }

    private fun notifyChanged() {
        state.value += 1
    }
}
