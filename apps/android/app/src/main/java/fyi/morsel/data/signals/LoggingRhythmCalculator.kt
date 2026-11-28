package fyi.morsel.data.signals

import java.time.LocalDate
import kotlin.math.roundToInt

internal object LoggingRhythmCalculator {
    fun calculate(calendarEntries: List<ProjectedEntry>, windowDays: Int, today: LocalDate): LoggingRhythmSignal? {
        if (calendarEntries.isEmpty()) return null

        val activeDates = calendarEntries.map { it.calendarDate }.toSortedSet()
        val activeDays = activeDates.size
        val activeDayPercent = (activeDays * 100.0 / windowDays).roundToInt().coerceIn(0, 100)

        // Current run ends on today, or yesterday if nothing is logged yet today.
        val runAnchor = when {
            today in activeDates -> today
            today.minusDays(1) in activeDates -> today.minusDays(1)
            else -> null
        }
        var currentRun = 0
        if (runAnchor != null) {
            var cursor: LocalDate = runAnchor
            while (cursor in activeDates) {
                currentRun += 1
                cursor = cursor.minusDays(1)
            }
        }

        // Longest consecutive run in window.
        var longestRun = 0
        var running = 0
        var previousDate: LocalDate? = null
        for (date in activeDates) {
            running = if (previousDate != null && date == previousDate.plusDays(1)) running + 1 else 1
            if (running > longestRun) longestRun = running
            previousDate = date
        }

        // Longest unlogged gap strictly between the user's first logged day in the window and today.
        val firstLoggedDate = activeDates.first()
        var longestGap = 0
        var currentGap = 0
        var gapCursor = firstLoggedDate.plusDays(1)
        while (gapCursor.isBefore(today)) {
            if (gapCursor in activeDates) {
                currentGap = 0
            } else {
                currentGap += 1
                if (currentGap > longestGap) longestGap = currentGap
            }
            gapCursor = gapCursor.plusDays(1)
        }

        val totalEntries = calendarEntries.size
        val totalItems = calendarEntries.sumOf { it.entry.items.size }
        val entriesWithPhoto = calendarEntries.count { projected ->
            projected.entry.items.any { it.photos.isNotEmpty() }
        }
        val photoRatePercent = (entriesWithPhoto * 100.0 / totalEntries).roundToInt().coerceIn(0, 100)

        return LoggingRhythmSignal(
            activeDays = activeDays,
            windowDays = windowDays,
            activeDayPercent = activeDayPercent,
            currentRunDays = currentRun,
            longestRunInWindowDays = longestRun,
            longestGapDays = longestGap,
            totalEntries = totalEntries,
            totalItems = totalItems,
            avgEntriesPerActiveDay = totalEntries.toFloat() / activeDays,
            avgItemsPerActiveDay = totalItems.toFloat() / activeDays,
            photoRatePercent = photoRatePercent
        )
    }
}
