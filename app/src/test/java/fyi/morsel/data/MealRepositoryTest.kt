package fyi.morsel.data

import fyi.morsel.data.db.MealDao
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
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class MealRepositoryTest {
    private lateinit var clock: MutableClock
    private lateinit var dao: FakeMealDao
    private lateinit var txRunner: RecordingTransactionRunner
    private lateinit var repository: MealRepository

    @Before
    fun setUp() {
        clock = MutableClock(Instant.parse("2026-11-21T12:00:00Z"))
        dao = FakeMealDao()
        txRunner = RecordingTransactionRunner()
        repository = MealRepository(dao, txRunner, clock)
    }

    @Test
    fun createMeal_trimsDescriptionAndDefaultsEatenAtToNow() = runTest {
        val mealId = repository.createMeal(description = "  Sourdough toast with avocado  ")

        val saved = repository.getMeal(mealId)
        assertNotNull(saved)
        assertEquals("Sourdough toast with avocado", saved!!.description)
        assertEquals(clock.instant(), saved.eatenAt)
        assertEquals(clock.instant(), saved.createdAt)
        assertEquals(clock.instant(), saved.updatedAt)
        assertTrue(saved.photos.isEmpty())
        assertEquals(1, txRunner.transactionCount)
    }

    @Test
    fun createMeal_respectsExplicitEatenAt() = runTest {
        val eatenAt = Instant.parse("2026-11-21T08:30:00Z")
        val mealId = repository.createMeal(description = "Oatmeal", eatenAt = eatenAt)

        val saved = repository.getMeal(mealId)!!
        assertEquals(eatenAt, saved.eatenAt)
        assertEquals(clock.instant(), saved.createdAt)
        assertEquals(clock.instant(), saved.updatedAt)
    }

    @Test(expected = IllegalArgumentException::class)
    fun createMeal_rejectsBlankDescription() = runTest {
        repository.createMeal(description = "   \n\t  ")
    }

    @Test
    fun createMeal_allowsUpToFivePhotosWithContiguousPositions() = runTest {
        val photos = listOf("a.enc", "b.enc", "c.enc", "d.enc", "e.enc")
        val mealId = repository.createMeal(description = "Tapas", photoFileNames = photos)

        val saved = repository.getMeal(mealId)!!
        assertEquals(photos, saved.photos.map { it.fileName })
        assertEquals(listOf(0, 1, 2, 3, 4), saved.photos.map { it.position })
    }

    @Test(expected = IllegalArgumentException::class)
    fun createMeal_rejectsMoreThanFivePhotos() = runTest {
        repository.createMeal(
            description = "Feast",
            photoFileNames = listOf("1.enc", "2.enc", "3.enc", "4.enc", "5.enc", "6.enc")
        )
    }

    @Test(expected = IllegalArgumentException::class)
    fun createMeal_rejectsDuplicatePhotoFileNames() = runTest {
        repository.createMeal(
            description = "Ramen",
            photoFileNames = listOf("same.enc", "same.enc")
        )
    }

    @Test(expected = IllegalArgumentException::class)
    fun createMeal_rejectsBlankPhotoFileName() = runTest {
        repository.createMeal(
            description = "Ramen",
            photoFileNames = listOf("valid.enc", "  ")
        )
    }

    @Test
    fun updateMeal_bumpsUpdatedAtCompactsPhotosAndReportsRemovedFiles() = runTest {
        val createdAt = clock.instant()
        val mealId = repository.createMeal(
            description = "Lunch",
            eatenAt = createdAt,
            photoFileNames = listOf("p1.enc", "p2.enc", "p3.enc")
        )

        clock.advance(Duration.ofMinutes(15))
        val updatedAt = clock.instant()
        val newEatenAt = createdAt.minus(Duration.ofMinutes(30))

        val result = repository.updateMeal(
            mealId = mealId,
            description = "  Taco bowl  ",
            eatenAt = newEatenAt,
            photoFileNames = listOf("p3.enc", "p4.enc")
        )

        assertEquals(listOf("p1.enc", "p2.enc"), result.removedPhotoFileNames)
        val updated = repository.getMeal(mealId)!!
        assertEquals("Taco bowl", updated.description)
        assertEquals(newEatenAt, updated.eatenAt)
        assertEquals(createdAt, updated.createdAt)
        assertEquals(updatedAt, updated.updatedAt)
        assertEquals(listOf("p3.enc", "p4.enc"), updated.photos.map { it.fileName })
        assertEquals(listOf(0, 1), updated.photos.map { it.position })
        assertEquals(createdAt, updated.photos[0].createdAt)
        assertEquals(updatedAt, updated.photos[1].createdAt)
        assertEquals(2, txRunner.transactionCount)
    }

    @Test(expected = NoSuchElementException::class)
    fun updateMeal_throwsWhenMealDoesNotExist() = runTest {
        repository.updateMeal(
            mealId = 999L,
            description = "Ghost meal",
            eatenAt = clock.instant(),
            photoFileNames = emptyList()
        )
    }

    @Test
    fun removePhoto_compactsPositionsAndBumpsUpdatedAt() = runTest {
        val createdAt = clock.instant()
        val mealId = repository.createMeal(
            description = "Salad",
            photoFileNames = listOf("first.enc", "second.enc", "third.enc")
        )

        clock.advance(Duration.ofMinutes(5))
        val removed = repository.removePhoto(mealId, "first.enc")
        assertTrue(removed)

        val updated = repository.getMeal(mealId)!!
        assertEquals(listOf("second.enc", "third.enc"), updated.photos.map { it.fileName })
        assertEquals(listOf(0, 1), updated.photos.map { it.position })
        assertEquals(createdAt, updated.createdAt)
        assertEquals(clock.instant(), updated.updatedAt)

        clock.advance(Duration.ofMinutes(5))
        val notFound = repository.removePhoto(mealId, "missing.enc")
        assertFalse(notFound)
        assertEquals(updated.updatedAt, repository.getMeal(mealId)!!.updatedAt)
    }

    @Test
    fun observeMeals_ordersByEatenAtDescending() = runTest {
        val breakfast = Instant.parse("2026-11-21T07:00:00Z")
        val lunch = Instant.parse("2026-11-21T12:30:00Z")
        val snack = Instant.parse("2026-11-21T15:00:00Z")

        repository.createMeal("Lunch", eatenAt = lunch)
        repository.createMeal("Breakfast", eatenAt = breakfast)
        repository.createMeal("Snack", eatenAt = snack)

        val meals = repository.observeMeals().first()
        assertEquals(listOf("Snack", "Lunch", "Breakfast"), meals.map { it.description })
    }

    @Test
    fun deleteAndRestoreMeal_preservesTimestampsAndPhotos() = runTest {
        val eatenAt = Instant.parse("2026-11-21T11:15:00Z")
        val mealId = repository.createMeal(
            description = "Pho",
            eatenAt = eatenAt,
            photoFileNames = listOf("pho1.enc", "pho2.enc")
        )

        val deleted = repository.deleteMeal(mealId)
        assertNotNull(deleted)
        assertNull(repository.getMeal(mealId))
        assertTrue(repository.getAllReferencedPhotoFileNames().isEmpty())

        val restoredId = repository.restoreMeal(deleted!!)
        val restored = repository.getMeal(restoredId)!!
        assertEquals(deleted.id, restored.id)
        assertEquals(deleted.description, restored.description)
        assertEquals(deleted.eatenAt, restored.eatenAt)
        assertEquals(deleted.createdAt, restored.createdAt)
        assertEquals(deleted.updatedAt, restored.updatedAt)
        assertEquals(listOf("pho1.enc", "pho2.enc"), restored.photos.map { it.fileName })
        assertEquals(setOf("pho1.enc", "pho2.enc"), repository.getAllReferencedPhotoFileNames())
    }
}

private class MutableClock(private var current: Instant, private val zone: ZoneId = ZoneOffset.UTC) : Clock() {
    fun advance(duration: Duration) {
        current = current.plus(duration)
    }

    override fun getZone(): ZoneId = zone
    override fun withZone(zone: ZoneId): Clock = MutableClock(current, zone)
    override fun instant(): Instant = current
}

private class RecordingTransactionRunner : TransactionRunner {
    var transactionCount: Int = 0
        private set

    override suspend fun <T> runInTransaction(block: suspend () -> T): T {
        transactionCount += 1
        return block()
    }
}

private class FakeMealDao : MealDao {
    private var nextMealId = 1L
    private var nextPhotoId = 1L
    private val meals = LinkedHashMap<Long, MealEntity>()
    private val photos = ArrayList<MealPhotoEntity>()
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
