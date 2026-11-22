package fyi.morsel.data.signals

internal object DailyEatingWindowCalculator {
    private const val MIN_EATING_WINDOW_DAYS: Int = 3

    fun calculate(logicalEntries: List<ProjectedEntry>, lateNightHour: Int): DailyEatingWindowSignal? {
        val foodByLogicalDay = logicalEntries
            .filter { it.entry.hasFood }
            .groupBy { it.logicalDate }
        if (foodByLogicalDay.isEmpty()) return null

        val lateNightThresholdMinute = lateNightHour * 60
        val lateNightFoodDays = foodByLogicalDay.values.count { dayEntries ->
            dayEntries.any { it.logicalMinute >= lateNightThresholdMinute }
        }

        val firstMinutes = ArrayList<Int>()
        val lastMinutes = ArrayList<Int>()
        val spans = ArrayList<Int>()

        for (dayEntries in foodByLogicalDay.values) {
            if (dayEntries.map { it.entry.consumedAt }.distinct().size < 2) continue
            val first = dayEntries.minOf { it.logicalMinute }
            val last = dayEntries.maxOf { it.logicalMinute }
            firstMinutes += first
            lastMinutes += last
            spans += (last - first).coerceAtLeast(0)
        }

        if (spans.size < MIN_EATING_WINDOW_DAYS) return null

        val medianFirst = medianInt(firstMinutes.sorted())
        val medianLast = medianInt(lastMinutes.sorted())
        val medianSpan = medianInt(spans.sorted())
        val overnightGap = (MINUTES_PER_DAY - medianSpan).coerceAtLeast(0)

        return DailyEatingWindowSignal(
            qualifyingDays = spans.size,
            foodActiveDays = foodByLogicalDay.size,
            medianFirstFoodMinute = medianFirst,
            medianLastFoodMinute = medianLast,
            medianWindowMinutes = medianSpan,
            medianOvernightGapMinutes = overnightGap,
            lateNightFoodDays = lateNightFoodDays,
            lateNightHour = lateNightHour
        )
    }
}
