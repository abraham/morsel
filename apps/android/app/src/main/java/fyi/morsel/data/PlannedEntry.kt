package fyi.morsel.data

import androidx.annotation.Keep
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.temporal.ChronoUnit
import java.util.UUID

@Keep
enum class PlannedEntryStatus {
    PLANNED,
    LOGGED,
    SKIPPED
}

data class PlannedEntry(
    val id: Long,
    val uuid: String,
    val batchId: String? = null,
    val plannedDate: LocalDate,
    val slot: EntrySlot,
    val plannedTime: LocalTime? = null,
    val status: PlannedEntryStatus = PlannedEntryStatus.PLANNED,
    val loggedEntryId: Long? = null,
    val loggedAsPlanned: Boolean? = null,
    val createdAt: Instant,
    val updatedAt: Instant,
    val items: List<PlannedEntryItem>
) {
    val effectiveTime: LocalTime
        get() = plannedTime ?: slot.defaultTime

    val hasFood: Boolean
        get() = items.any { it.type == ItemType.FOOD }

    val hasDrink: Boolean
        get() = items.any { it.type == ItemType.DRINK }
}

data class PlannedEntryItem(
    val id: Long,
    val plannedEntryId: Long,
    val position: Int,
    val type: ItemType = ItemType.FOOD,
    val description: String,
    val uuid: String = UUID.randomUUID().toString()
)

data class PlannedItemInput(val type: ItemType = ItemType.FOOD, val description: String)

data class PlannedBatchResult(val batchId: String, val plannedEntryIds: List<Long>)

data class LogPlannedEntryResult(val entryId: Long, val plannedEntryId: Long, val loggedAsPlanned: Boolean)

data class RecentMealSuggestion(
    val description: String,
    val type: ItemType,
    val inferredSlot: EntrySlot?,
    val displayTitle: String = description,
    val isFavorite: Boolean = false,
    val isSaved: Boolean = false
)

sealed interface PlannedScheduleSpec {
    data class SingleDay(val date: LocalDate) : PlannedScheduleSpec

    data class Span(val startDate: LocalDate, val dayCount: Int) : PlannedScheduleSpec

    data class Weekdays(val startDate: LocalDate, val daysOfWeek: Set<DayOfWeek>, val weekCount: Int) :
        PlannedScheduleSpec
}

object PlannedEntryScheduleCalculator {
    const val MAX_BATCH_DATES = 30
    const val MAX_WEEK_COUNT = 4
    private const val DAYS_PER_WEEK = 7
    private const val NEXT_DAYS_GRACE_HOURS = 1L

    /**
     * Materializes the sorted, deduplicated list of civil [LocalDate]s for [spec], capped at [MAX_BATCH_DATES].
     */
    fun resolveDates(spec: PlannedScheduleSpec): List<LocalDate> = when (spec) {
        is PlannedScheduleSpec.SingleDay -> listOf(spec.date)

        is PlannedScheduleSpec.Span -> {
            require(spec.dayCount in 1..MAX_BATCH_DATES) {
                "Span dayCount must be in 1..$MAX_BATCH_DATES (got ${spec.dayCount})"
            }
            List(spec.dayCount) { offset -> spec.startDate.plusDays(offset.toLong()) }
        }

        is PlannedScheduleSpec.Weekdays -> {
            require(spec.daysOfWeek.isNotEmpty()) { "At least one day of week must be selected" }
            require(spec.weekCount in 1..MAX_WEEK_COUNT) {
                "Weekdays weekCount must be in 1..$MAX_WEEK_COUNT (got ${spec.weekCount})"
            }
            val totalDays = spec.weekCount * DAYS_PER_WEEK
            buildList {
                for (offset in 0 until totalDays) {
                    val candidate = spec.startDate.plusDays(offset.toLong())
                    if (candidate.dayOfWeek in spec.daysOfWeek) {
                        add(candidate)
                        if (size >= MAX_BATCH_DATES) break
                    }
                }
            }
        }
    }

    /**
     * Resolves the default start date for relative "next N days" planning: starts today if the current local time is
     * before or within 1 hour of [slotTime] (falling back to [EntrySlot.defaultTime]), otherwise tomorrow.
     */
    fun defaultStartDateForNextDays(slot: EntrySlot, slotTime: LocalTime?, now: LocalDateTime): LocalDate {
        val targetTime = (slotTime ?: slot.defaultTime).truncatedTo(ChronoUnit.MINUTES)
        val today = now.toLocalDate()
        val cutoff = today.atTime(targetTime).plusHours(NEXT_DAYS_GRACE_HOURS)
        return if (!now.isAfter(cutoff)) today else today.plusDays(1)
    }

    /**
     * Returns true when [loggedItems] match [plannedItems] in count, order, item type, and case-insensitive trimmed
     * description.
     */
    fun matchesPlannedItems(plannedItems: List<PlannedEntryItem>, loggedItems: List<NewItemInput>): Boolean {
        val sortedPlanned = plannedItems.sortedBy { it.position }
        if (sortedPlanned.size != loggedItems.size) return false
        return sortedPlanned.zip(loggedItems).all { (planned, logged) ->
            planned.type == logged.type &&
                planned.description.trim().equals(logged.description.trim(), ignoreCase = true)
        }
    }
}
