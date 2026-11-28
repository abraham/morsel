package fyi.morsel.data.signals

import fyi.morsel.data.EntrySlot
import fyi.morsel.data.balance.DayBalanceTier
import fyi.morsel.data.balance.MealBalanceCalculator
import fyi.morsel.data.balance.MealBalanceOverrides
import fyi.morsel.data.balance.MealBalanceParser
import fyi.morsel.data.balance.PlateSection
import fyi.morsel.data.balance.SlotBalanceStatus
import kotlin.math.roundToInt

/**
 * Pure-Kotlin deterministic calculator for the Signals Meal Balance card over a date window.
 * Requires at least [MIN_FOOD_DAYS] active food days in the window before surfacing metrics.
 */
internal object MealBalanceSignalCalculator {
    const val MIN_FOOD_DAYS = 3
    private const val MIN_SLOT_SAMPLES = 3
    private val MAIN_MEAL_SLOTS = setOf(EntrySlot.BREAKFAST, EntrySlot.LUNCH, EntrySlot.DINNER)

    fun calculate(
        calendarEntries: List<ProjectedEntry>,
        parser: MealBalanceParser = MealBalanceParser(),
        overrides: MealBalanceOverrides = MealBalanceOverrides()
    ): MealBalanceSignal? {
        val entriesByDate = calendarEntries.groupBy { it.calendarDate }
        val foodDays = entriesByDate.filterValues { dayList -> dayList.any { it.entry.hasFood } }
        if (foodDays.size < MIN_FOOD_DAYS) return null

        var balancedDays = 0
        var mainMealsEvaluated = 0
        var balancedMainMeals = 0

        var vegShareSum = 0.0
        var fruitShareSum = 0.0
        var grainShareSum = 0.0
        var proteinShareSum = 0.0
        var coreDaysCount = 0

        val missingSectionCounts = LinkedHashMap<PlateSection, Int>()
        val missingBySectionAndSlot = LinkedHashMap<Pair<PlateSection, EntrySlot>, Int>()
        val slotTotalCounts = LinkedHashMap<EntrySlot, Int>()
        val slotBalancedCounts = LinkedHashMap<EntrySlot, Int>()

        for ((date, dayProjected) in foodDays) {
            val summary = MealBalanceCalculator.evaluateDayEntries(
                date = date,
                dayEntries = dayProjected.map { it.entry },
                parser = parser,
                overrides = overrides
            )
            if (summary.tier == DayBalanceTier.BALANCED) {
                balancedDays += 1
            }
            mainMealsEvaluated += summary.loggedMainMeals
            balancedMainMeals += summary.balancedMainMeals

            if (summary.totalCoreUnits > 0) {
                vegShareSum += summary.vegShare
                fruitShareSum += summary.fruitShare
                grainShareSum += summary.wholeGrainShare
                proteinShareSum += summary.proteinShare
                coreDaysCount += 1
            }

            for (slotSummary in summary.slotSummaries) {
                val slot = slotSummary.slot ?: continue
                if (slot !in MAIN_MEAL_SLOTS) continue
                slotTotalCounts[slot] = (slotTotalCounts[slot] ?: 0) + 1
                if (slotSummary.status == SlotBalanceStatus.BALANCED) {
                    slotBalancedCounts[slot] = (slotBalancedCounts[slot] ?: 0) + 1
                }
                for (missing in slotSummary.missingSections) {
                    missingSectionCounts[missing] = (missingSectionCounts[missing] ?: 0) + 1
                    val key = missing to slot
                    missingBySectionAndSlot[key] = (missingBySectionAndSlot[key] ?: 0) + 1
                }
            }
        }

        val balancedMealsPercent = if (mainMealsEvaluated > 0) {
            (balancedMainMeals * 100.0 / mainMealsEvaluated).roundToInt().coerceIn(0, 100)
        } else {
            null
        }

        val avgVeg = if (coreDaysCount > 0) (vegShareSum / coreDaysCount).toFloat() else 0f
        val avgFruit = if (coreDaysCount > 0) (fruitShareSum / coreDaysCount).toFloat() else 0f
        val avgGrain = if (coreDaysCount > 0) (grainShareSum / coreDaysCount).toFloat() else 0f
        val avgProtein = if (coreDaysCount > 0) (proteinShareSum / coreDaysCount).toFloat() else 0f

        val mostOftenMissingSection = missingSectionCounts.entries
            .maxWithOrNull(compareBy<Map.Entry<PlateSection, Int>> { it.value }.thenByDescending { it.key.ordinal })
            ?.key
        val mostOftenMissingSlot = if (mostOftenMissingSection != null) {
            missingBySectionAndSlot.entries
                .filter { it.key.first == mostOftenMissingSection }
                .maxWithOrNull(compareBy<Map.Entry<Pair<PlateSection, EntrySlot>, Int>> { it.value })
                ?.key
                ?.second
        } else {
            null
        }

        val strongestEntry = slotTotalCounts.entries
            .filter { it.value >= MIN_SLOT_SAMPLES }
            .map { (slot, total) ->
                val balanced = slotBalancedCounts[slot] ?: 0
                val pct = (balanced * 100.0 / total).roundToInt().coerceIn(0, 100)
                Triple(slot, pct, total)
            }
            .maxWithOrNull(compareBy<Triple<EntrySlot, Int, Int>> { it.second }.thenBy { it.third })

        return MealBalanceSignal(
            activeFoodDays = foodDays.size,
            balancedDays = balancedDays,
            mainMealsEvaluated = mainMealsEvaluated,
            balancedMainMeals = balancedMainMeals,
            balancedMealsPercent = balancedMealsPercent,
            avgVegShare = avgVeg,
            avgFruitShare = avgFruit,
            avgWholeGrainShare = avgGrain,
            avgProteinShare = avgProtein,
            mostOftenMissingSection = mostOftenMissingSection,
            mostOftenMissingSlot = mostOftenMissingSlot,
            strongestSlot = strongestEntry?.first,
            strongestSlotPercent = strongestEntry?.second
        )
    }
}
