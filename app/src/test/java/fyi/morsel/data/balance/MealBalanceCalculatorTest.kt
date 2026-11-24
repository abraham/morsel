package fyi.morsel.data.balance

import fyi.morsel.data.EntrySlot
import fyi.morsel.data.ItemType
import fyi.morsel.data.LogEntry
import fyi.morsel.data.LogItem
import fyi.morsel.data.PlannedEntry
import fyi.morsel.data.PlannedEntryItem
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MealBalanceCalculatorTest {
    private val parser = MealBalanceParser()
    private val today = LocalDate.of(2026, 11, 23)
    private val utc = ZoneOffset.UTC

    private fun entry(
        id: Long,
        slot: EntrySlot?,
        hour: Int,
        items: List<Pair<ItemType, String>>,
        date: LocalDate = today
    ): LogEntry {
        val instant = ZonedDateTime.of(date.year, date.monthValue, date.dayOfMonth, hour, 0, 0, 0, utc).toInstant()
        return LogEntry(
            id = id,
            uuid = "entry-$id",
            slot = slot,
            consumedAt = instant,
            createdAt = instant,
            updatedAt = instant,
            items = items.mapIndexed { idx, (type, desc) ->
                LogItem(
                    id = id * 100 + idx,
                    uuid = "item-$id-$idx",
                    entryId = id,
                    position = idx,
                    type = type,
                    description = desc,
                    photos = emptyList(),
                    createdAt = instant,
                    updatedAt = instant
                )
            }
        )
    }

    @Test
    fun evaluateEntry_classifiesMainMealsIntoBalancedPartialNeedsCoreAndUnclassified() {
        val balanced = MealBalanceCalculator.evaluateEntry(
            entry = entry(1, EntrySlot.BREAKFAST, 8, listOf(ItemType.FOOD to "Oatmeal, blueberries, and walnuts")),
            parser = parser
        )
        assertEquals(SlotBalanceStatus.BALANCED, balanced.status)
        assertEquals(PlateSection.entries.toSet(), balanced.coveredSections)
        assertTrue(balanced.missingSections.isEmpty())

        val partial = MealBalanceCalculator.evaluateEntry(
            entry = entry(
                2,
                EntrySlot.LUNCH,
                12,
                listOf(ItemType.FOOD to "Grilled chicken with roasted broccoli and white rice")
            ),
            parser = parser
        )
        assertEquals(SlotBalanceStatus.PARTIAL, partial.status)
        assertEquals(setOf(PlateSection.WHOLE_GRAINS), partial.missingSections)
        assertTrue(PlateCategory.REFINED_GRAINS in partial.moderationCategories)

        val needsCore = MealBalanceCalculator.evaluateEntry(
            entry = entry(3, EntrySlot.DINNER, 18, listOf(ItemType.FOOD to "Bacon and french fries")),
            parser = parser
        )
        assertEquals(SlotBalanceStatus.NEEDS_CORE_FOOD, needsCore.status)
        assertEquals(PlateSection.entries.toSet(), needsCore.missingSections)
        assertEquals(
            setOf(PlateCategory.RED_OR_PROCESSED_MEAT, PlateCategory.POTATOES),
            needsCore.moderationCategories
        )

        val unclassified = MealBalanceCalculator.evaluateEntry(
            entry = entry(4, EntrySlot.DINNER, 19, listOf(ItemType.FOOD to "Mystery house special")),
            parser = parser
        )
        assertEquals(SlotBalanceStatus.UNCLASSIFIED, unclassified.status)
    }

    @Test
    fun evaluateEntry_snacksAndDrinksOnlyRemainNeutralWhileContributingToDailyBalance() {
        val snackEntry = entry(1, EntrySlot.AFTERNOON_SNACK, 15, listOf(ItemType.FOOD to "Apple and almonds"))
        val drinkEntry = entry(2, EntrySlot.BREAKFAST, 7, listOf(ItemType.DRINK to "Black coffee"))

        val snackSummary = MealBalanceCalculator.evaluateEntry(snackEntry, parser)
        assertEquals(SlotBalanceStatus.SNACK_OR_DRINK, snackSummary.status)
        assertTrue(snackSummary.missingSections.isEmpty())
        assertEquals(
            setOf(PlateSection.VEGETABLES_AND_FRUITS, PlateSection.HEALTHY_PROTEIN),
            snackSummary.coveredSections
        )

        val drinkSummary = MealBalanceCalculator.evaluateEntry(drinkEntry, parser)
        assertEquals(SlotBalanceStatus.SNACK_OR_DRINK, drinkSummary.status)
        assertTrue(drinkSummary.missingSections.isEmpty())
        assertEquals(setOf(PlateCategory.HEALTHY_DRINK), drinkSummary.coveredCategories)

        // Snacks contribute to the day's total core plate units.
        val day = MealBalanceCalculator.evaluateDay(
            date = today,
            entries = listOf(
                entry(3, EntrySlot.BREAKFAST, 8, listOf(ItemType.FOOD to "Oatmeal and spinach")),
                snackEntry,
                drinkEntry
            ),
            parser = parser,
            zoneId = utc
        )
        assertEquals(DayBalanceTier.BALANCED, day.tier)
        assertEquals(1, day.vegUnits)
        assertEquals(1, day.fruitUnits)
        assertEquals(1, day.wholeGrainUnits)
        assertEquals(1, day.proteinUnits)
        assertEquals(1, day.healthyDrinkCount)
        assertTrue(day.hasHealthyOils)
    }

    @Test
    fun evaluatePlannedEntry_evaluatesPlannedMealsIdenticallyToLoggedEntries() {
        val now = Instant.parse("2026-11-23T08:00:00Z")
        val plan = PlannedEntry(
            id = 10,
            uuid = "plan-10",
            plannedDate = today,
            slot = EntrySlot.BREAKFAST,
            createdAt = now,
            updatedAt = now,
            items = listOf(
                PlannedEntryItem(
                    id = 1,
                    plannedEntryId = 10,
                    position = 0,
                    type = ItemType.FOOD,
                    description = "Granola and blueberries"
                ),
                PlannedEntryItem(
                    id = 2,
                    plannedEntryId = 10,
                    position = 1,
                    type = ItemType.FOOD,
                    description = "Greek yogurt"
                )
            )
        )
        val summary = MealBalanceCalculator.evaluatePlannedEntry(plan, parser)
        assertEquals(SlotBalanceStatus.BALANCED, summary.status)
        assertEquals(PlateSection.entries.toSet(), summary.coveredSections)
    }

    @Test
    fun evaluateDay_capsPerSlotCategoryUnitsSoLargeSaladDoesNotDistortBalancedDay() {
        val entries = listOf(
            entry(
                1,
                EntrySlot.BREAKFAST,
                8,
                listOf(ItemType.FOOD to "Oatmeal, blueberries, strawberries, spinach, broccoli, and walnuts")
            ),
            entry(
                2,
                EntrySlot.LUNCH,
                12,
                listOf(
                    ItemType.FOOD to
                        "Spinach, kale, arugula, cucumber, tomato, carrots, bell pepper, chickpeas, and quinoa"
                )
            ),
            entry(
                3,
                EntrySlot.DINNER,
                18,
                listOf(ItemType.FOOD to "Salmon, brown rice, roasted broccoli, and olive oil")
            )
        )

        val day = MealBalanceCalculator.evaluateDay(today, entries, parser, utc)

        // Breakfast: 2 veg + 2 fruit -> capped to 2 veg + 1 fruit (total 3), 1 grain, 1 protein.
        // Lunch: 7 veg -> capped to 2 veg, 1 grain, 1 protein.
        // Dinner: 1 veg, 1 grain, 1 protein, healthy oils.
        assertEquals(5, day.vegUnits)
        assertEquals(1, day.fruitUnits)
        assertEquals(3, day.wholeGrainUnits)
        assertEquals(3, day.proteinUnits)
        assertEquals(12, day.totalCoreUnits)
        assertEquals(0.50f, day.vegAndFruitShare, 0.001f)
        assertEquals(0.25f, day.wholeGrainShare, 0.001f)
        assertEquals(0.25f, day.proteinShare, 0.001f)
        assertEquals(DayBalanceTier.BALANCED, day.tier)
        assertEquals(3, day.balancedMainMeals)
        assertEquals(3, day.loggedMainMeals)
        assertTrue(day.hasHealthyOils)
    }

    @Test
    fun evaluateDay_mergesMultipleEntriesInSameSlotAndFiltersOtherDates() {
        val entries = listOf(
            entry(1, EntrySlot.LUNCH, 12, listOf(ItemType.FOOD to "Chicken and brown rice")),
            entry(2, EntrySlot.LUNCH, 13, listOf(ItemType.FOOD to "Spinach salad")),
            // Yesterday's entry must be excluded from today's balance.
            entry(3, EntrySlot.DINNER, 19, listOf(ItemType.FOOD to "Bacon and french fries"), date = today.minusDays(1))
        )

        val day = MealBalanceCalculator.evaluateDay(today, entries, parser, utc)

        assertEquals(1, day.slotSummaries.size)
        assertEquals(EntrySlot.LUNCH, day.slotSummaries.single().slot)
        assertEquals(SlotBalanceStatus.BALANCED, day.slotSummaries.single().status)
        assertEquals(1, day.balancedMainMeals)
        assertEquals(1, day.loggedMainMeals)
        assertEquals(0, day.potatoCount)
        assertEquals(0, day.redOrProcessedMeatCount)
    }

    @Test
    fun evaluateDay_distinguishesNearlyBalancedMissingSectionsAndNoCoreDataAndTracksModeration() {
        // Nearly balanced: all 3 sections covered, but heavy on protein and light on veg/fruit.
        val nearlyBalanced = MealBalanceCalculator.evaluateDay(
            date = today,
            entries = listOf(
                entry(1, EntrySlot.BREAKFAST, 8, listOf(ItemType.FOOD to "Eggs, tofu, and oatmeal")),
                entry(2, EntrySlot.LUNCH, 12, listOf(ItemType.FOOD to "Salmon, chicken, and brown rice")),
                entry(3, EntrySlot.DINNER, 18, listOf(ItemType.FOOD to "Turkey, black beans, and spinach"))
            ),
            parser = parser,
            zoneId = utc
        )
        assertEquals(DayBalanceTier.NEARLY_BALANCED, nearlyBalanced.tier)
        assertTrue(PlateSection.VEGETABLES_AND_FRUITS in nearlyBalanced.lightSections)
        assertTrue(PlateSection.HEALTHY_PROTEIN in nearlyBalanced.heavySections)

        // Missing sections: only protein and vegetables logged.
        val missing = MealBalanceCalculator.evaluateDay(
            date = today,
            entries = listOf(
                entry(1, EntrySlot.LUNCH, 12, listOf(ItemType.FOOD to "Chicken and broccoli"))
            ),
            parser = parser,
            zoneId = utc
        )
        assertEquals(DayBalanceTier.MISSING_SECTIONS, missing.tier)
        assertEquals(setOf(PlateSection.WHOLE_GRAINS), missing.missingSections)

        // No core data: only moderation items & drinks logged.
        val noCore = MealBalanceCalculator.evaluateDay(
            date = today,
            entries = listOf(
                entry(
                    1,
                    EntrySlot.DINNER,
                    19,
                    listOf(
                        ItemType.FOOD to "Steak, french fries, white bread, and chocolate cake",
                        ItemType.DRINK to "Cola, orange juice, and red wine"
                    )
                )
            ),
            parser = parser,
            zoneId = utc
        )
        assertEquals(DayBalanceTier.NO_CORE_DATA, noCore.tier)
        assertEquals(0, noCore.totalCoreUnits)
        assertEquals(1, noCore.redOrProcessedMeatCount)
        assertEquals(1, noCore.potatoCount)
        assertEquals(1, noCore.refinedGrainCount)
        assertEquals(1, noCore.sweetsCount)
        assertEquals(1, noCore.sugaryDrinkCount)
        assertEquals(1, noCore.fruitJuiceCount)
        assertEquals(1, noCore.alcoholCount)
        assertFalse(noCore.hasHealthyOils)
    }
}
