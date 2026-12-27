package fyi.morsel.ui.log

import fyi.morsel.data.ItemType
import fyi.morsel.data.LogEntry
import fyi.morsel.data.PlannedEntry
import fyi.morsel.data.balance.CachingMealBalanceParser
import fyi.morsel.data.balance.MealBalanceCalculator
import fyi.morsel.data.balance.MealBalanceOverrides
import fyi.morsel.data.balance.MealBalanceParser
import fyi.morsel.data.balance.StoredMealBalanceOverrides
import fyi.morsel.data.goals.Goal
import fyi.morsel.data.goals.GoalEvaluation
import fyi.morsel.data.goals.GoalsEvaluator
import fyi.morsel.data.notifications.MealReminderSchedule
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.WeekFields
import java.util.Locale

internal data class TimeContext(val zoneId: ZoneId, val locale: Locale, val revision: Long)

internal data class PinnedGoalInputs(
    val goals: List<Goal> = emptyList(),
    val plannedEntries: List<PlannedEntry> = emptyList(),
    val reminderSchedule: MealReminderSchedule = MealReminderSchedule.default()
)

/** [parser] is null while meal balance highlights are turned off. */
internal data class BalanceSources(val parser: MealBalanceParser?, val overrides: StoredMealBalanceOverrides)

/** What depends on logged entries but not on the type filter or visible plans. */
internal class LoggedProjection(
    val entries: List<LogEntry>,
    val balance: BalanceSources,
    val loggedOverrides: MealBalanceOverrides,
    val time: TimeContext,
    val pinnedGoals: List<GoalEvaluation>
)

/** Everything on the Log screen that is expensive to derive. Zoom, undo, and AI status are not part of it. */
internal class LogProjection(
    val today: LocalDate,
    val daySections: List<CalendarDaySection>,
    val weekSections: List<CalendarWeekSection>,
    val monthSections: List<CalendarMonthSection>,
    val selectedFilter: ItemType?,
    val showTypeFilter: Boolean,
    val hasAnyItems: Boolean,
    val pinnedGoals: List<GoalEvaluation>
)

/** Derives the Log screen's goals and calendar sections, remembering parsed items between projections. */
internal class LogProjector {
    private val catalogFreeParser = CachingMealBalanceParser(MealBalanceParser())

    @Volatile
    private var cachingParser: CachingMealBalanceParser? = null

    /** Returns the same caching parser for as long as [parser] stays the same. */
    fun caching(parser: MealBalanceParser): MealBalanceParser = cachingParser?.takeIf { it.delegate === parser }
        ?: CachingMealBalanceParser(parser).also { cachingParser = it }

    fun projectLogged(
        entries: List<LogEntry>,
        goalInputs: PinnedGoalInputs,
        balance: BalanceSources,
        time: TimeContext,
        now: Instant
    ): LoggedProjection {
        val descriptions = entries.flatMap { it.items }.associate { it.id to it.description }
        val loggedOverrides = balance.overrides.forLoggedItems(descriptions)
        return LoggedProjection(
            entries = entries,
            balance = balance,
            loggedOverrides = loggedOverrides,
            time = time,
            pinnedGoals = goalInputs.goals.map { goal ->
                GoalsEvaluator.evaluate(
                    goal = goal,
                    entries = entries,
                    plannedEntries = goalInputs.plannedEntries,
                    reminderSchedule = goalInputs.reminderSchedule,
                    zoneId = time.zoneId,
                    locale = time.locale,
                    now = now,
                    balanceParser = balance.parser ?: catalogFreeParser,
                    balanceOverrides = loggedOverrides
                )
            }
        )
    }

    /** Builds every zoom level, because pinching and zoom transitions show two of them at once. */
    fun project(
        logged: LoggedProjection,
        plannedEntries: List<PlannedEntry>,
        filter: ItemType?,
        now: Instant
    ): LogProjection {
        val entries = logged.entries
        val zoneId = logged.time.zoneId
        val today = now.atZone(zoneId).toLocalDate()
        val firstDayOfWeek = WeekFields.of(logged.time.locale).firstDayOfWeek
        val hasFood = entries.any { it.hasFood } || plannedEntries.any { it.hasFood }
        val hasDrink = entries.any { it.hasDrink } || plannedEntries.any { it.hasDrink }
        val filteredEntries = if (filter == null) {
            entries
        } else {
            entries.mapNotNull { entry ->
                val matchingItems = entry.items.filter { it.type == filter }
                if (matchingItems.isEmpty()) null else entry.copy(items = matchingItems)
            }
        }
        val filteredPlanned = if (filter == null) {
            plannedEntries
        } else {
            plannedEntries.mapNotNull { plan ->
                val matchingItems = plan.items.filter { it.type == filter }
                if (matchingItems.isEmpty()) null else plan.copy(items = matchingItems)
            }
        }
        val includeEmptyToday = filteredEntries.isNotEmpty() || filteredPlanned.isNotEmpty()
        val daySections = CalendarProjector.buildDaySections(
            entries = filteredEntries,
            today = today,
            zoneId = zoneId,
            includeEmptyTodayAnchor = includeEmptyToday,
            plannedEntries = filteredPlanned
        )
        return LogProjection(
            today = today,
            daySections = withBalances(daySections, logged, filteredPlanned),
            weekSections = CalendarProjector.buildWeekSections(
                entries = filteredEntries,
                today = today,
                zoneId = zoneId,
                firstDayOfWeek = firstDayOfWeek,
                includeEmptyCurrentWeek = includeEmptyToday,
                plannedEntries = filteredPlanned
            ),
            monthSections = CalendarProjector.buildMonthSections(
                entries = filteredEntries,
                today = today,
                zoneId = zoneId,
                firstDayOfWeek = firstDayOfWeek,
                plannedEntries = filteredPlanned
            ),
            selectedFilter = filter,
            showTypeFilter = (hasFood && hasDrink) || filter != null,
            hasAnyItems = entries.isNotEmpty() || plannedEntries.isNotEmpty(),
            pinnedGoals = logged.pinnedGoals
        )
    }

    private fun withBalances(
        sections: List<CalendarDaySection>,
        logged: LoggedProjection,
        plannedEntries: List<PlannedEntry>
    ): List<CalendarDaySection> {
        val parser = logged.balance.parser ?: return sections
        val plannedDescriptions = plannedEntries.flatMap { it.items }.associate { it.id to it.description }
        val plannedOverrides = logged.balance.overrides.forPlannedItems(plannedDescriptions)
        // Day balance covers the whole day, even while a type filter hides some of its items.
        val entriesByDate = logged.entries.groupBy { it.localDate }
        return sections.map { section ->
            section.copy(
                dayBalance = entriesByDate[section.date]?.let { dayEntries ->
                    MealBalanceCalculator.evaluateDayEntries(
                        date = section.date,
                        dayEntries = dayEntries,
                        parser = parser,
                        overrides = logged.loggedOverrides
                    )
                },
                entryBalances = section.entries.associate { entry ->
                    entry.id to MealBalanceCalculator.evaluateEntry(entry, parser, logged.loggedOverrides)
                },
                plannedBalances = section.plannedEntries.associate { plan ->
                    plan.id to MealBalanceCalculator.evaluatePlannedEntry(plan, parser, plannedOverrides)
                }
            )
        }
    }
}
