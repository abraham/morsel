package fyi.morsel.data.signals

import fyi.morsel.data.LogEntry
import fyi.morsel.data.SavedPlace
import fyi.morsel.data.balance.MealBalanceOverrides
import fyi.morsel.data.balance.MealBalanceParser
import fyi.morsel.data.notifications.MealReminderSchedule
import java.time.Instant
import java.time.ZoneId

/**
 * Pure-Kotlin deterministic orchestrator for all six Signals cards.
 * Zero Android framework dependencies; safe to run on `Dispatchers.Default`.
 */
object SignalsCalculator {
    const val DAY_ROLLOVER_HOUR: Int = fyi.morsel.data.signals.DAY_ROLLOVER_HOUR

    fun queryBounds(now: Instant, zoneId: ZoneId, windowDays: Int): SignalsQueryBounds {
        val normalizedDays = SignalsPreferences.normalizeWindowDays(windowDays)
        val today = now.atZone(zoneId).toLocalDate()
        val windowStartDate = today.minusDays(normalizedDays.toLong() - 1L)
        val eventStart = windowStartDate.atStartOfDay(zoneId).toInstant()
        val endOfToday = today.plusDays(1).atStartOfDay(zoneId).toInstant().minusMillis(1)
        val eventEnd = if (now.isAfter(endOfToday)) now else endOfToday
        val entryStart = windowStartDate.minusDays(1).atStartOfDay(zoneId).toInstant()
        val entryEnd = today.plusDays(2).atStartOfDay(zoneId).toInstant().minusMillis(1)
        return SignalsQueryBounds(
            windowStartDate = windowStartDate,
            windowEndDate = today,
            entryStartInclusive = entryStart,
            entryEndInclusive = entryEnd,
            eventStartInclusive = eventStart,
            eventEndInclusive = eventEnd
        )
    }

    fun calculate(
        entries: List<LogEntry>,
        events: List<SignalEvent>,
        reminderSchedule: MealReminderSchedule,
        savedPlaces: List<SavedPlace>,
        preferences: SignalsPreferences,
        zoneId: ZoneId,
        now: Instant,
        balanceParser: MealBalanceParser = MealBalanceParser(),
        balanceOverrides: MealBalanceOverrides = MealBalanceOverrides()
    ): SignalsSnapshot {
        val normalizedPrefs = preferences.normalized()
        val today = now.atZone(zoneId).toLocalDate()
        val windowStartDate = today.minusDays(normalizedPrefs.selectedWindowDays.toLong() - 1L)
        val dateRange = windowStartDate..today

        val projectedEntries = entries.map { projectEntry(it, zoneId) }
        val calendarWindowEntries = projectedEntries.filter { it.calendarDate in dateRange }
        val logicalWindowEntries = projectedEntries.filter { it.logicalDate in dateRange }
        val eventsInWindow = events.filter { it.occurredAt.atZone(zoneId).toLocalDate() in dateRange }

        val mealTiming = MealTimingConsistencyCalculator.calculate(
            logicalEntries = logicalWindowEntries,
            reminderSchedule = reminderSchedule
        )
        val eatingWindow = DailyEatingWindowCalculator.calculate(
            logicalEntries = logicalWindowEntries,
            lateNightHour = normalizedPrefs.lateNightHour
        )
        val loggingRhythm = LoggingRhythmCalculator.calculate(
            calendarEntries = calendarWindowEntries,
            windowDays = normalizedPrefs.selectedWindowDays,
            today = today
        )
        val foodDrinkCadence = FoodDrinkCadenceCalculator.calculate(
            calendarEntries = calendarWindowEntries,
            logicalEntries = logicalWindowEntries
        )
        val placesHabits = PlacesHabitsCalculator.calculate(
            calendarEntries = calendarWindowEntries,
            savedPlaces = savedPlaces
        )
        val loggingHabits = LoggingHabitsCalculator.calculate(
            calendarEntries = calendarWindowEntries,
            eventsInWindow = eventsInWindow,
            reminderSchedule = reminderSchedule
        )
        val mealBalance = MealBalanceSignalCalculator.calculate(
            calendarEntries = calendarWindowEntries,
            parser = balanceParser,
            overrides = balanceOverrides
        )

        val hasAnyLoggedEntries = calendarWindowEntries.isNotEmpty() || logicalWindowEntries.isNotEmpty()
        return SignalsSnapshot(
            windowDays = normalizedPrefs.selectedWindowDays,
            windowStartDate = windowStartDate,
            windowEndDate = today,
            hasAnyLoggedEntries = hasAnyLoggedEntries,
            actionCollectionEnabled = normalizedPrefs.actionCollectionEnabled,
            hasActionEventsInWindow = eventsInWindow.isNotEmpty(),
            mealTimingConsistency = mealTiming,
            dailyEatingWindow = eatingWindow,
            loggingRhythm = loggingRhythm,
            foodDrinkCadence = foodDrinkCadence,
            placesHabits = placesHabits,
            loggingHabits = loggingHabits,
            mealBalance = mealBalance
        )
    }
}
