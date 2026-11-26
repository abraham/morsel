package fyi.morsel.data.goals

import fyi.morsel.data.EntrySlot
import fyi.morsel.data.ItemType
import fyi.morsel.data.LogEntry
import fyi.morsel.data.PlannedEntry
import fyi.morsel.data.PlannedEntryStatus
import fyi.morsel.data.balance.DayBalanceTier
import fyi.morsel.data.balance.MealBalanceCalculator
import fyi.morsel.data.balance.MealBalanceOverrides
import fyi.morsel.data.balance.MealBalanceParser
import fyi.morsel.data.notifications.MealReminderSchedule
import fyi.morsel.data.notifications.MealReminderSlot
import fyi.morsel.data.parser.TextNormalizer
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.time.temporal.WeekFields
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Pure-Kotlin deterministic evaluator for all six SMART [GoalCategory] types, recent period strips,
 * 28-day achievable baselines, and Signals Goals summaries. Zero Android framework dependencies.
 */
object GoalsEvaluator {
    private const val DAY_ROLLOVER_HOUR: Int = 4
    private const val MINUTES_PER_DAY: Int = 1440
    private const val WEEKLY_HISTORY_COUNT: Int = 4
    private const val DAILY_HISTORY_COUNT: Int = 7
    private const val BASELINE_DAYS: Int = 28
    private const val MIN_BASELINE_ACTIVE_DAYS: Int = 7
    private const val REMINDER_ANCHOR_HALF_WINDOW_MINUTES: Int = 150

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

    fun evaluate(
        goal: Goal,
        entries: List<LogEntry>,
        plannedEntries: List<PlannedEntry>,
        reminderSchedule: MealReminderSchedule,
        zoneId: ZoneId,
        locale: Locale,
        now: Instant,
        balanceParser: MealBalanceParser = MealBalanceParser(),
        balanceOverrides: MealBalanceOverrides = MealBalanceOverrides()
    ): GoalEvaluation {
        val today = now.atZone(zoneId).toLocalDate()
        val isCompleted = goal.isCompletedOn(today)
        val anchorDate = if (isCompleted && goal.endDate != null) goal.endDate else today
        val projectedEntries = entries.map { projectEntry(it, zoneId) }

        val periodCount = if (goal.period == GoalPeriod.WEEKLY) WEEKLY_HISTORY_COUNT else DAILY_HISTORY_COUNT
        val currentBounds = periodBoundsFor(anchorDate, goal.period, locale)

        val recentPeriods = (periodCount - 1 downTo 0).map { offset ->
            val bounds = when (goal.period) {
                GoalPeriod.WEEKLY -> {
                    val start = currentBounds.first.minusWeeks(offset.toLong())
                    start to start.plusDays(6)
                }

                GoalPeriod.DAILY -> {
                    val day = currentBounds.first.minusDays(offset.toLong())
                    day to day
                }
            }
            val isCurrent = !isCompleted && offset == 0
            evaluatePeriod(
                goal = goal,
                periodStart = bounds.first,
                periodEnd = bounds.second,
                today = today,
                isCurrentPeriod = isCurrent,
                projectedEntries = projectedEntries,
                plannedEntries = plannedEntries,
                reminderSchedule = reminderSchedule,
                balanceParser = balanceParser,
                balanceOverrides = balanceOverrides
            )
        }

        val lastPeriod = recentPeriods.last()
        val currentPeriod = if (isCompleted) {
            lastPeriod.copy(isCurrentPeriod = false, remainingDays = 0, status = GoalPeriodStatus.COMPLETED)
        } else {
            lastPeriod
        }

        return GoalEvaluation(
            goal = goal,
            isCompleted = isCompleted,
            currentPeriod = currentPeriod,
            recentPeriods = recentPeriods
        )
    }

    /**
     * Computes a realistic 28-day local baseline for a candidate goal rule so users can pick
     * achievable targets. Returns `null` when fewer than 7 active days of data exist.
     */
    fun computeBaseline(
        input: GoalInput,
        entries: List<LogEntry>,
        plannedEntries: List<PlannedEntry>,
        reminderSchedule: MealReminderSchedule,
        zoneId: ZoneId,
        now: Instant,
        balanceParser: MealBalanceParser = MealBalanceParser(),
        balanceOverrides: MealBalanceOverrides = MealBalanceOverrides()
    ): GoalBaseline? {
        val today = now.atZone(zoneId).toLocalDate()
        val start = today.minusDays(BASELINE_DAYS.toLong() - 1L)
        val projectedEntries = entries.map { projectEntry(it, zoneId) }

        val activeDays = if (input.category == GoalCategory.PLAN_ADHERENCE) {
            plannedEntries
                .filter { !it.plannedDate.isBefore(start) && !it.plannedDate.isAfter(today) }
                .map { it.plannedDate }
                .distinct()
                .size
        } else {
            projectedEntries
                .filter { !it.calendarDate.isBefore(start) && !it.calendarDate.isAfter(today) }
                .map { it.calendarDate }
                .distinct()
                .size
        }
        if (activeDays < MIN_BASELINE_ACTIVE_DAYS) return null

        val syntheticGoal = Goal(
            id = 0L,
            uuid = "00000000-0000-4000-8000-000000000000",
            title = input.title.ifBlank { "Baseline" },
            category = input.category,
            operator = input.operator,
            targetCount = input.targetCount.coerceAtLeast(1),
            targetUnit = input.targetUnit,
            period = input.period,
            preparations = input.preparations,
            slot = input.slot,
            maxDriftMinutes = input.maxDriftMinutes,
            cutoffMinute = input.cutoffMinute,
            maxWindowMinutes = input.maxWindowMinutes,
            keyword = input.keyword,
            itemTypeFilter = input.itemTypeFilter,
            requireFlag = input.requireFlag,
            startDate = start,
            endDate = today,
            status = GoalStatus.ACTIVE,
            createdAt = now,
            updatedAt = now
        )

        val totalCount = countForRange(
            goal = syntheticGoal,
            rangeStart = start,
            rangeEnd = today,
            projectedEntries = projectedEntries,
            plannedEntries = plannedEntries,
            reminderSchedule = reminderSchedule,
            balanceParser = balanceParser,
            balanceOverrides = balanceOverrides
        ).first

        val divisor = if (input.period == GoalPeriod.WEEKLY) 4f else BASELINE_DAYS.toFloat()
        return GoalBaseline(
            averagePerPeriod = totalCount / divisor,
            activeDaysSampled = activeDays
        )
    }

    /**
     * Produces a concise active-goals summary for the conditional Goals card on `SignalsScreen`.
     */
    fun summarizeForSignals(
        activeGoals: List<Goal>,
        entries: List<LogEntry>,
        plannedEntries: List<PlannedEntry>,
        reminderSchedule: MealReminderSchedule,
        zoneId: ZoneId,
        locale: Locale,
        now: Instant,
        windowStartDate: LocalDate,
        balanceParser: MealBalanceParser = MealBalanceParser(),
        balanceOverrides: MealBalanceOverrides = MealBalanceOverrides()
    ): GoalsSummarySnapshot? {
        val today = now.atZone(zoneId).toLocalDate()
        val eligible = activeGoals.filter { it.status == GoalStatus.ACTIVE && !it.isCompletedOn(today) }
        if (eligible.isEmpty()) return null

        val evaluations = eligible.map { goal ->
            evaluate(
                goal = goal,
                entries = entries,
                plannedEntries = plannedEntries,
                reminderSchedule = reminderSchedule,
                zoneId = zoneId,
                locale = locale,
                now = now,
                balanceParser = balanceParser,
                balanceOverrides = balanceOverrides
            )
        }

        val onTrackOrMet = evaluations.count { eval ->
            eval.currentPeriod.status in setOf(
                GoalPeriodStatus.ON_TRACK,
                GoalPeriodStatus.AT_LIMIT,
                GoalPeriodStatus.MET
            )
        }

        val projectedEntries = entries.map { projectEntry(it, zoneId) }
        var completedCount = 0
        var metCount = 0
        for (goal in eligible) {
            val currentBounds = periodBoundsFor(today, goal.period, locale)
            var offset = 1L
            while (true) {
                val (periodStart, periodEnd) = when (goal.period) {
                    GoalPeriod.WEEKLY -> {
                        val start = currentBounds.first.minusWeeks(offset)
                        start to start.plusDays(6)
                    }

                    GoalPeriod.DAILY -> {
                        val day = currentBounds.first.minusDays(offset)
                        day to day
                    }
                }
                if (periodEnd.isBefore(windowStartDate) || periodEnd.isBefore(goal.startDate)) break
                val periodEval = evaluatePeriod(
                    goal = goal,
                    periodStart = periodStart,
                    periodEnd = periodEnd,
                    today = today,
                    isCurrentPeriod = false,
                    projectedEntries = projectedEntries,
                    plannedEntries = plannedEntries,
                    reminderSchedule = reminderSchedule,
                    balanceParser = balanceParser,
                    balanceOverrides = balanceOverrides
                )
                when (periodEval.status) {
                    GoalPeriodStatus.MET -> {
                        completedCount += 1
                        metCount += 1
                    }

                    GoalPeriodStatus.NOT_MET -> {
                        completedCount += 1
                    }

                    else -> Unit
                }
                offset += 1L
            }
        }
        val hitRate = if (completedCount > 0) {
            (metCount * 100.0 / completedCount).roundToInt().coerceIn(0, 100)
        } else {
            null
        }

        return GoalsSummarySnapshot(
            activeGoalCount = evaluations.size,
            onTrackOrMetCount = onTrackOrMet,
            hitRatePercent = hitRate,
            goals = evaluations
        )
    }

    internal fun periodBoundsFor(date: LocalDate, period: GoalPeriod, locale: Locale): Pair<LocalDate, LocalDate> =
        when (period) {
            GoalPeriod.DAILY -> date to date

            GoalPeriod.WEEKLY -> {
                val firstDayOfWeek = WeekFields.of(locale).firstDayOfWeek
                val diff = (date.dayOfWeek.value - firstDayOfWeek.value + 7) % 7
                val weekStart = date.minusDays(diff.toLong())
                weekStart to weekStart.plusDays(6)
            }
        }

    private fun evaluatePeriod(
        goal: Goal,
        periodStart: LocalDate,
        periodEnd: LocalDate,
        today: LocalDate,
        isCurrentPeriod: Boolean,
        projectedEntries: List<ProjectedGoalEntry>,
        plannedEntries: List<PlannedEntry>,
        reminderSchedule: MealReminderSchedule,
        balanceParser: MealBalanceParser,
        balanceOverrides: MealBalanceOverrides
    ): GoalPeriodEvaluation {
        // Periods wholly before goal.startDate or after goal.endDate carry NO_DATA.
        if (periodEnd.isBefore(goal.startDate) || (goal.endDate != null && periodStart.isAfter(goal.endDate))) {
            return GoalPeriodEvaluation(
                periodStart = periodStart,
                periodEnd = periodEnd,
                actualCount = 0,
                targetCount = goal.targetCount,
                remainingDays = 0,
                isCurrentPeriod = isCurrentPeriod,
                status = GoalPeriodStatus.NO_DATA
            )
        }

        val effectiveStart = maxOf(periodStart, goal.startDate)
        val effectiveEnd = minOf(periodEnd, goal.endDate ?: periodEnd)

        val (actualCount, untaggedPreparationCount) = countForRange(
            goal = goal,
            rangeStart = effectiveStart,
            rangeEnd = effectiveEnd,
            projectedEntries = projectedEntries,
            plannedEntries = plannedEntries,
            reminderSchedule = reminderSchedule,
            balanceParser = balanceParser,
            balanceOverrides = balanceOverrides
        )

        val remainingDays = if (isCurrentPeriod && !effectiveEnd.isBefore(today)) {
            ChronoUnit.DAYS.between(today, effectiveEnd).toInt().coerceAtLeast(0)
        } else {
            0
        }

        // For AT_LEAST + DAYS, today itself may still be completed if not yet counted today.
        val possibleAdditionalDays = if (isCurrentPeriod) {
            val todayCounted = if (!today.isBefore(effectiveStart) && !today.isAfter(effectiveEnd)) {
                countForRange(
                    goal = goal,
                    rangeStart = today,
                    rangeEnd = today,
                    projectedEntries = projectedEntries,
                    plannedEntries = plannedEntries,
                    reminderSchedule = reminderSchedule,
                    balanceParser = balanceParser,
                    balanceOverrides = balanceOverrides
                ).first > 0
            } else {
                false
            }
            if (todayCounted) remainingDays else remainingDays + 1
        } else {
            0
        }

        val status = resolvePeriodStatus(
            operator = goal.operator,
            targetUnit = goal.targetUnit,
            actualCount = actualCount,
            targetCount = goal.targetCount,
            isCurrentPeriod = isCurrentPeriod,
            possibleAdditionalDays = possibleAdditionalDays
        )

        return GoalPeriodEvaluation(
            periodStart = periodStart,
            periodEnd = periodEnd,
            actualCount = actualCount,
            targetCount = goal.targetCount,
            remainingDays = remainingDays,
            isCurrentPeriod = isCurrentPeriod,
            status = status,
            untaggedPreparationCount = untaggedPreparationCount
        )
    }

    private fun resolvePeriodStatus(
        operator: GoalOperator,
        targetUnit: GoalTargetUnit,
        actualCount: Int,
        targetCount: Int,
        isCurrentPeriod: Boolean,
        possibleAdditionalDays: Int
    ): GoalPeriodStatus = when (operator) {
        GoalOperator.AT_MOST -> if (isCurrentPeriod) {
            when {
                actualCount < targetCount -> GoalPeriodStatus.ON_TRACK
                actualCount == targetCount -> GoalPeriodStatus.AT_LIMIT
                else -> GoalPeriodStatus.OVER_LIMIT
            }
        } else {
            if (actualCount <= targetCount) GoalPeriodStatus.MET else GoalPeriodStatus.NOT_MET
        }

        GoalOperator.AT_LEAST -> if (isCurrentPeriod) {
            when {
                actualCount >= targetCount -> GoalPeriodStatus.MET
                targetUnit != GoalTargetUnit.DAYS -> GoalPeriodStatus.ON_TRACK
                actualCount + possibleAdditionalDays >= targetCount -> GoalPeriodStatus.ON_TRACK
                else -> GoalPeriodStatus.UNLIKELY
            }
        } else {
            if (actualCount >= targetCount) GoalPeriodStatus.MET else GoalPeriodStatus.NOT_MET
        }
    }

    /** Returns `(actualCount, untaggedPreparationCount)` for the inclusive date range `[rangeStart, rangeEnd]`. */
    private fun countForRange(
        goal: Goal,
        rangeStart: LocalDate,
        rangeEnd: LocalDate,
        projectedEntries: List<ProjectedGoalEntry>,
        plannedEntries: List<PlannedEntry>,
        reminderSchedule: MealReminderSchedule,
        balanceParser: MealBalanceParser,
        balanceOverrides: MealBalanceOverrides
    ): Pair<Int, Int> {
        val range = rangeStart..rangeEnd
        return when (goal.category) {
            GoalCategory.PREPARATION -> countPreparation(goal, projectedEntries.filter { it.calendarDate in range })

            GoalCategory.MEAL_SLOT_CONSISTENCY ->
                countMealSlotConsistency(goal, projectedEntries.filter { it.logicalDate in range }, reminderSchedule) to
                    0

            GoalCategory.EATING_WINDOW ->
                countEatingWindow(goal, projectedEntries.filter { it.logicalDate in range }) to 0

            GoalCategory.KEYWORD_FREQUENCY ->
                countKeywordFrequency(goal, projectedEntries.filter { it.calendarDate in range }) to 0

            GoalCategory.LOGGING_HABIT ->
                countLoggingHabit(goal, projectedEntries.filter { it.calendarDate in range }) to 0

            GoalCategory.PLAN_ADHERENCE ->
                countPlanAdherence(goal, plannedEntries.filter { it.plannedDate in range }) to 0

            GoalCategory.PLATE_BALANCE ->
                countPlateBalance(
                    goal = goal,
                    entries = projectedEntries.filter { it.calendarDate in range },
                    balanceParser = balanceParser,
                    balanceOverrides = balanceOverrides
                ) to 0
        }
    }

    private fun countPlateBalance(
        goal: Goal,
        entries: List<ProjectedGoalEntry>,
        balanceParser: MealBalanceParser,
        balanceOverrides: MealBalanceOverrides
    ): Int {
        val spec = PlateBalanceGoalSpec.parse(goal.keyword) ?: return 0
        if (entries.isEmpty()) return 0

        return when (spec.ruleType) {
            PlateBalanceGoalRuleType.BALANCED_MEALS -> {
                val byDate = entries.groupBy { it.calendarDate }
                var totalBalancedMeals = 0
                var daysWithBalancedMeal = 0
                for ((date, dayList) in byDate) {
                    val dayBalance = MealBalanceCalculator.evaluateDayEntries(
                        date = date,
                        dayEntries = dayList.map { it.entry },
                        parser = balanceParser,
                        overrides = balanceOverrides
                    )
                    totalBalancedMeals += dayBalance.balancedMainMeals
                    if (dayBalance.balancedMainMeals > 0) daysWithBalancedMeal += 1
                }
                when (goal.targetUnit) {
                    GoalTargetUnit.DAYS -> daysWithBalancedMeal

                    GoalTargetUnit.ENTRIES,
                    GoalTargetUnit.ITEMS -> totalBalancedMeals
                }
            }

            PlateBalanceGoalRuleType.BALANCED_DAYS -> {
                entries.groupBy { it.calendarDate }.count { (date, dayList) ->
                    MealBalanceCalculator.evaluateDayEntries(
                        date = date,
                        dayEntries = dayList.map { it.entry },
                        parser = balanceParser,
                        overrides = balanceOverrides
                    ).tier == DayBalanceTier.BALANCED
                }
            }

            PlateBalanceGoalRuleType.INCLUDE_CATEGORY,
            PlateBalanceGoalRuleType.LIMIT_CATEGORY -> {
                val targetCategory = spec.category ?: return 0
                val targetSlot = goal.slot
                var matchingItems = 0
                val matchingEntries = ArrayList<ProjectedGoalEntry>()
                for (projected in entries) {
                    if (targetSlot != null && projected.entry.slot != targetSlot) continue
                    val matchedInEntry = projected.entry.items.count { item ->
                        val parsed = balanceParser.parseItem(
                            description = item.description,
                            itemType = item.type,
                            itemId = item.id,
                            overrides = balanceOverrides
                        )
                        parsed.spans.any { targetCategory in it.categories }
                    }
                    if (matchedInEntry > 0) {
                        matchingItems += matchedInEntry
                        matchingEntries += projected
                    }
                }
                when (goal.targetUnit) {
                    GoalTargetUnit.ITEMS -> matchingItems
                    GoalTargetUnit.ENTRIES -> matchingEntries.size
                    GoalTargetUnit.DAYS -> matchingEntries.map { it.calendarDate }.distinct().size
                }
            }
        }
    }

    private fun countPreparation(goal: Goal, entries: List<ProjectedGoalEntry>): Pair<Int, Int> {
        val typeFilter = goal.itemTypeFilter
        val matchingEntries = ArrayList<ProjectedGoalEntry>()
        var matchingItems = 0
        var untaggedEntries = 0
        var untaggedItems = 0

        for (projected in entries) {
            val filteredItems = if (typeFilter == null) {
                projected.entry.items
            } else {
                projected.entry.items.filter { it.type == typeFilter }
            }
            if (filteredItems.isEmpty()) continue

            val matchedInEntry = filteredItems.count { it.preparation != null && it.preparation in goal.preparations }
            if (matchedInEntry > 0) {
                matchingEntries += projected
                matchingItems += matchedInEntry
            }
            val untaggedInEntry = filteredItems.count { it.preparation == null }
            if (untaggedInEntry > 0) {
                untaggedItems += untaggedInEntry
                if (matchedInEntry == 0) {
                    untaggedEntries += 1
                }
            }
        }

        val count = when (goal.targetUnit) {
            GoalTargetUnit.ENTRIES -> matchingEntries.size
            GoalTargetUnit.ITEMS -> matchingItems
            GoalTargetUnit.DAYS -> matchingEntries.map { it.calendarDate }.distinct().size
        }
        val untaggedHint = if (goal.targetUnit == GoalTargetUnit.ITEMS) untaggedItems else untaggedEntries
        return count to untaggedHint
    }

    private fun countMealSlotConsistency(
        goal: Goal,
        logicalEntries: List<ProjectedGoalEntry>,
        reminderSchedule: MealReminderSchedule
    ): Int {
        val targetSlot = goal.slot ?: return 0
        val foodEntries = logicalEntries.filter { it.entry.hasFood }
        if (foodEntries.isEmpty()) return 0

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

        val earliestByDay = HashMap<LocalDate, Int>()
        for (projected in foodEntries) {
            val assigned = assignSlot(projected, enabledAnchors, enabledSlotSet)
            if (assigned != targetSlot) continue
            val existing = earliestByDay[projected.logicalDate]
            if (existing == null || projected.logicalMinute < existing) {
                earliestByDay[projected.logicalDate] = projected.logicalMinute
            }
        }

        val maxDrift = goal.maxDriftMinutes ?: return earliestByDay.size
        val reminderConfig = reminderSchedule.configFor(MealReminderSlot.fromEntrySlot(targetSlot))
        val anchorTime = if (reminderConfig.enabled) reminderConfig.time else targetSlot.defaultTime
        val anchorMinute = anchorTime.hour * 60 + anchorTime.minute
        return earliestByDay.values.count { minute -> abs(minute - anchorMinute) <= maxDrift }
    }

    private fun assignSlot(
        projected: ProjectedGoalEntry,
        enabledAnchors: List<Pair<EntrySlot, Int>>,
        enabledSlotSet: Set<EntrySlot>
    ): EntrySlot? {
        val explicit = projected.entry.slot
        if (explicit != null) return explicit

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

        for (slot in MAIN_MEAL_SLOTS) {
            if (slot in enabledSlotSet) continue
            val window = DEFAULT_MEAL_WINDOWS[slot] ?: continue
            if (projected.logicalMinute in window) return slot
        }
        return null
    }

    private fun countEatingWindow(goal: Goal, logicalEntries: List<ProjectedGoalEntry>): Int {
        val foodByDay = logicalEntries
            .filter { it.entry.hasFood }
            .groupBy { it.logicalDate }
        if (foodByDay.isEmpty()) return 0

        val cutoff = goal.cutoffMinute
        if (cutoff != null) {
            return foodByDay.values.count { dayEntries ->
                dayEntries.maxOf { it.logicalMinute } < cutoff
            }
        }

        val maxSpan = goal.maxWindowMinutes ?: return 0
        return foodByDay.values.count { dayEntries ->
            if (dayEntries.map { it.entry.consumedAt }.distinct().size < 2) return@count false
            val span = dayEntries.maxOf { it.logicalMinute } - dayEntries.minOf { it.logicalMinute }
            span <= maxSpan
        }
    }

    private fun countKeywordFrequency(goal: Goal, entries: List<ProjectedGoalEntry>): Int {
        val keyword = goal.keyword?.trim()?.takeIf { it.isNotEmpty() } ?: return 0
        val typeFilter = goal.itemTypeFilter

        val matchingEntries = ArrayList<ProjectedGoalEntry>()
        var matchingItems = 0
        for (projected in entries) {
            val items = if (typeFilter == null) {
                projected.entry.items
            } else {
                projected.entry.items.filter { it.type == typeFilter }
            }
            val matched = items.count { TextNormalizer.containsPhraseMatch(it.description, keyword) }
            if (matched > 0) {
                matchingEntries += projected
                matchingItems += matched
            }
        }

        return when (goal.targetUnit) {
            GoalTargetUnit.ITEMS -> matchingItems
            GoalTargetUnit.ENTRIES -> matchingEntries.size
            GoalTargetUnit.DAYS -> matchingEntries.map { it.calendarDate }.distinct().size
        }
    }

    private fun countLoggingHabit(goal: Goal, entries: List<ProjectedGoalEntry>): Int {
        val qualifying = if (goal.requireFlag) {
            entries.filter { projected -> projected.entry.items.any { it.photos.isNotEmpty() } }
        } else {
            entries
        }
        return when (goal.targetUnit) {
            GoalTargetUnit.ENTRIES,
            GoalTargetUnit.ITEMS -> qualifying.size

            GoalTargetUnit.DAYS -> qualifying.map { it.calendarDate }.distinct().size
        }
    }

    private fun countPlanAdherence(goal: Goal, plannedEntries: List<PlannedEntry>): Int {
        if (plannedEntries.isEmpty()) return 0
        return when (goal.targetUnit) {
            GoalTargetUnit.ENTRIES,
            GoalTargetUnit.ITEMS -> plannedEntries.count { plan ->
                plan.status == PlannedEntryStatus.LOGGED && (!goal.requireFlag || plan.loggedAsPlanned == true)
            }

            GoalTargetUnit.DAYS ->
                plannedEntries
                    .groupBy { it.plannedDate }
                    .values
                    .count { dayPlans ->
                        dayPlans.isNotEmpty() && dayPlans.all { plan ->
                            plan.status == PlannedEntryStatus.LOGGED &&
                                (!goal.requireFlag || plan.loggedAsPlanned == true)
                        }
                    }
        }
    }

    private fun projectEntry(entry: LogEntry, zoneId: ZoneId): ProjectedGoalEntry {
        val zdt = entry.consumedAt.atZone(zoneId)
        val calendarDate = zdt.toLocalDate()
        val hour = zdt.hour
        val minuteOfDay = hour * 60 + zdt.minute
        val logicalDate = if (hour < DAY_ROLLOVER_HOUR) calendarDate.minusDays(1) else calendarDate
        val logicalMinute = if (hour < DAY_ROLLOVER_HOUR) minuteOfDay + MINUTES_PER_DAY else minuteOfDay
        return ProjectedGoalEntry(
            entry = entry,
            calendarDate = calendarDate,
            logicalDate = logicalDate,
            logicalMinute = logicalMinute
        )
    }

    private data class ProjectedGoalEntry(
        val entry: LogEntry,
        val calendarDate: LocalDate,
        val logicalDate: LocalDate,
        val logicalMinute: Int
    )
}
