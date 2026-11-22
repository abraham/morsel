package fyi.morsel.data.signals

import fyi.morsel.data.ItemType
import java.time.Duration
import java.time.LocalDate

internal object FoodDrinkCadenceCalculator {
    private const val MIN_DRINK_TOD_ITEMS: Int = 3
    private const val MIN_MULTI_DRINK_DAYS: Int = 2
    private const val MIN_DRINK_SPACING_PAIRS: Int = 2

    fun calculate(
        calendarEntries: List<ProjectedEntry>,
        logicalEntries: List<ProjectedEntry>
    ): FoodDrinkCadenceSignal? {
        var foodCount = 0
        var drinkCount = 0
        var morningDrinks = 0
        var afternoonDrinks = 0
        var eveningDrinks = 0
        val activeDates = HashSet<LocalDate>()
        val drinkDates = HashSet<LocalDate>()

        for (projected in calendarEntries) {
            activeDates += projected.calendarDate
            for (item in projected.entry.items) {
                when (item.type) {
                    ItemType.FOOD -> foodCount += 1

                    ItemType.DRINK -> {
                        drinkCount += 1
                        drinkDates += projected.calendarDate
                        when (projected.calendarHour) {
                            in 4..11 -> morningDrinks += 1
                            in 12..17 -> afternoonDrinks += 1
                            else -> eveningDrinks += 1
                        }
                    }
                }
            }
        }

        if (foodCount + drinkCount == 0) return null

        val avgDrinksPerActiveDay = if (activeDates.isNotEmpty()) {
            drinkCount.toFloat() / activeDates.size
        } else {
            0f
        }

        // Same-day drink-entry spacing median on logical eating days.
        val drinkEntriesByLogicalDay = logicalEntries
            .filter { it.entry.hasDrink }
            .groupBy { it.logicalDate }
        var multiDrinkDays = 0
        val spacingMinutes = ArrayList<Int>()
        for (dayEntries in drinkEntriesByLogicalDay.values) {
            if (dayEntries.size < 2) continue
            multiDrinkDays += 1
            val sorted = dayEntries.sortedBy { it.entry.consumedAt }
            for (index in 1 until sorted.size) {
                val gap = Duration.between(sorted[index - 1].entry.consumedAt, sorted[index].entry.consumedAt)
                    .toMinutes()
                    .toInt()
                    .coerceAtLeast(0)
                spacingMinutes += gap
            }
        }
        val medianDrinkSpacing = if (multiDrinkDays >= MIN_MULTI_DRINK_DAYS &&
            spacingMinutes.size >= MIN_DRINK_SPACING_PAIRS
        ) {
            medianInt(spacingMinutes.sorted())
        } else {
            null
        }

        val timeOfDay = if (drinkCount >= MIN_DRINK_TOD_ITEMS) {
            val shares = allocatePercentages(listOf(morningDrinks, afternoonDrinks, eveningDrinks))
            DrinkTimeOfDayDistribution(
                morningPercent = shares[0],
                afternoonPercent = shares[1],
                eveningPercent = shares[2]
            )
        } else {
            null
        }

        return FoodDrinkCadenceSignal(
            foodCount = foodCount,
            drinkCount = drinkCount,
            daysWithDrinks = drinkDates.size,
            avgDrinksPerActiveDay = avgDrinksPerActiveDay,
            medianDrinkSpacingMinutes = medianDrinkSpacing,
            drinkTimeOfDay = timeOfDay
        )
    }
}
