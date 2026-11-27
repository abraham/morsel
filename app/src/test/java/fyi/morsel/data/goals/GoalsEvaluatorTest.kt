package fyi.morsel.data.goals

import fyi.morsel.data.EntrySlot
import fyi.morsel.data.ItemPhoto
import fyi.morsel.data.ItemType
import fyi.morsel.data.LogEntry
import fyi.morsel.data.LogItem
import fyi.morsel.data.PlannedEntry
import fyi.morsel.data.PlannedEntryItem
import fyi.morsel.data.PlannedEntryStatus
import fyi.morsel.data.Preparation
import fyi.morsel.data.notifications.MealReminderSchedule
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GoalsEvaluatorTest {
    private val utc: ZoneId = ZoneOffset.UTC
    private val chicago: ZoneId = ZoneId.of("America/Chicago")

    // 2026-11-18 is a Wednesday (US week: Sun Nov 15..Sat Nov 21; DE week: Mon Nov 16..Sun Nov 22).
    private val wednesday: LocalDate = LocalDate.of(2026, 11, 18)
    private val nowUtc: Instant = wednesday.atTime(18, 0).atZone(utc).toInstant()
    private var nextId = 1L

    @Test
    fun preparationGoal_countsEntriesVsItemsExcludesUntaggedAndReportsUntaggedHint() {
        val goalEntries = goal(
            category = GoalCategory.PREPARATION,
            operator = GoalOperator.AT_MOST,
            targetCount = 2,
            targetUnit = GoalTargetUnit.ENTRIES,
            period = GoalPeriod.WEEKLY,
            preparations = setOf(Preparation.DINING_OUT),
            startDate = LocalDate.of(2026, 11, 1)
        )
        val entries = listOf(
            // One restaurant dinner with 2 DINING_OUT items -> counts as 1 ENTRIES, 2 ITEMS.
            entry(
                LocalDate.of(2026, 11, 16),
                19,
                0,
                items = listOf(
                    ItemSpec(ItemType.FOOD, "Pasta", Preparation.DINING_OUT),
                    ItemSpec(ItemType.DRINK, "Wine", Preparation.DINING_OUT)
                )
            ),
            // Mixed HOMEMADE + DINING_OUT -> matches {DINING_OUT}.
            entry(
                LocalDate.of(2026, 11, 17),
                12,
                30,
                items = listOf(
                    ItemSpec(ItemType.FOOD, "Salad", Preparation.HOMEMADE),
                    ItemSpec(ItemType.FOOD, "Soup", Preparation.DINING_OUT)
                )
            ),
            // Takeout does not match {DINING_OUT}, does not count as untagged.
            entry(
                LocalDate.of(2026, 11, 18),
                13,
                0,
                items = listOf(ItemSpec(ItemType.FOOD, "Burrito", Preparation.TAKEOUT))
            ),
            // Untagged entry -> does NOT match, increments untaggedPreparationCount hint.
            entry(
                LocalDate.of(2026, 11, 18),
                8,
                0,
                items = listOf(ItemSpec(ItemType.FOOD, "Toast", null))
            )
        )

        val evalAtLimit = evaluate(goalEntries, entries)
        assertEquals(2, evalAtLimit.currentPeriod.actualCount)
        assertEquals(GoalPeriodStatus.AT_LIMIT, evalAtLimit.currentPeriod.status)
        assertEquals(1, evalAtLimit.currentPeriod.untaggedPreparationCount)

        // Adding Takeout to preparations pushes actualCount to 3 -> OVER_LIMIT.
        val evalOverLimit =
            evaluate(goalEntries.copy(preparations = setOf(Preparation.DINING_OUT, Preparation.TAKEOUT)), entries)
        assertEquals(3, evalOverLimit.currentPeriod.actualCount)
        assertEquals(GoalPeriodStatus.OVER_LIMIT, evalOverLimit.currentPeriod.status)

        // Under ITEMS unit, the two DINING_OUT items on Nov 16 count as 2 (total 3).
        val evalItems = evaluate(goalEntries.copy(targetUnit = GoalTargetUnit.ITEMS, targetCount = 4), entries)
        assertEquals(3, evalItems.currentPeriod.actualCount)
        assertEquals(GoalPeriodStatus.ON_TRACK, evalItems.currentPeriod.status)
    }

    @Test
    fun eatingWindowGoal_handles0030RolloverAndDstTransitions() {
        val goal = goal(
            category = GoalCategory.EATING_WINDOW,
            operator = GoalOperator.AT_LEAST,
            targetCount = 2,
            targetUnit = GoalTargetUnit.DAYS,
            period = GoalPeriod.WEEKLY,
            cutoffMinute = 21 * 60, // Before 9:00 PM
            startDate = LocalDate.of(2026, 10, 25)
        )
        // America/Chicago fall-back weekend (Nov 1, 2026).
        val entries = listOf(
            // Oct 31: dinner at 18:00, plus 00:30 AM snack on Nov 1 -> rolls to Oct 31 (1470 >= 1260) -> misses cutoff.
            entry(LocalDate.of(2026, 10, 31), 18, 0, zoneId = chicago),
            entry(LocalDate.of(2026, 11, 1), 0, 30, zoneId = chicago),
            // Nov 1: meals at 08:00 and 19:30 -> meets < 21:00 cutoff.
            entry(LocalDate.of(2026, 11, 1), 8, 0, zoneId = chicago),
            entry(LocalDate.of(2026, 11, 1), 19, 30, zoneId = chicago),
            // Nov 2: meal at 18:45 -> meets < 21:00 cutoff.
            entry(LocalDate.of(2026, 11, 2), 18, 45, zoneId = chicago)
        )

        val eval = GoalsEvaluator.evaluate(
            goal = goal,
            entries = entries,
            plannedEntries = emptyList(),
            reminderSchedule = MealReminderSchedule.default(),
            zoneId = chicago,
            locale = Locale.US,
            now = LocalDate.of(2026, 11, 2).atTime(22, 0).atZone(chicago).toInstant()
        )
        // US week starting Sun Nov 1 contains Nov 1 and Nov 2 -> both met (2 of 2).
        assertEquals(2, eval.currentPeriod.actualCount)
        assertEquals(GoalPeriodStatus.MET, eval.currentPeriod.status)
        // Prior week ending Oct 31 had Oct 31 rolled over to 00:30 AM -> 0 qualifying days -> NOT_MET.
        val prevWeek = eval.recentPeriods[eval.recentPeriods.size - 2]
        assertEquals(0, prevWeek.actualCount)
        assertEquals(GoalPeriodStatus.NOT_MET, prevWeek.status)
    }

    @Test
    fun keywordFrequencyGoal_usesWordBoundariesSoTeaDoesNotMatchSteak() {
        val goal = goal(
            category = GoalCategory.KEYWORD_FREQUENCY,
            operator = GoalOperator.AT_MOST,
            targetCount = 2,
            targetUnit = GoalTargetUnit.ITEMS,
            period = GoalPeriod.WEEKLY,
            keyword = "tea",
            startDate = LocalDate.of(2026, 11, 1)
        )
        val entries = listOf(
            entry(LocalDate.of(2026, 11, 16), 19, 0, items = listOf(ItemSpec(ItemType.FOOD, "Grilled steak"))),
            entry(LocalDate.of(2026, 11, 17), 15, 0, items = listOf(ItemSpec(ItemType.DRINK, "Iced green tea")))
        )

        val eval = evaluate(goal, entries)
        assertEquals(1, eval.currentPeriod.actualCount)
        assertEquals(GoalPeriodStatus.ON_TRACK, eval.currentPeriod.status)
    }

    @Test
    fun mealSlotLoggingAndPlanAdherenceGoals_evaluateDeterministically() {
        val breakfastGoal = goal(
            category = GoalCategory.MEAL_SLOT_CONSISTENCY,
            operator = GoalOperator.AT_LEAST,
            targetCount = 3,
            targetUnit = GoalTargetUnit.DAYS,
            period = GoalPeriod.WEEKLY,
            slot = EntrySlot.BREAKFAST,
            maxDriftMinutes = 30,
            startDate = LocalDate.of(2026, 11, 1)
        )
        val entries = listOf(
            entry(LocalDate.of(2026, 11, 16), 8, 15, slot = EntrySlot.BREAKFAST, withPhoto = true),
            entry(LocalDate.of(2026, 11, 17), 8, 25, slot = EntrySlot.BREAKFAST, withPhoto = false),
            // 9:30 AM is 90 min from 8:00 AM default anchor -> exceeds maxDriftMinutes = 30.
            entry(LocalDate.of(2026, 11, 18), 9, 30, slot = EntrySlot.BREAKFAST, withPhoto = true)
        )
        assertEquals(2, evaluate(breakfastGoal, entries).currentPeriod.actualCount)

        val photoGoal = goal(
            category = GoalCategory.LOGGING_HABIT,
            operator = GoalOperator.AT_LEAST,
            targetCount = 2,
            targetUnit = GoalTargetUnit.ENTRIES,
            period = GoalPeriod.WEEKLY,
            requireFlag = true,
            startDate = LocalDate.of(2026, 11, 1)
        )
        val photoEval = evaluate(photoGoal, entries)
        assertEquals(2, photoEval.currentPeriod.actualCount)
        assertEquals(GoalPeriodStatus.MET, photoEval.currentPeriod.status)

        val planGoal = goal(
            category = GoalCategory.PLAN_ADHERENCE,
            operator = GoalOperator.AT_LEAST,
            targetCount = 2,
            targetUnit = GoalTargetUnit.ENTRIES,
            period = GoalPeriod.WEEKLY,
            requireFlag = true,
            startDate = LocalDate.of(2026, 11, 1)
        )
        val plans = listOf(
            planned(LocalDate.of(2026, 11, 16), PlannedEntryStatus.LOGGED, loggedAsPlanned = true),
            planned(LocalDate.of(2026, 11, 17), PlannedEntryStatus.LOGGED, loggedAsPlanned = false),
            planned(LocalDate.of(2026, 11, 18), PlannedEntryStatus.PLANNED, loggedAsPlanned = null)
        )
        assertEquals(1, evaluate(planGoal, entries, plans).currentPeriod.actualCount)
    }

    @Test
    fun localeWeekAlignmentCompletedEndDateAndBaselineComputation_workCleanly() {
        // Sunday Nov 15: US week starts Sun Nov 15 (included in Nov 18's week);
        // Germany week starts Mon Nov 16 (Nov 15 belongs to previous week!).
        val goal = goal(
            category = GoalCategory.LOGGING_HABIT,
            operator = GoalOperator.AT_LEAST,
            targetCount = 1,
            targetUnit = GoalTargetUnit.ENTRIES,
            period = GoalPeriod.WEEKLY,
            startDate = LocalDate.of(2026, 11, 1)
        )
        val sundayEntry = listOf(entry(LocalDate.of(2026, 11, 15), 12, 0))
        assertEquals(1, evaluate(goal, sundayEntry, locale = Locale.US).currentPeriod.actualCount)
        assertEquals(0, evaluate(goal, sundayEntry, locale = Locale.GERMANY).currentPeriod.actualCount)

        // Goal with endDate before today automatically reports Completed.
        val endedGoal = goal.copy(endDate = LocalDate.of(2026, 11, 14))
        val endedEval = evaluate(endedGoal, sundayEntry)
        assertTrue(endedEval.isCompleted)
        assertEquals(GoalPeriodStatus.COMPLETED, endedEval.currentPeriod.status)

        // Baseline requires >= 7 active days in the past 28 days.
        val input = GoalInput(
            title = "Dining out",
            category = GoalCategory.PREPARATION,
            operator = GoalOperator.AT_MOST,
            targetCount = 2,
            targetUnit = GoalTargetUnit.ENTRIES,
            period = GoalPeriod.WEEKLY,
            preparations = setOf(Preparation.DINING_OUT),
            startDate = wednesday
        )
        assertNull(
            GoalsEvaluator.computeBaseline(
                input,
                sundayEntry,
                emptyList(),
                MealReminderSchedule.default(),
                utc,
                nowUtc
            )
        )
        val eightDays = (0L..7L).map { offset ->
            entry(
                wednesday.minusDays(offset),
                12,
                0,
                items = listOf(ItemSpec(ItemType.FOOD, "Meal", Preparation.DINING_OUT))
            )
        }
        val baseline = GoalsEvaluator.computeBaseline(
            input,
            eightDays,
            emptyList(),
            MealReminderSchedule.default(),
            utc,
            nowUtc
        )
        assertNotNull(baseline)
        assertEquals(2.0f, baseline!!.averagePerPeriod, 0.01f)
        assertEquals(8, baseline.activeDaysSampled)
        assertFalse(endedEval.currentPeriod.isCurrentPeriod)
    }

    @Test
    fun summarizeForSignals_evaluatesFullSelectedWindowBeyondRecentStrip() {
        // Daily goal starting 20 days ago: met on 15 of the 20 completed days (days 1..15 ago),
        // missed on days 16..20 ago -> 75% hit rate across a 30-day window (not truncated to 7 days!).
        val dailyGoal = goal(
            category = GoalCategory.LOGGING_HABIT,
            operator = GoalOperator.AT_LEAST,
            targetCount = 1,
            targetUnit = GoalTargetUnit.ENTRIES,
            period = GoalPeriod.DAILY,
            startDate = wednesday.minusDays(20)
        )
        val entries = (1L..15L).map { offset ->
            entry(wednesday.minusDays(offset), 12, 0)
        }

        val summary30d = GoalsEvaluator.summarizeForSignals(
            activeGoals = listOf(dailyGoal),
            entries = entries,
            plannedEntries = emptyList(),
            reminderSchedule = MealReminderSchedule.default(),
            zoneId = utc,
            locale = Locale.US,
            now = nowUtc,
            windowStartDate = wednesday.minusDays(29)
        )
        assertNotNull(summary30d)
        assertEquals(75, summary30d!!.hitRatePercent)

        // Across a 7-day window (past 6 completed days), all 6 were met -> 100%.
        val summary7d = GoalsEvaluator.summarizeForSignals(
            activeGoals = listOf(dailyGoal),
            entries = entries,
            plannedEntries = emptyList(),
            reminderSchedule = MealReminderSchedule.default(),
            zoneId = utc,
            locale = Locale.US,
            now = nowUtc,
            windowStartDate = wednesday.minusDays(6)
        )
        assertEquals(100, summary7d!!.hitRatePercent)
    }

    @Test
    fun keywordFrequency_matchesPluralsAndDiacriticsWhileRespectingWordBoundaries() {
        val saladGoal = goal(
            category = GoalCategory.KEYWORD_FREQUENCY,
            operator = GoalOperator.AT_LEAST,
            targetCount = 2,
            targetUnit = GoalTargetUnit.ITEMS,
            period = GoalPeriod.WEEKLY,
            keyword = "salad",
            startDate = wednesday.minusDays(3)
        )
        val acaiGoal = goal(
            category = GoalCategory.KEYWORD_FREQUENCY,
            operator = GoalOperator.AT_LEAST,
            targetCount = 1,
            targetUnit = GoalTargetUnit.ITEMS,
            period = GoalPeriod.WEEKLY,
            keyword = "acai",
            startDate = wednesday.minusDays(3)
        )
        val teaGoal = goal(
            category = GoalCategory.KEYWORD_FREQUENCY,
            operator = GoalOperator.AT_MOST,
            targetCount = 1,
            targetUnit = GoalTargetUnit.ITEMS,
            period = GoalPeriod.WEEKLY,
            keyword = "tea",
            startDate = wednesday.minusDays(3)
        )

        val entries = listOf(
            entry(
                wednesday,
                12,
                0,
                items = listOf(
                    ItemSpec(ItemType.FOOD, "Fresh salads"),
                    ItemSpec(ItemType.FOOD, "Açaí bowl"),
                    ItemSpec(ItemType.FOOD, "Grilled steak")
                )
            ),
            entry(
                wednesday.minusDays(1),
                12,
                0,
                items = listOf(ItemSpec(ItemType.FOOD, "Greek salad"))
            )
        )

        assertEquals(2, evaluate(saladGoal, entries).currentPeriod.actualCount)
        assertEquals(1, evaluate(acaiGoal, entries).currentPeriod.actualCount)
        assertEquals(0, evaluate(teaGoal, entries).currentPeriod.actualCount)
    }

    @Test
    fun entryWrittenInAnotherTimeZone_countsOnStoredLocalDate() {
        val tokyo = ZoneId.of("Asia/Tokyo")
        val newYork = ZoneId.of("America/New_York")
        val dailyGoal = goal(
            category = GoalCategory.PREPARATION,
            operator = GoalOperator.AT_LEAST,
            targetCount = 1,
            targetUnit = GoalTargetUnit.ENTRIES,
            period = GoalPeriod.DAILY,
            preparations = setOf(Preparation.HOMEMADE),
            startDate = wednesday.minusDays(7)
        )
        // Logged on Wednesday 07:30 JST == Tuesday 17:30 EST; must count toward Wednesday, not Tuesday.
        val tokyoEntry = entry(
            date = wednesday,
            hour = 7,
            minute = 30,
            zoneId = tokyo,
            items = listOf(ItemSpec(ItemType.FOOD, "Miso soup", Preparation.HOMEMADE))
        )

        val evaluation = GoalsEvaluator.evaluate(
            goal = dailyGoal,
            entries = listOf(tokyoEntry),
            plannedEntries = emptyList(),
            reminderSchedule = MealReminderSchedule.default(),
            zoneId = newYork,
            locale = Locale.US,
            now = wednesday.atTime(15, 0).atZone(newYork).toInstant()
        )

        assertEquals(1, evaluation.currentPeriod.actualCount)
        assertEquals(GoalPeriodStatus.MET, evaluation.currentPeriod.status)
        val tuesdayPeriod = evaluation.recentPeriods.first { it.periodStart == wednesday.minusDays(1) }
        assertEquals(0, tuesdayPeriod.actualCount)
    }

    private data class ItemSpec(val type: ItemType, val description: String, val preparation: Preparation? = null)

    private fun evaluate(
        goal: Goal,
        entries: List<LogEntry>,
        planned: List<PlannedEntry> = emptyList(),
        locale: Locale = Locale.US
    ): GoalEvaluation = GoalsEvaluator.evaluate(
        goal = goal,
        entries = entries,
        plannedEntries = planned,
        reminderSchedule = MealReminderSchedule.default(),
        zoneId = utc,
        locale = locale,
        now = nowUtc
    )

    private fun goal(
        category: GoalCategory,
        operator: GoalOperator,
        targetCount: Int,
        targetUnit: GoalTargetUnit,
        period: GoalPeriod,
        preparations: Set<Preparation> = emptySet(),
        slot: EntrySlot? = null,
        maxDriftMinutes: Int? = null,
        cutoffMinute: Int? = null,
        keyword: String? = null,
        requireFlag: Boolean = false,
        startDate: LocalDate,
        endDate: LocalDate? = null
    ): Goal = Goal(
        id = nextId++,
        uuid = "00000000-0000-4000-b000-%012d".format(nextId),
        title = "Test goal",
        category = category,
        operator = operator,
        targetCount = targetCount,
        targetUnit = targetUnit,
        period = period,
        preparations = preparations,
        slot = slot,
        maxDriftMinutes = maxDriftMinutes,
        cutoffMinute = cutoffMinute,
        keyword = keyword,
        requireFlag = requireFlag,
        startDate = startDate,
        endDate = endDate,
        createdAt = nowUtc,
        updatedAt = nowUtc
    )

    private fun entry(
        date: LocalDate,
        hour: Int,
        minute: Int,
        slot: EntrySlot? = null,
        zoneId: ZoneId = utc,
        withPhoto: Boolean = false,
        items: List<ItemSpec> = listOf(ItemSpec(ItemType.FOOD, "Meal"))
    ): LogEntry {
        val entryId = nextId++
        val instant = date.atTime(hour, minute).atZone(zoneId).toInstant()
        return LogEntry(
            id = entryId,
            uuid = "00000000-0000-4000-8000-%012d".format(entryId),
            slot = slot,
            consumedAt = instant,
            localDate = date,
            createdAt = instant,
            updatedAt = instant,
            items = items.mapIndexed { idx, spec ->
                val itemId = entryId * 100L + idx
                LogItem(
                    id = itemId,
                    uuid = "00000000-0000-4000-9000-%012d".format(itemId),
                    entryId = entryId,
                    position = idx,
                    type = spec.type,
                    preparation = spec.preparation,
                    description = spec.description,
                    createdAt = instant,
                    updatedAt = instant,
                    photos = if (withPhoto && idx == 0) {
                        listOf(ItemPhoto(itemId, itemId, "p_$itemId.enc", 0, instant))
                    } else {
                        emptyList()
                    }
                )
            }
        )
    }

    private fun planned(date: LocalDate, status: PlannedEntryStatus, loggedAsPlanned: Boolean?): PlannedEntry {
        val id = nextId++
        return PlannedEntry(
            id = id,
            uuid = "00000000-0000-4000-a000-%012d".format(id),
            plannedDate = date,
            slot = EntrySlot.BREAKFAST,
            status = status,
            loggedAsPlanned = loggedAsPlanned,
            createdAt = nowUtc,
            updatedAt = nowUtc,
            items = listOf(PlannedEntryItem(id, id, 0, ItemType.FOOD, "Oatmeal"))
        )
    }
}
