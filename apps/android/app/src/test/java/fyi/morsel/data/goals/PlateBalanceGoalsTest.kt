package fyi.morsel.data.goals

import fyi.morsel.data.EntrySlot
import fyi.morsel.data.ItemType
import fyi.morsel.data.LogEntry
import fyi.morsel.data.LogItem
import fyi.morsel.data.MutableClock
import fyi.morsel.data.RecordingTransactionRunner
import fyi.morsel.data.balance.PlateCategory
import fyi.morsel.data.notifications.MealReminderSchedule
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.util.Locale
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class PlateBalanceGoalsTest {
    private val utc = ZoneOffset.UTC
    private val today = LocalDate.of(2026, 11, 23)
    private val now = Instant.parse("2026-11-23T20:00:00Z")

    private fun entry(
        id: Long,
        date: LocalDate,
        hour: Int,
        slot: EntrySlot?,
        items: List<Pair<ItemType, String>>
    ): LogEntry {
        val instant = ZonedDateTime.of(date.year, date.monthValue, date.dayOfMonth, hour, 0, 0, 0, utc).toInstant()
        return LogEntry(
            id = id,
            uuid = "goal-entry-$id",
            slot = slot,
            consumedAt = instant,
            createdAt = instant,
            updatedAt = instant,
            items = items.mapIndexed { idx, (type, desc) ->
                LogItem(
                    id = id * 100 + idx,
                    uuid = "goal-item-$id-$idx",
                    entryId = id,
                    position = idx,
                    type = type,
                    description = desc,
                    photos = emptyList(),
                    createdAt = instant,
                    updatedAt = instant
                )
            }
        )
    }

    private fun plateGoal(
        spec: PlateBalanceGoalSpec,
        operator: GoalOperator = spec.ruleType.defaultOperator(),
        targetCount: Int,
        targetUnit: GoalTargetUnit,
        period: GoalPeriod,
        slot: EntrySlot? = null
    ): Goal = Goal(
        id = 1L,
        uuid = "00000000-0000-4000-8000-000000000001",
        title = GoalTitleGenerator.generate(
            category = GoalCategory.PLATE_BALANCE,
            operator = operator,
            targetCount = targetCount,
            targetUnit = targetUnit,
            period = period,
            slot = slot,
            keyword = spec.encode()
        ),
        category = GoalCategory.PLATE_BALANCE,
        operator = operator,
        targetCount = targetCount,
        targetUnit = targetUnit,
        period = period,
        slot = slot,
        keyword = spec.encode(),
        startDate = today.minusDays(6),
        createdAt = now,
        updatedAt = now
    )

    @Test
    fun evaluator_tracksBalancedMealsBalancedDaysIncludeCategoryAndLimitCategory() {
        val entries = listOf(
            // Today: 2 balanced main meals + balanced day + vegetables at dinner + 2 sugary drinks.
            entry(
                1,
                today,
                8,
                EntrySlot.BREAKFAST,
                listOf(ItemType.FOOD to "Oatmeal, blueberries, strawberries, walnuts")
            ),
            entry(2, today, 18, EntrySlot.DINNER, listOf(ItemType.FOOD to "Salmon, brown rice, broccoli")),
            entry(3, today, 15, EntrySlot.AFTERNOON_SNACK, listOf(ItemType.DRINK to "Cola")),
            entry(4, today, 20, EntrySlot.DINNER, listOf(ItemType.DRINK to "Sweet tea"))
        )

        // 1. BALANCED_MEALS (2 balanced meals today -> MET).
        val mealsEval = GoalsEvaluator.evaluate(
            goal = plateGoal(
                spec = PlateBalanceGoalSpec(PlateBalanceGoalRuleType.BALANCED_MEALS),
                targetCount = 2,
                targetUnit = GoalTargetUnit.ENTRIES,
                period = GoalPeriod.DAILY
            ),
            entries = entries,
            plannedEntries = emptyList(),
            reminderSchedule = MealReminderSchedule.default(),
            zoneId = utc,
            locale = Locale.US,
            now = now
        )
        assertEquals(2, mealsEval.currentPeriod.actualCount)
        assertEquals(GoalPeriodStatus.MET, mealsEval.currentPeriod.status)

        // 2. BALANCED_DAYS (1 roughly balanced day this week).
        val daysEval = GoalsEvaluator.evaluate(
            goal = plateGoal(
                spec = PlateBalanceGoalSpec(PlateBalanceGoalRuleType.BALANCED_DAYS),
                targetCount = 5,
                targetUnit = GoalTargetUnit.DAYS,
                period = GoalPeriod.WEEKLY
            ),
            entries = entries,
            plannedEntries = emptyList(),
            reminderSchedule = MealReminderSchedule.default(),
            zoneId = utc,
            locale = Locale.US,
            now = now
        )
        assertEquals(1, daysEval.currentPeriod.actualCount)

        // 3. INCLUDE_CATEGORY (Vegetables at DINNER -> 1 day).
        val vegDinnerEval = GoalsEvaluator.evaluate(
            goal = plateGoal(
                spec = PlateBalanceGoalSpec(PlateBalanceGoalRuleType.INCLUDE_CATEGORY, PlateCategory.VEGETABLES),
                targetCount = 1,
                targetUnit = GoalTargetUnit.DAYS,
                period = GoalPeriod.DAILY,
                slot = EntrySlot.DINNER
            ),
            entries = entries,
            plannedEntries = emptyList(),
            reminderSchedule = MealReminderSchedule.default(),
            zoneId = utc,
            locale = Locale.US,
            now = now
        )
        assertEquals(1, vegDinnerEval.currentPeriod.actualCount)
        assertEquals(GoalPeriodStatus.MET, vegDinnerEval.currentPeriod.status)

        // 4. LIMIT_CATEGORY (At most 1 sugary drink per week -> 2 logged -> OVER_LIMIT).
        val sugaryEval = GoalsEvaluator.evaluate(
            goal = plateGoal(
                spec = PlateBalanceGoalSpec(PlateBalanceGoalRuleType.LIMIT_CATEGORY, PlateCategory.SUGARY_DRINK),
                operator = GoalOperator.AT_MOST,
                targetCount = 1,
                targetUnit = GoalTargetUnit.ITEMS,
                period = GoalPeriod.WEEKLY
            ),
            entries = entries,
            plannedEntries = emptyList(),
            reminderSchedule = MealReminderSchedule.default(),
            zoneId = utc,
            locale = Locale.US,
            now = now
        )
        assertEquals(2, sugaryEval.currentPeriod.actualCount)
        assertEquals(GoalPeriodStatus.OVER_LIMIT, sugaryEval.currentPeriod.status)
    }

    @Test
    fun repositoryAndStarterTemplates_validatePlateBalanceSpecsAndUnits() = runTest {
        val repo = GoalRepository(FakeGoalDao(), RecordingTransactionRunner(), MutableClock(now, utc))

        // Every starter template (including the new PLATE_BALANCE ones) persists cleanly.
        for (template in GoalStarterTemplates.ALL) {
            val id = repo.createGoal(template.input(today))
            assertTrue(id > 0L)
        }

        // Invalid spec keyword is rejected.
        assertThrows(IllegalArgumentException::class.java) {
            kotlinx.coroutines.runBlocking {
                repo.createGoal(
                    GoalInput(
                        title = "Bad plate goal",
                        category = GoalCategory.PLATE_BALANCE,
                        operator = GoalOperator.AT_LEAST,
                        targetCount = 2,
                        targetUnit = GoalTargetUnit.ENTRIES,
                        period = GoalPeriod.DAILY,
                        keyword = "INVALID_SPEC",
                        startDate = today
                    )
                )
            }
        }

        // Disallowed unit for BALANCED_DAYS (ENTRIES instead of DAYS) is rejected.
        assertThrows(IllegalArgumentException::class.java) {
            kotlinx.coroutines.runBlocking {
                repo.createGoal(
                    GoalInput(
                        title = "Bad unit",
                        category = GoalCategory.PLATE_BALANCE,
                        operator = GoalOperator.AT_LEAST,
                        targetCount = 5,
                        targetUnit = GoalTargetUnit.ENTRIES,
                        period = GoalPeriod.WEEKLY,
                        keyword = PlateBalanceGoalSpec(PlateBalanceGoalRuleType.BALANCED_DAYS).encode(),
                        startDate = today
                    )
                )
            }
        }
    }
}
