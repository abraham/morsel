package fyi.morsel.data.signals

import fyi.morsel.data.EntrySlot
import fyi.morsel.data.notifications.MealReminderSchedule
import fyi.morsel.data.notifications.MealReminderSlot
import java.time.DayOfWeek
import java.time.LocalDate
import kotlin.math.abs
import kotlin.math.roundToInt

internal object MealTimingConsistencyCalculator {
    private const val MIN_SLOT_DAYS: Int = 3
    private const val MIN_DRIFT_BUCKET_SAMPLES: Int = 2
    private const val SIGNIFICANT_DRIFT_MINUTES: Int = 15
    private const val REMINDER_ANCHOR_HALF_WINDOW_MINUTES: Int = 150
    private const val PERFECT_MAD_MINUTES: Int = 10
    private const val MAD_SCORE_SPAN: Double = 110.0

    private val MAIN_MEAL_SLOTS: List<EntrySlot> = listOf(
        EntrySlot.BREAKFAST,
        EntrySlot.LUNCH,
        EntrySlot.DINNER
    )

    private val MAIN_REMINDER_SLOTS: List<Pair<MealReminderSlot, EntrySlot>> = listOf(
        MealReminderSlot.BREAKFAST to EntrySlot.BREAKFAST,
        MealReminderSlot.LUNCH to EntrySlot.LUNCH,
        MealReminderSlot.DINNER to EntrySlot.DINNER
    )

    private val DEFAULT_MEAL_WINDOWS: Map<EntrySlot, IntRange> = mapOf(
        EntrySlot.BREAKFAST to (240..659),
        EntrySlot.LUNCH to (660..929),
        EntrySlot.DINNER to (930..1379)
    )

    private val WEEKEND_DAYS: Set<DayOfWeek> = setOf(DayOfWeek.SATURDAY, DayOfWeek.SUNDAY)

    fun calculate(
        logicalEntries: List<ProjectedEntry>,
        reminderSchedule: MealReminderSchedule
    ): MealTimingConsistencySignal? {
        val foodEntries = logicalEntries.filter { it.entry.hasFood }
        if (foodEntries.isEmpty()) return null

        val enabledAnchors = MAIN_REMINDER_SLOTS.mapNotNull { (reminderSlot, entrySlot) ->
            val config = reminderSchedule.configFor(reminderSlot)
            if (config.enabled) {
                val rawMinute = config.time.hour * 60 + config.time.minute
                val anchorMinute = if (config.time.hour < DAY_ROLLOVER_HOUR) {
                    rawMinute + MINUTES_PER_DAY
                } else {
                    rawMinute
                }
                entrySlot to anchorMinute
            } else {
                null
            }
        }
        val enabledSlotSet = enabledAnchors.map { it.first }.toSet()

        // Map of (slot, logicalDate) -> earliest logicalMinute on that day.
        val earliestBySlotAndDay = HashMap<Pair<EntrySlot, LocalDate>, Int>()
        for (projected in foodEntries) {
            val slot = assignMealSlot(projected, enabledAnchors, enabledSlotSet) ?: continue
            val key = slot to projected.logicalDate
            val existing = earliestBySlotAndDay[key]
            if (existing == null || projected.logicalMinute < existing) {
                earliestBySlotAndDay[key] = projected.logicalMinute
            }
        }

        val activeSlots = ArrayList<MealSlotTimingSignal>()
        val driftComponents = ArrayList<Pair<Int, Int>>() // (driftMinutes, sampleWeight)

        for (slot in MAIN_MEAL_SLOTS) {
            val daySamples = earliestBySlotAndDay.entries
                .filter { it.key.first == slot }
                .map { it.key.second to it.value }
            if (daySamples.size < MIN_SLOT_DAYS) continue

            val sortedMinutes = daySamples.map { it.second }.sorted()
            val median = medianInt(sortedMinutes)
            val mad = madInt(sortedMinutes, median)
            val (q1, q3) = quartilesInt(sortedMinutes)
            val score = computeSlotScore(mad)
            activeSlots += MealSlotTimingSignal(
                slot = slot,
                sampleDays = daySamples.size,
                medianMinuteOfDay = median,
                madMinutes = mad,
                q1MinuteOfDay = q1,
                q3MinuteOfDay = q3,
                slotScore = score
            )

            val weekdayMinutes = daySamples.filter { it.first.dayOfWeek !in WEEKEND_DAYS }.map { it.second }.sorted()
            val weekendMinutes = daySamples.filter { it.first.dayOfWeek in WEEKEND_DAYS }.map { it.second }.sorted()
            if (weekdayMinutes.size >= MIN_DRIFT_BUCKET_SAMPLES && weekendMinutes.size >= MIN_DRIFT_BUCKET_SAMPLES) {
                val slotDrift = medianInt(weekendMinutes) - medianInt(weekdayMinutes)
                driftComponents += slotDrift to (weekdayMinutes.size + weekendMinutes.size)
            }
        }

        if (activeSlots.isEmpty()) return null

        val totalWeight = activeSlots.sumOf { it.sampleDays }
        val overallScore = (activeSlots.sumOf { it.slotScore.toDouble() * it.sampleDays } / totalWeight)
            .roundToInt()
            .coerceIn(0, 100)

        val drift = if (driftComponents.isNotEmpty()) {
            val driftWeight = driftComponents.sumOf { it.second }
            val weightedDrift = (driftComponents.sumOf { it.first.toDouble() * it.second } / driftWeight).roundToInt()
            WeekdayWeekendDrift(
                driftMinutes = weightedDrift,
                isSignificant = abs(weightedDrift) >= SIGNIFICANT_DRIFT_MINUTES
            )
        } else {
            null
        }

        return MealTimingConsistencySignal(
            overallScore = overallScore,
            band = consistencyBandFor(overallScore),
            slots = activeSlots,
            weekdayWeekendDrift = drift
        )
    }

    private fun assignMealSlot(
        projected: ProjectedEntry,
        enabledAnchors: List<Pair<EntrySlot, Int>>,
        enabledSlotSet: Set<EntrySlot>
    ): EntrySlot? {
        val explicit = projected.entry.slot
        if (explicit != null) {
            return if (explicit in MAIN_MEAL_SLOTS) explicit else null
        }

        // Priority 2: nearest enabled reminder anchor within +/- 2.5 hours.
        var bestSlot: EntrySlot? = null
        var bestDistance = Int.MAX_VALUE
        for ((slot, anchorMinute) in enabledAnchors) {
            val distance = abs(projected.logicalMinute - anchorMinute)
            if (distance <= REMINDER_ANCHOR_HALF_WINDOW_MINUTES && distance < bestDistance) {
                bestDistance = distance
                bestSlot = slot
            }
        }
        if (bestSlot != null) return bestSlot

        // Priority 3: default non-overlapping meal windows for slots whose reminder is disabled.
        for (slot in MAIN_MEAL_SLOTS) {
            if (slot in enabledSlotSet) continue
            val window = DEFAULT_MEAL_WINDOWS[slot] ?: continue
            if (projected.logicalMinute in window) return slot
        }
        return null
    }

    private fun computeSlotScore(madMinutes: Int): Int {
        val penalty = maxOf(0, madMinutes - PERFECT_MAD_MINUTES) / MAD_SCORE_SPAN * 100.0
        return (100.0 - penalty).roundToInt().coerceIn(0, 100)
    }

    private fun consistencyBandFor(score: Int): ConsistencyBand = when {
        score >= 85 -> ConsistencyBand.VERY_CONSISTENT
        score >= 65 -> ConsistencyBand.CONSISTENT
        score >= 40 -> ConsistencyBand.SOMEWHAT_VARIABLE
        else -> ConsistencyBand.IRREGULAR
    }
}
