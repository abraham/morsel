package fyi.morsel.data.shopping

import fyi.morsel.data.EntrySlot
import fyi.morsel.data.ItemType
import fyi.morsel.data.PlannedEntry
import fyi.morsel.data.PlannedEntryItem
import fyi.morsel.data.PlannedEntryStatus
import java.time.Instant
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ShoppingListOrganizerTest {
    private val today = LocalDate.of(2026, 11, 22)
    private val baseInstant = Instant.parse("2026-11-22T08:00:00Z")
    private var nextPlanId = 1L

    @Test
    fun splitClauses_handlesSeparatorsArticlesBulletsAndProtectedCompounds() {
        assertEquals(
            listOf("Granola", "frozen blueberries", "greek yogurt"),
            ShoppingListOrganizer.splitClauses("Granola, frozen blueberries, and greek yogurt")
        )
        assertEquals(
            listOf("Mac and cheese", "broccoli", "apple"),
            ShoppingListOrganizer.splitClauses("Mac and cheese with some broccoli & an apple!")
        )
        assertEquals(
            listOf("Peanut butter and jelly", "oat milk"),
            ShoppingListOrganizer.splitClauses("- Peanut butter and jelly\n+ oat milk;")
        )
        assertEquals(
            listOf("Half and half", "black coffee"),
            ShoppingListOrganizer.splitClauses("Half and half + black coffee")
        )
    }

    @Test
    fun categorize_coversAllEightGrocerySectionsWithOverridePrecedence() {
        // Explicit frozen prefix beats produce word ("blueberries").
        assertEquals(ShoppingCategory.FROZEN, ShoppingListOrganizer.categorize("Frozen blueberries"))
        assertEquals(ShoppingCategory.FROZEN, ShoppingListOrganizer.categorize("Ice cream"))

        // Multi-word pantry overrides beat "butter" -> DAIRY_AND_EGGS.
        assertEquals(ShoppingCategory.PANTRY, ShoppingListOrganizer.categorize("Peanut butter"))
        assertEquals(ShoppingCategory.PANTRY, ShoppingListOrganizer.categorize("Olive oil"))

        // Multi-word plant milk beats "milk" -> DAIRY_AND_EGGS.
        assertEquals(ShoppingCategory.BEVERAGES, ShoppingListOrganizer.categorize("Oat milk"))
        assertEquals(ShoppingCategory.BEVERAGES, ShoppingListOrganizer.categorize("Black coffee"))

        // Standard categories & word-boundary safety ("eggplant" is PRODUCE, not egg -> DAIRY_AND_EGGS).
        assertEquals(ShoppingCategory.PRODUCE, ShoppingListOrganizer.categorize("Eggplant"))
        assertEquals(ShoppingCategory.PRODUCE, ShoppingListOrganizer.categorize("Broccoli"))
        assertEquals(ShoppingCategory.BAKERY_AND_GRAINS, ShoppingListOrganizer.categorize("Granola"))
        assertEquals(ShoppingCategory.BAKERY_AND_GRAINS, ShoppingListOrganizer.categorize("Rice"))
        assertEquals(ShoppingCategory.MEAT_AND_SEAFOOD, ShoppingListOrganizer.categorize("Chicken"))
        assertEquals(ShoppingCategory.MEAT_AND_SEAFOOD, ShoppingListOrganizer.categorize("Salmon"))
        assertEquals(ShoppingCategory.DAIRY_AND_EGGS, ShoppingListOrganizer.categorize("Greek yogurt"))
        assertEquals(ShoppingCategory.DAIRY_AND_EGGS, ShoppingListOrganizer.categorize("Eggs"))

        // ItemType.DRINK fallback for unrecognized beverages, OTHER fallback for unknown foods.
        assertEquals(ShoppingCategory.BEVERAGES, ShoppingListOrganizer.categorize("Yerba mate", ItemType.DRINK))
        assertEquals(ShoppingCategory.OTHER, ShoppingListOrganizer.categorize("Paper towels", ItemType.FOOD))
    }

    @Test
    fun organize_deduplicatesMultiDayPlansExcludesNonUpcomingAndOrdersByAisleThenName() {
        val plans = buildList {
            // 7 breakfasts of granola + frozen blueberries + greek yogurt + black coffee.
            for (dayOffset in 0L..6L) {
                add(
                    plannedEntry(
                        date = today.plusDays(dayOffset),
                        slot = EntrySlot.BREAKFAST,
                        items = listOf(
                            ItemType.FOOD to "Granola, frozen blueberries, and greek yogurt",
                            ItemType.DRINK to "Black coffee"
                        )
                    )
                )
            }
            // 2 lunches of chicken, rice, and broccoli (with "broccoli" repeated in one lunch -> still 1 per meal).
            add(
                plannedEntry(
                    date = today,
                    slot = EntrySlot.LUNCH,
                    items = listOf(
                        ItemType.FOOD to "Chicken, rice, and broccoli",
                        ItemType.FOOD to "broccoli"
                    )
                )
            )
            add(
                plannedEntry(
                    date = today.plusDays(1),
                    slot = EntrySlot.LUNCH,
                    items = listOf(ItemType.FOOD to "Chicken, rice, and broccoli")
                )
            )
            // Excluded: past plan, already logged plan, skipped plan.
            add(
                plannedEntry(
                    date = today.minusDays(1),
                    slot = EntrySlot.DINNER,
                    items = listOf(ItemType.FOOD to "Past tacos")
                )
            )
            add(
                plannedEntry(
                    date = today,
                    slot = EntrySlot.DINNER,
                    status = PlannedEntryStatus.LOGGED,
                    items = listOf(ItemType.FOOD to "Logged steak")
                )
            )
            add(
                plannedEntry(
                    date = today.plusDays(2),
                    slot = EntrySlot.DINNER,
                    status = PlannedEntryStatus.SKIPPED,
                    items = listOf(ItemType.FOOD to "Skipped soup")
                )
            )
        }

        val result = ShoppingListOrganizer.organize(plans, today)

        assertEquals(ShoppingListOrganizerMode.DETERMINISTIC, result.organizerMode)
        assertEquals(9, result.sourceMealCount)
        assertEquals(today, result.sourceStartDate)
        assertEquals(today.plusDays(6), result.sourceEndDate)
        assertNotNull(result.sourcePlanFingerprint)

        assertEquals(
            listOf(
                OrganizedShoppingItem("Broccoli", "broccoli", ShoppingCategory.PRODUCE, 2),
                OrganizedShoppingItem("Granola", "granola", ShoppingCategory.BAKERY_AND_GRAINS, 7),
                OrganizedShoppingItem("Rice", "rice", ShoppingCategory.BAKERY_AND_GRAINS, 2),
                OrganizedShoppingItem("Chicken", "chicken", ShoppingCategory.MEAT_AND_SEAFOOD, 2),
                OrganizedShoppingItem("Greek yogurt", "greek yogurt", ShoppingCategory.DAIRY_AND_EGGS, 7),
                OrganizedShoppingItem("Frozen blueberries", "frozen blueberries", ShoppingCategory.FROZEN, 7),
                OrganizedShoppingItem("Black coffee", "black coffee", ShoppingCategory.BEVERAGES, 7)
            ),
            result.items
        )
    }

    @Test
    fun computeSourceFingerprint_isStableChangesOnMutationAndContainsNoPlaintext() {
        val plan1 = plannedEntry(
            date = today,
            slot = EntrySlot.BREAKFAST,
            items = listOf(ItemType.FOOD to "Secret avocado toast")
        )
        val plan2 = plannedEntry(
            date = today.plusDays(1),
            slot = EntrySlot.LUNCH,
            items = listOf(ItemType.FOOD to "Secret salmon bowl")
        )

        val fp1 = ShoppingListOrganizer.computeSourceFingerprint(listOf(plan1, plan2))!!
        val fpReversed = ShoppingListOrganizer.computeSourceFingerprint(listOf(plan2, plan1))!!
        assertEquals(fp1, fpReversed)
        assertEquals(64, fp1.length)
        assertFalse(fp1.contains("avocado", ignoreCase = true))
        assertFalse(fp1.contains("salmon", ignoreCase = true))

        val fpEdited = ShoppingListOrganizer.computeSourceFingerprint(
            listOf(plan1.copy(updatedAt = baseInstant.plusSeconds(60)), plan2)
        )!!
        assertNotEquals(fp1, fpEdited)

        val fpRemoved = ShoppingListOrganizer.computeSourceFingerprint(listOf(plan1))!!
        assertNotEquals(fp1, fpRemoved)

        assertNull(ShoppingListOrganizer.computeSourceFingerprint(emptyList()))
        assertTrue(ShoppingListOrganizer.organize(emptyList(), today).items.isEmpty())
    }

    @Test
    fun organize_usesCatalogCategoryLookupWhilePreservingFrozenPriority() {
        val plans = listOf(
            plannedEntry(
                date = today,
                slot = EntrySlot.DINNER,
                items = listOf(ItemType.FOOD to "Yuzu, frozen blueberries")
            )
        )
        val organized = ShoppingListOrganizer.organize(
            plannedEntries = plans,
            today = today,
            catalogCategoryLookup = { name ->
                when (name.lowercase()) {
                    "yuzu" -> ShoppingCategory.PRODUCE

                    "frozen blueberries" -> ShoppingCategory.PRODUCE

                    // Explicit frozen rule must still win!
                    else -> null
                }
            }
        )
        val byName = organized.items.associateBy { it.normalizedName }
        assertEquals(ShoppingCategory.PRODUCE, byName["yuzu"]?.category)
        assertEquals(ShoppingCategory.FROZEN, byName["frozen blueberries"]?.category)
    }

    @Test
    fun organize_deduplicatesPluralsDiacriticsQuantitiesAndSplitsDecomposablePairs() {
        val plans = listOf(
            plannedEntry(
                date = today,
                slot = EntrySlot.BREAKFAST,
                items = listOf(ItemType.FOOD to "2 medium bananas, frozen blueberries, and açaí")
            ),
            plannedEntry(
                date = today.plusDays(1),
                slot = EntrySlot.BREAKFAST,
                items = listOf(ItemType.FOOD to "1 banana, frozen blueberry, and acai")
            ),
            plannedEntry(
                date = today.plusDays(2),
                slot = EntrySlot.DINNER,
                items = listOf(ItemType.FOOD to "Rice and beans")
            )
        )

        val organized = ShoppingListOrganizer.organize(plans, today)
        val byName = organized.items.associateBy { it.normalizedName }

        assertEquals(5, organized.items.size)
        assertEquals(2, byName["bananas"]?.mealCount)
        assertEquals(ShoppingCategory.PRODUCE, byName["bananas"]?.category)
        assertEquals(2, byName["frozen blueberries"]?.mealCount)
        assertEquals(ShoppingCategory.FROZEN, byName["frozen blueberries"]?.category)
        assertEquals(2, byName["acai"]?.mealCount)
        assertEquals(ShoppingCategory.BAKERY_AND_GRAINS, byName["rice"]?.category)
        assertEquals(ShoppingCategory.PANTRY, byName["beans"]?.category)
    }

    private fun plannedEntry(
        date: LocalDate,
        slot: EntrySlot,
        items: List<Pair<ItemType, String>>,
        status: PlannedEntryStatus = PlannedEntryStatus.PLANNED
    ): PlannedEntry {
        val id = nextPlanId++
        return PlannedEntry(
            id = id,
            uuid = "00000000-0000-4000-a000-%012d".format(id),
            plannedDate = date,
            slot = slot,
            status = status,
            createdAt = baseInstant,
            updatedAt = baseInstant,
            items = items.mapIndexed { idx, (type, desc) ->
                PlannedEntryItem(
                    id = id * 100L + idx,
                    plannedEntryId = id,
                    position = idx,
                    type = type,
                    description = desc
                )
            }
        )
    }
}
