package fyi.morsel.data.shopping

import fyi.morsel.data.MutableClock
import fyi.morsel.data.RecordingTransactionRunner
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ShoppingListRepositoryTest {
    private val baseTime = Instant.parse("2026-11-22T12:00:00Z")
    private val today = LocalDate.of(2026, 11, 22)

    @Test
    fun replaceCheckManualAddAndRegenerate_preservesCheckmarksAndManualItems() = runTest {
        val dao = FakeShoppingListDao()
        val clock = MutableClock(baseTime, ZoneOffset.UTC)
        val repository = ShoppingListRepository(dao, RecordingTransactionRunner(), clock)

        val initial = OrganizedShoppingList(
            items = listOf(
                OrganizedShoppingItem("Broccoli", "broccoli", ShoppingCategory.PRODUCE, 2),
                OrganizedShoppingItem("Granola", "granola", ShoppingCategory.BAKERY_AND_GRAINS, 7),
                OrganizedShoppingItem("Greek yogurt", "greek yogurt", ShoppingCategory.DAIRY_AND_EGGS, 7)
            ),
            sourcePlanFingerprint = "fp-1",
            sourceMealCount = 9,
            sourceStartDate = today,
            sourceEndDate = today.plusDays(6),
            organizerMode = ShoppingListOrganizerMode.DETERMINISTIC
        )

        val firstSnapshot = repository.replaceFromOrganizedList(initial)
        assertEquals(3, firstSnapshot.uncheckedCount)
        assertEquals(0, firstSnapshot.checkedCount)
        assertEquals("fp-1", firstSnapshot.metadata?.sourcePlanFingerprint)

        // Check off Granola and add two manual items (one unchecked, one checked).
        val granola = firstSnapshot.items.first { it.normalizedName == "granola" }
        assertTrue(repository.setItemChecked(granola.id, true))
        val paperTowelsId = repository.addManualItem("  paper towels ")
        val oliveOilId = repository.addManualItem("Olive oil")
        assertTrue(repository.setItemChecked(oliveOilId, true))

        // Re-adding an already checked manual item unchecks it instead of duplicating.
        assertEquals(oliveOilId, repository.addManualItem("olive oil"))
        assertFalse(repository.getShoppingList().items.first { it.id == oliveOilId }.isChecked)

        // Re-check Olive oil and also add a manual item that later becomes part of planned meals.
        assertTrue(repository.setItemChecked(oliveOilId, true))
        val salmonManualId = repository.addManualItem("Salmon")
        assertTrue(repository.setItemChecked(salmonManualId, true))

        // Regenerating preserves checked state on Granola + Salmon (promoted to generated) and retains manual items.
        clock.advance(Duration.ofHours(1))
        val updated = OrganizedShoppingList(
            items = listOf(
                OrganizedShoppingItem("Granola", "granola", ShoppingCategory.BAKERY_AND_GRAINS, 5),
                OrganizedShoppingItem("Salmon", "salmon", ShoppingCategory.MEAT_AND_SEAFOOD, 1),
                OrganizedShoppingItem("Spinach", "spinach", ShoppingCategory.PRODUCE, 2)
            ),
            sourcePlanFingerprint = "fp-2",
            sourceMealCount = 6,
            sourceStartDate = today,
            sourceEndDate = today.plusDays(5),
            organizerMode = ShoppingListOrganizerMode.GEMMA_AI
        )
        val regenerated = repository.replaceFromOrganizedList(updated)

        assertEquals("fp-2", regenerated.metadata?.sourcePlanFingerprint)
        assertEquals(ShoppingListOrganizerMode.GEMMA_AI, regenerated.metadata?.organizerMode)
        val byKey = regenerated.items.associateBy { it.normalizedName }
        assertEquals(setOf("granola", "salmon", "spinach", "paper towels", "olive oil"), byKey.keys)
        assertTrue(byKey["granola"]!!.isChecked)
        assertEquals(5, byKey["granola"]!!.mealCount)
        assertTrue(byKey["salmon"]!!.isChecked)
        assertFalse(byKey["salmon"]!!.isManual)
        assertFalse(byKey["spinach"]!!.isChecked)
        assertTrue(byKey["paper towels"]!!.isManual)
        assertFalse(byKey["paper towels"]!!.isChecked)
        assertTrue(byKey["olive oil"]!!.isManual)
        assertTrue(byKey["olive oil"]!!.isChecked)
        assertNotNull(paperTowelsId)
    }

    @Test
    fun deleteClearCheckedAndUndo_restoresItemsAndDeletesMetadataWhenEmpty() = runTest {
        val dao = FakeShoppingListDao()
        val clock = MutableClock(baseTime, ZoneOffset.UTC)
        val repository = ShoppingListRepository(dao, RecordingTransactionRunner(), clock)

        val itemA = repository.addManualItem("Apples")
        val itemB = repository.addManualItem("Bread")
        repository.setItemChecked(itemA, true)

        assertEquals(1, repository.observeUncheckedCount().first())

        val cleared = repository.clearCheckedItems()
        assertEquals(listOf("Apples"), cleared.map { it.name })
        assertEquals(1, repository.getShoppingList().items.size)

        repository.restoreItems(cleared)
        assertEquals(2, repository.getShoppingList().items.size)

        val deletedB = repository.deleteItem(itemB)!!
        assertEquals("Bread", deletedB.name)
        repository.restoreItem(deletedB)
        assertEquals(2, repository.getShoppingList().items.size)

        repository.clearAll()
        val empty = repository.observeShoppingList().first()
        assertTrue(empty.isEmpty)
        assertNull(empty.metadata)
        assertEquals(0, repository.observeUncheckedCount().first())
    }

    @Test
    fun sweepExpiredList_wipesInactiveListsOlderThan14DaysAndPreservesActiveLists() = runTest {
        val dao = FakeShoppingListDao()
        val clock = MutableClock(baseTime, ZoneOffset.UTC)
        val repository = ShoppingListRepository(dao, RecordingTransactionRunner(), clock)

        val applesId = repository.addManualItem("Apples")

        // 13 days later -> still within TTL.
        clock.advance(Duration.ofDays(13))
        assertFalse(repository.sweepExpiredList())
        assertEquals(1, repository.getShoppingList().items.size)

        // Checking an item refreshes updatedAt, extending TTL another 14 days.
        repository.setItemChecked(applesId, true)
        clock.advance(Duration.ofDays(13).plusHours(23))
        assertFalse(repository.sweepExpiredList())
        assertEquals(1, repository.getShoppingList().items.size)

        // At exactly 14 days since last update -> expired and wiped.
        clock.advance(Duration.ofHours(1))
        assertTrue(repository.sweepExpiredList())
        val afterSweep = repository.getShoppingList()
        assertTrue(afterSweep.isEmpty)
        assertNull(afterSweep.metadata)
    }

    @Test
    fun replaceAndManualAdd_matchAcrossPluralAndDiacriticVariants() = runTest {
        val dao = FakeShoppingListDao()
        val clock = MutableClock(baseTime, ZoneOffset.UTC)
        val repository = ShoppingListRepository(dao, RecordingTransactionRunner(), clock)

        val initial = OrganizedShoppingList(
            items = listOf(
                OrganizedShoppingItem("Blueberries", "blueberries", ShoppingCategory.PRODUCE, 2)
            ),
            sourcePlanFingerprint = "fp-1",
            sourceMealCount = 2,
            sourceStartDate = today,
            sourceEndDate = today.plusDays(6),
            organizerMode = ShoppingListOrganizerMode.DETERMINISTIC
        )
        val snapshot = repository.replaceFromOrganizedList(initial)
        repository.setItemChecked(snapshot.items.single().id, true)

        val acaiId = repository.addManualItem("Açaí")
        repository.setItemChecked(acaiId, true)
        assertEquals(acaiId, repository.addManualItem("Acai"))
        assertFalse(repository.getShoppingList().items.first { it.id == acaiId }.isChecked)

        val updated = initial.copy(
            items = listOf(
                OrganizedShoppingItem("Blueberry", "blueberry", ShoppingCategory.PRODUCE, 1)
            ),
            sourcePlanFingerprint = "fp-2"
        )
        val regenerated = repository.replaceFromOrganizedList(updated)
        val blueberry = regenerated.items.first { it.normalizedName == "blueberry" }
        assertTrue(blueberry.isChecked)
    }
}
