package fyi.morsel.data.signals

import fyi.morsel.data.EntrySlot
import fyi.morsel.data.PlaceKey
import fyi.morsel.data.Preparation
import fyi.morsel.data.balance.PlateSection
import java.time.Instant
import java.time.LocalDate

/**
 * Time-range query bounds for fetching entries and action events for a Signals window.
 * Entry bounds include a 1-day buffer on each side so logical 04:00 day boundaries are covered cleanly.
 */
data class SignalsQueryBounds(
    val windowStartDate: LocalDate,
    val windowEndDate: LocalDate,
    val entryStartInclusive: Instant,
    val entryEndInclusive: Instant,
    val eventStartInclusive: Instant,
    val eventEndInclusive: Instant,
    val entryStartDate: LocalDate = windowStartDate.minusDays(1),
    val entryEndDate: LocalDate = windowEndDate.plusDays(1)
)

/**
 * Complete deterministic Signals computation for a selected date window.
 * Held in RAM only (never persisted to disk or `SavedStateHandle`).
 */
data class SignalsSnapshot(
    val windowDays: Int,
    val windowStartDate: LocalDate,
    val windowEndDate: LocalDate,
    val hasAnyLoggedEntries: Boolean,
    val actionCollectionEnabled: Boolean,
    val hasActionEventsInWindow: Boolean,
    val mealTimingConsistency: MealTimingConsistencySignal?,
    val dailyEatingWindow: DailyEatingWindowSignal?,
    val loggingRhythm: LoggingRhythmSignal?,
    val foodDrinkCadence: FoodDrinkCadenceSignal?,
    val placesHabits: PlacesHabitsSignal?,
    val loggingHabits: LoggingHabitsSignal?,
    val mealBalance: MealBalanceSignal? = null
)

data class MealBalanceSignal(
    val activeFoodDays: Int,
    val balancedDays: Int,
    val mainMealsEvaluated: Int,
    val balancedMainMeals: Int,
    val balancedMealsPercent: Int?,
    val avgVegShare: Float,
    val avgFruitShare: Float,
    val avgWholeGrainShare: Float,
    val avgProteinShare: Float,
    val mostOftenMissingSection: PlateSection?,
    val mostOftenMissingSlot: EntrySlot?,
    val strongestSlot: EntrySlot?,
    val strongestSlotPercent: Int?
)

enum class ConsistencyBand {
    VERY_CONSISTENT,
    CONSISTENT,
    SOMEWHAT_VARIABLE,
    IRREGULAR
}

data class MealSlotTimingSignal(
    val slot: EntrySlot,
    val sampleDays: Int,
    val medianMinuteOfDay: Int,
    val madMinutes: Int,
    val q1MinuteOfDay: Int,
    val q3MinuteOfDay: Int,
    val slotScore: Int
)

/**
 * Sample-weighted weekend minus weekday median meal-time shift in minutes.
 * Positive means weekends trend later; negative means weekends trend earlier.
 */
data class WeekdayWeekendDrift(val driftMinutes: Int, val isSignificant: Boolean)

data class MealTimingConsistencySignal(
    val overallScore: Int,
    val band: ConsistencyBand,
    val slots: List<MealSlotTimingSignal>,
    val weekdayWeekendDrift: WeekdayWeekendDrift?
)

data class DailyEatingWindowSignal(
    val qualifyingDays: Int,
    val foodActiveDays: Int,
    val medianFirstFoodMinute: Int,
    val medianLastFoodMinute: Int,
    val medianWindowMinutes: Int,
    val medianOvernightGapMinutes: Int,
    val lateNightFoodDays: Int,
    val lateNightHour: Int
)

data class LoggingRhythmSignal(
    val activeDays: Int,
    val windowDays: Int,
    val activeDayPercent: Int,
    val currentRunDays: Int,
    val longestRunInWindowDays: Int,
    val longestGapDays: Int,
    val totalEntries: Int,
    val totalItems: Int,
    val avgEntriesPerActiveDay: Float,
    val avgItemsPerActiveDay: Float,
    val photoRatePercent: Int
)

data class DrinkTimeOfDayDistribution(val morningPercent: Int, val afternoonPercent: Int, val eveningPercent: Int)

data class FoodDrinkCadenceSignal(
    val foodCount: Int,
    val drinkCount: Int,
    val daysWithDrinks: Int,
    val avgDrinksPerActiveDay: Float,
    val medianDrinkSpacingMinutes: Int?,
    val drinkTimeOfDay: DrinkTimeOfDayDistribution?
)

data class PlaceHabitSummary(
    val placeKey: PlaceKey,
    val displayLabel: String,
    val count: Int,
    val shareOfTaggedPercent: Int
)

data class PrimaryPlaceSplit(
    val label: String,
    val isHome: Boolean,
    val primaryCount: Int,
    val otherCount: Int,
    val primaryPercent: Int,
    val otherPercent: Int
)

data class PreparationShare(val preparation: Preparation, val count: Int, val sharePercent: Int)

data class PlacesHabitsSignal(
    val totalEntries: Int,
    val taggedEntryCount: Int,
    val taggedPercent: Int,
    val topPlaces: List<PlaceHabitSummary>,
    val primaryPlaceSplit: PrimaryPlaceSplit?,
    val preparationMix: List<PreparationShare>
)

data class LogTimelinessSummary(
    val sampleCount: Int,
    val medianLogDelayMinutes: Int,
    val inTheMomentPercent: Int,
    val retroactivePercent: Int,
    val fromActionEvents: Boolean
)

data class CaptureFlowMix(
    val totalCount: Int,
    val cameraFirstPercent: Int,
    val textFirstPercent: Int,
    val notificationDeepLinkPercent: Int
)

data class EditUndoSummary(val editedCount: Int, val deletedCount: Int, val deleteUndoneCount: Int)

data class ReminderResponsivenessSummary(
    val remindersFired: Int,
    val remindersTapped: Int,
    val loggedFromReminder: Int,
    val remindersAutoSuppressed: Int
)

data class AiAssistSummary(
    val prefillsGenerated: Int,
    val acceptedUnchangedCount: Int,
    val editedCount: Int,
    val clearedCount: Int,
    val cancelledCount: Int,
    val keptPercent: Int?,
    val medianLatencyMs: Long?,
    val typeSuggestionsAccepted: Int,
    val typeSuggestionsDismissed: Int
)

data class LoggingHabitsSignal(
    val timeliness: LogTimelinessSummary?,
    val captureFlowMix: CaptureFlowMix?,
    val editUndo: EditUndoSummary?,
    val reminderResponsiveness: ReminderResponsivenessSummary?,
    val aiAssist: AiAssistSummary?,
    val hasEnabledReminders: Boolean
)
