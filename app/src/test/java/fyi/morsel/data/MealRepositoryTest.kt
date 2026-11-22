package fyi.morsel.data

import java.time.Duration
import java.time.Instant
import kotlinx.coroutines.flow.first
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

    @Test
    fun updateMeal_leavesPhotoRowsUntouchedWhenPhotosAreUnchanged() = runTest {
        val mealId = repository.createMeal("Lunch", photoFileNames = listOf("p1.enc", "p2.enc"))
        val photoIdsBefore = repository.getMeal(mealId)!!.photos.map { it.id }

        val result = repository.updateMeal(
            mealId = mealId,
            description = "Bigger lunch",
            eatenAt = clock.instant(),
            photoFileNames = listOf("p1.enc", "p2.enc")
        )

        // Re-inserting would assign new row ids; unchanged rows keep theirs.
        assertEquals(photoIdsBefore, repository.getMeal(mealId)!!.photos.map { it.id })
        assertTrue(result.removedPhotoFileNames.isEmpty())
        assertEquals("Bigger lunch", repository.getMeal(mealId)!!.description)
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

    @Test
    fun sweepAbandonedDrafts_deletesOnlyDraftsUntouchedForGraceWindow() = runTest {
        val draft = MealDraft("old", mealId = null, "Toast", clock.instant(), clock.instant())
        repository.saveDraft(draft)
        clock.advance(MealRepository.ABANDONED_DRAFT_MIN_AGE)
        repository.saveDraft(draft.copy(id = "recent"))

        assertEquals(1, repository.sweepAbandonedDrafts())

        assertNull(repository.getDraft("old"))
        assertEquals("Toast", repository.getDraft("recent")?.description)
    }
}
