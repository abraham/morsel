package fyi.morsel.data

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

enum class WeekSlotSeedSource {
    EXISTING_TARGET_PLAN,
    PREVIOUS_WEEK_LOGGED,
    PREVIOUS_WEEK_PLANNED,
    PREVIOUS_WEEK_INFERRED,
    USER_EDITED,
    EMPTY
}

data class WeekSlotDraft(
    val date: LocalDate,
    val slot: EntrySlot,
    val items: List<PlannedItemInput> = emptyList(),
    val plannedTime: LocalTime? = null,
    val source: WeekSlotSeedSource = WeekSlotSeedSource.EMPTY
) {
    val isEmpty: Boolean
        get() = items.isEmpty()
}

data class WeekDayDraft(val date: LocalDate, val isEditable: Boolean, val slots: Map<EntrySlot, WeekSlotDraft>) {
    val populatedSlotCount: Int
        get() = slots.values.count { !it.isEmpty }
}

data class WeekPlanDraft(val targetWeekStart: LocalDate, val sourceWeeksBack: Int?, val days: List<WeekDayDraft>) {
    val targetWeekEnd: LocalDate
        get() = targetWeekStart.plusDays((DAYS_IN_WEEK - 1).toLong())

    val editablePopulatedSlots: List<WeekSlotDraft>
        get() = days
            .filter { it.isEditable }
            .flatMap { day -> EntrySlot.entries.mapNotNull { slot -> day.slots[slot]?.takeIf { !it.isEmpty } } }

    companion object {
        const val DAYS_IN_WEEK = 7
    }
}

data class WeekPlanSaveResult(
    val batchId: String,
    val savedCount: Int,
    val removedCount: Int,
    val previousPlans: List<PlannedEntry>
)

/**
 * Pure-Kotlin deterministic builder that seeds an editable 7-day [WeekPlanDraft] from the user's
 * existing target-week plans and previous-week logged/planned history. Zero Android dependencies.
 */
object NextWeekPlanSeedBuilder {
    private const val DAYS_IN_WEEK = 7
    private const val MINUTES_PER_HOUR = 60

    // Main entry slot fallback windows matching MealTimingConsistencyCalculator (4:00 AM–11:00 PM).
    private val MAIN_SLOT_WINDOWS: List<Pair<EntrySlot, IntRange>> = listOf(
        EntrySlot.BREAKFAST to (240..659),
        EntrySlot.LUNCH to (660..929),
        EntrySlot.DINNER to (930..1379)
    )

    fun weekStart(date: LocalDate, firstDayOfWeek: DayOfWeek): LocalDate {
        val offset = (date.dayOfWeek.value - firstDayOfWeek.value + DAYS_IN_WEEK) % DAYS_IN_WEEK
        return date.minusDays(offset.toLong())
    }

    fun defaultTargetWeekStart(today: LocalDate, firstDayOfWeek: DayOfWeek): LocalDate =
        weekStart(today, firstDayOfWeek).plusWeeks(1)

    fun build(
        targetWeekStart: LocalDate,
        today: LocalDate,
        zoneId: ZoneId,
        loggedEntries: List<LogEntry>,
        plannedEntries: List<PlannedEntry>,
        sourceWeeksBack: Int? = 1,
        preserveExistingTargetPlans: Boolean = sourceWeeksBack != null
    ): WeekPlanDraft {
        require(sourceWeeksBack == null || sourceWeeksBack >= 1) {
            "sourceWeeksBack must be null or >= 1 (got $sourceWeeksBack)"
        }

        val activeTargetPlansByKey: Map<Pair<LocalDate, EntrySlot>, PlannedEntry> = plannedEntries
            .filter { it.status == PlannedEntryStatus.PLANNED }
            .sortedWith(compareBy<PlannedEntry> { it.effectiveTime }.thenBy { it.createdAt }.thenBy { it.id })
            .associateBy { it.plannedDate to it.slot }

        val loggedByDateAndSlot = HashMap<Pair<LocalDate, EntrySlot>, LogEntry>()
        val unslottedFoodByDate = HashMap<LocalDate, MutableList<LogEntry>>()
        for (entry in loggedEntries.sortedWith(compareBy<LogEntry> { it.consumedAt }.thenBy { it.id })) {
            val localDate = entry.consumedAt.atZone(zoneId).toLocalDate()
            val explicitSlot = entry.slot
            if (explicitSlot != null) {
                loggedByDateAndSlot.putIfAbsent(localDate to explicitSlot, entry)
            } else if (entry.items.any { it.type == ItemType.FOOD }) {
                unslottedFoodByDate.getOrPut(localDate) { ArrayList() }.add(entry)
            }
        }

        // Source-week planned entries: keep PLANNED or LOGGED (preferring PLANNED over LOGGED if both exist);
        // explicitly exclude SKIPPED plans so skipped meals are never blindly carried forward.
        val sourcePlansByKey = HashMap<Pair<LocalDate, EntrySlot>, PlannedEntry>()
        for (
        plan in plannedEntries
            .filter { it.status == PlannedEntryStatus.PLANNED || it.status == PlannedEntryStatus.LOGGED }
            .sortedWith(
                compareBy<PlannedEntry> { if (it.status == PlannedEntryStatus.PLANNED) 0 else 1 }
                    .thenBy { it.effectiveTime }
                    .thenBy { it.createdAt }
                    .thenBy { it.id }
            )
        ) {
            sourcePlansByKey.putIfAbsent(plan.plannedDate to plan.slot, plan)
        }

        val days = (0 until DAYS_IN_WEEK).map { dayOffset ->
            val targetDate = targetWeekStart.plusDays(dayOffset.toLong())
            val isEditable = !targetDate.isBefore(today)
            val sourceDate = sourceWeeksBack?.let { targetDate.minusWeeks(it.toLong()) }
            val inferredByMainSlot = sourceDate?.let { date ->
                inferMainSlotsFromUnslotted(unslottedFoodByDate[date].orEmpty(), zoneId)
            }.orEmpty()

            val slots = LinkedHashMap<EntrySlot, WeekSlotDraft>(EntrySlot.entries.size)
            for (slot in EntrySlot.entries) {
                val draft = if (!isEditable) {
                    // Past days in the current week are non-editable; show empty/read-only placeholder.
                    WeekSlotDraft(date = targetDate, slot = slot)
                } else {
                    resolveSlotDraft(
                        targetDate = targetDate,
                        sourceDate = sourceDate,
                        slot = slot,
                        preserveExistingTargetPlans = preserveExistingTargetPlans,
                        activeTargetPlansByKey = activeTargetPlansByKey,
                        loggedByDateAndSlot = loggedByDateAndSlot,
                        sourcePlansByKey = sourcePlansByKey,
                        inferredByMainSlot = inferredByMainSlot
                    )
                }
                slots[slot] = draft
            }

            WeekDayDraft(date = targetDate, isEditable = isEditable, slots = slots)
        }

        return WeekPlanDraft(
            targetWeekStart = targetWeekStart,
            sourceWeeksBack = sourceWeeksBack,
            days = days
        )
    }

    private fun resolveSlotDraft(
        targetDate: LocalDate,
        sourceDate: LocalDate?,
        slot: EntrySlot,
        preserveExistingTargetPlans: Boolean,
        activeTargetPlansByKey: Map<Pair<LocalDate, EntrySlot>, PlannedEntry>,
        loggedByDateAndSlot: Map<Pair<LocalDate, EntrySlot>, LogEntry>,
        sourcePlansByKey: Map<Pair<LocalDate, EntrySlot>, PlannedEntry>,
        inferredByMainSlot: Map<EntrySlot, LogEntry>
    ): WeekSlotDraft {
        // Priority 1: Preserve existing active PLANNED entry already scheduled for targetDate.
        if (preserveExistingTargetPlans) {
            activeTargetPlansByKey[targetDate to slot]?.let { existingTarget ->
                val items = existingTarget.items
                    .sortedBy { it.position }
                    .map { PlannedItemInput(type = it.type, description = it.description.trim()) }
                    .filter { it.description.isNotEmpty() }
                if (items.isNotEmpty()) {
                    return WeekSlotDraft(
                        date = targetDate,
                        slot = slot,
                        items = items,
                        plannedTime = existingTarget.plannedTime,
                        source = WeekSlotSeedSource.EXISTING_TARGET_PLAN
                    )
                }
            }
        }

        if (sourceDate == null) {
            return WeekSlotDraft(date = targetDate, slot = slot)
        }

        // Priority 2: Logged entry on sourceDate with explicit entry.slot == slot.
        loggedByDateAndSlot[sourceDate to slot]?.let { logged ->
            val items = logged.items
                .sortedBy { it.position }
                .map { PlannedItemInput(type = it.type, description = it.description.trim()) }
                .filter { it.description.isNotEmpty() }
            if (items.isNotEmpty()) {
                return WeekSlotDraft(
                    date = targetDate,
                    slot = slot,
                    items = items,
                    plannedTime = null,
                    source = WeekSlotSeedSource.PREVIOUS_WEEK_LOGGED
                )
            }
        }

        // Priority 3: Active or logged PlannedEntry on sourceDate (never SKIPPED).
        sourcePlansByKey[sourceDate to slot]?.let { priorPlan ->
            val items = priorPlan.items
                .sortedBy { it.position }
                .map { PlannedItemInput(type = it.type, description = it.description.trim()) }
                .filter { it.description.isNotEmpty() }
            if (items.isNotEmpty()) {
                return WeekSlotDraft(
                    date = targetDate,
                    slot = slot,
                    items = items,
                    plannedTime = priorPlan.plannedTime,
                    source = WeekSlotSeedSource.PREVIOUS_WEEK_PLANNED
                )
            }
        }

        // Priority 4: Unslotted FOOD-containing logged entry inferred into a main entry slot window.
        inferredByMainSlot[slot]?.let { inferred ->
            val items = inferred.items
                .sortedBy { it.position }
                .map { PlannedItemInput(type = it.type, description = it.description.trim()) }
                .filter { it.description.isNotEmpty() }
            if (items.isNotEmpty()) {
                return WeekSlotDraft(
                    date = targetDate,
                    slot = slot,
                    items = items,
                    plannedTime = null,
                    source = WeekSlotSeedSource.PREVIOUS_WEEK_INFERRED
                )
            }
        }

        // Priority 5: Empty slot.
        return WeekSlotDraft(date = targetDate, slot = slot)
    }

    private fun inferMainSlotsFromUnslotted(entries: List<LogEntry>, zoneId: ZoneId): Map<EntrySlot, LogEntry> {
        if (entries.isEmpty()) return emptyMap()
        val inferred = LinkedHashMap<EntrySlot, LogEntry>()
        for (entry in entries) {
            val localTime = entry.consumedAt.atZone(zoneId).toLocalTime()
            val minuteOfDay = localTime.hour * MINUTES_PER_HOUR + localTime.minute
            val matchedSlot = MAIN_SLOT_WINDOWS.firstOrNull { (_, range) -> minuteOfDay in range }?.first ?: continue
            inferred.putIfAbsent(matchedSlot, entry)
        }
        return inferred
    }
}
