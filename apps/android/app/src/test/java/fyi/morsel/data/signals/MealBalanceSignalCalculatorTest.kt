package fyi.morsel.data.signals

import fyi.morsel.data.EntrySlot
import fyi.morsel.data.ItemType
import fyi.morsel.data.LogEntry
import fyi.morsel.data.LogItem
import fyi.morsel.data.balance.MealBalanceOverrides
import fyi.morsel.data.balance.PlateCategory
import fyi.morsel.data.balance.PlateSection
import fyi.morsel.data.notifications.MealReminderSchedule
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MealBalanceSignalCalculatorTest {
    private val utc = ZoneOffset.UTC
    private val now = Instant.parse("2026-11-23T20:00:00Z")

    private fun entry(
        id: Long,
        date: LocalDate,
        hour: Int,
        slot: EntrySlot,
        items: List<Pair<ItemType, String>>
    ): LogEntry {
        val instant = ZonedDateTime.of(date.year, date.monthValue, date.dayOfMonth, hour, 0, 0, 0, utc).toInstant()
        return LogEntry(
            id = id,
            uuid = "sig-$id",
            slot = slot,
            consumedAt = instant,
            createdAt = instant,
            updatedAt = instant,
            items = items.mapIndexed { idx, (type, desc) ->
                LogItem(
                    id = id * 100 + idx,
                    uuid = "sig-item-$id-$idx",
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
    fun calculate_requiresAtLeastThreeFoodDaysInWindow() {
        val entries = listOf(
            entry(
                1,
                LocalDate.of(2026, 11, 21),
                8,
                EntrySlot.BREAKFAST,
                listOf(ItemType.FOOD to "Oatmeal, blueberries, walnuts")
            ),
            entry(
                2,
                LocalDate.of(2026, 11, 22),
                8,
                EntrySlot.BREAKFAST,
                listOf(ItemType.FOOD to "Oatmeal, blueberries, walnuts")
            ),
            // Drink-only day does not satisfy the 3 food-day minimum.
            entry(3, LocalDate.of(2026, 11, 23), 8, EntrySlot.BREAKFAST, listOf(ItemType.DRINK to "Black coffee"))
        )

        val snapshot = SignalsCalculator.calculate(
            entries = entries,
            events = emptyList(),
            reminderSchedule = MealReminderSchedule.default(),
            savedPlaces = emptyList(),
            preferences = SignalsPreferences(selectedWindowDays = 7),
            zoneId = utc,
            now = now
        )
        assertNull(snapshot.mealBalance)
    }

    @Test
    fun calculate_computesBalancedMealsDaysAverageMixMissingSectionAndStrongestSlot() {
        val days = listOf(
            LocalDate.of(2026, 11, 21),
            LocalDate.of(2026, 11, 22),
            LocalDate.of(2026, 11, 23)
        )
        var nextId = 1L
        val entries = buildList {
            for (day in days) {
                // Breakfast: always balanced (3/3) with 2 fruits + 1 whole grain + 1 protein.
                add(
                    entry(
                        nextId++,
                        day,
                        8,
                        EntrySlot.BREAKFAST,
                        listOf(ItemType.FOOD to "Oatmeal, blueberries, strawberries, and walnuts")
                    )
                )
                // Lunch: always missing Whole Grains (2/3: chicken + broccoli + white rice).
                add(
                    entry(
                        nextId++,
                        day,
                        12,
                        EntrySlot.LUNCH,
                        listOf(ItemType.FOOD to "Chicken, broccoli, and white rice")
                    )
                )
            }
        }

        val snapshot = SignalsCalculator.calculate(
            entries = entries,
            events = emptyList(),
            reminderSchedule = MealReminderSchedule.default(),
            savedPlaces = emptyList(),
            preferences = SignalsPreferences(selectedWindowDays = 7),
            zoneId = utc,
            now = now
        )
        val signal = snapshot.mealBalance
        assertNotNull(signal)
        assertEquals(3, signal!!.activeFoodDays)
        assertEquals(6, signal.mainMealsEvaluated)
        assertEquals(3, signal.balancedMainMeals)
        assertEquals(50, signal.balancedMealsPercent)
        assertEquals(PlateSection.WHOLE_GRAINS, signal.mostOftenMissingSection)
        assertEquals(EntrySlot.LUNCH, signal.mostOftenMissingSlot)
        assertEquals(EntrySlot.BREAKFAST, signal.strongestSlot)
        assertEquals(100, signal.strongestSlotPercent)
        assertTrue(signal.avgVegShare > 0f)
        assertTrue(signal.avgFruitShare > 0f)
        assertTrue(signal.avgWholeGrainShare > 0f)
        assertTrue(signal.avgProteinShare > 0f)

        // Personal phrase override ("white rice" -> WHOLE_GRAINS) makes all 6 lunches balanced too.
        val withOverride = SignalsCalculator.calculate(
            entries = entries,
            events = emptyList(),
            reminderSchedule = MealReminderSchedule.default(),
            savedPlaces = emptyList(),
            preferences = SignalsPreferences(selectedWindowDays = 7),
            zoneId = utc,
            now = now,
            balanceOverrides = MealBalanceOverrides(
                phraseOverrides = mapOf("white rice" to listOf(PlateCategory.WHOLE_GRAINS))
            )
        )
        assertEquals(100, withOverride.mealBalance?.balancedMealsPercent)
        assertNull(withOverride.mealBalance?.mostOftenMissingSection)
    }
}
