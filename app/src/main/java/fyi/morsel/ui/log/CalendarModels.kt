package fyi.morsel.ui.log

import fyi.morsel.data.ItemType
import fyi.morsel.data.LogEntry
import fyi.morsel.data.PlannedEntry
import fyi.morsel.data.balance.DayBalanceSummary
import fyi.morsel.data.balance.SlotBalanceSummary
import fyi.morsel.ui.common.DateTimeFormatting
import fyi.morsel.ui.common.DayHeaderLabel
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import kotlin.math.abs

enum class CalendarZoomLevel {
    DAY,
    WEEK,
    MONTH;

    fun zoomOut(): CalendarZoomLevel? = when (this) {
        DAY -> WEEK
        WEEK -> MONTH
        MONTH -> null
    }

    fun zoomIn(): CalendarZoomLevel? = when (this) {
        MONTH -> WEEK
        WEEK -> DAY
        DAY -> null
    }
}

data class CalendarDaySection(
    val date: LocalDate,
    val header: DayHeaderLabel,
    val isToday: Boolean,
    val isFuture: Boolean = false,
    val showMonthHeader: Boolean,
    val yearMonth: YearMonth,
    val entries: List<LogEntry>,
    val plannedEntries: List<PlannedEntry> = emptyList(),
    val dayBalance: DayBalanceSummary? = null,
    val entryBalances: Map<Long, SlotBalanceSummary> = emptyMap(),
    val plannedBalances: Map<Long, SlotBalanceSummary> = emptyMap()
)

data class CalendarWeekDay(
    val date: LocalDate,
    val isToday: Boolean,
    val entries: List<LogEntry>,
    val plannedEntries: List<PlannedEntry> = emptyList()
)

data class CalendarWeekSection(
    val weekStart: LocalDate,
    val weekEnd: LocalDate,
    val isCurrentWeek: Boolean,
    val days: List<CalendarWeekDay>
)

data class MonthDaySummary(
    val date: LocalDate,
    val isToday: Boolean,
    val isFuture: Boolean = false,
    val foodCount: Int,
    val drinkCount: Int,
    val plannedCount: Int = 0
) {
    val totalCount: Int get() = foodCount + drinkCount
    val hasAnyActivity: Boolean get() = totalCount > 0 || plannedCount > 0
}

data class CalendarMonthSection(
    val yearMonth: YearMonth,
    val firstDayOfWeek: DayOfWeek,
    val leadingEmptyCells: Int,
    val days: List<MonthDaySummary>
)

data class CalendarScrollCommand(
    val id: Long,
    val level: CalendarZoomLevel,
    val targetDate: LocalDate,
    val focalFraction: Float = 0f,
    val animate: Boolean = false
)

object CalendarProjector {
    private const val DAYS_IN_WEEK = 7

    fun weekStart(date: LocalDate, firstDayOfWeek: DayOfWeek): LocalDate {
        val offset = (date.dayOfWeek.value - firstDayOfWeek.value + DAYS_IN_WEEK) % DAYS_IN_WEEK
        return date.minusDays(offset.toLong())
    }

    fun buildDaySections(
        entries: List<LogEntry>,
        today: LocalDate,
        zoneId: ZoneId,
        includeEmptyTodayAnchor: Boolean,
        plannedEntries: List<PlannedEntry> = emptyList()
    ): List<CalendarDaySection> {
        if (entries.isEmpty() && plannedEntries.isEmpty()) return emptyList()

        val groupedEntries = LinkedHashMap<LocalDate, MutableList<LogEntry>>()
        val groupedPlanned = LinkedHashMap<LocalDate, MutableList<PlannedEntry>>()
        val allDates = LinkedHashSet<LocalDate>()

        for (entry in entries) {
            val localDate = entry.consumedAt.atZone(zoneId).toLocalDate()
            allDates.add(localDate)
            groupedEntries.getOrPut(localDate) { ArrayList() }.add(entry)
        }
        for (plan in plannedEntries) {
            allDates.add(plan.plannedDate)
            groupedPlanned.getOrPut(plan.plannedDate) { ArrayList() }.add(plan)
        }
        if (includeEmptyTodayAnchor) {
            allDates.add(today)
        }

        val sortedDates = allDates.sortedDescending()
        return sortedDates.mapIndexed { index, date ->
            val ym = YearMonth.from(date)
            val prevYm = if (index > 0) YearMonth.from(sortedDates[index - 1]) else null
            CalendarDaySection(
                date = date,
                header = DateTimeFormatting.dayHeader(date = date, today = today),
                isToday = date == today,
                isFuture = date.isAfter(today),
                showMonthHeader = prevYm != null && ym != prevYm,
                yearMonth = ym,
                entries = groupedEntries[date].orEmpty(),
                plannedEntries = groupedPlanned[date].orEmpty().sortedWith(PLANNED_IN_DAY_COMPARATOR)
            )
        }
    }

    fun buildWeekSections(
        entries: List<LogEntry>,
        today: LocalDate,
        zoneId: ZoneId,
        firstDayOfWeek: DayOfWeek,
        includeEmptyCurrentWeek: Boolean,
        plannedEntries: List<PlannedEntry> = emptyList()
    ): List<CalendarWeekSection> {
        if (entries.isEmpty() && plannedEntries.isEmpty()) return emptyList()

        val entriesByWeekAndDay = LinkedHashMap<LocalDate, LinkedHashMap<LocalDate, MutableList<LogEntry>>>()
        val plannedByWeekAndDay = LinkedHashMap<LocalDate, LinkedHashMap<LocalDate, MutableList<PlannedEntry>>>()
        val weekDays = LinkedHashMap<LocalDate, LinkedHashSet<LocalDate>>()

        for (entry in entries) {
            val localDate = entry.consumedAt.atZone(zoneId).toLocalDate()
            val start = weekStart(localDate, firstDayOfWeek)
            weekDays.getOrPut(start) { LinkedHashSet() }.add(localDate)
            entriesByWeekAndDay
                .getOrPut(start) { LinkedHashMap() }
                .getOrPut(localDate) { ArrayList() }
                .add(entry)
        }
        for (plan in plannedEntries) {
            val localDate = plan.plannedDate
            val start = weekStart(localDate, firstDayOfWeek)
            weekDays.getOrPut(start) { LinkedHashSet() }.add(localDate)
            plannedByWeekAndDay
                .getOrPut(start) { LinkedHashMap() }
                .getOrPut(localDate) { ArrayList() }
                .add(plan)
        }

        val currentWeekStart = weekStart(today, firstDayOfWeek)
        if (includeEmptyCurrentWeek && currentWeekStart !in weekDays) {
            weekDays[currentWeekStart] = linkedSetOf(today)
        }

        return weekDays.keys
            .sortedDescending()
            .map { start ->
                val days = weekDays.getValue(start)
                    .sortedDescending()
                    .map { date ->
                        CalendarWeekDay(
                            date = date,
                            isToday = date == today,
                            entries = entriesByWeekAndDay[start]?.get(date).orEmpty(),
                            plannedEntries = plannedByWeekAndDay[start]?.get(date).orEmpty()
                                .sortedWith(PLANNED_IN_DAY_COMPARATOR)
                        )
                    }
                CalendarWeekSection(
                    weekStart = start,
                    weekEnd = start.plusDays((DAYS_IN_WEEK - 1).toLong()),
                    isCurrentWeek = start == currentWeekStart,
                    days = days
                )
            }
    }

    fun buildMonthSections(
        entries: List<LogEntry>,
        today: LocalDate,
        zoneId: ZoneId,
        firstDayOfWeek: DayOfWeek,
        plannedEntries: List<PlannedEntry> = emptyList()
    ): List<CalendarMonthSection> {
        if (entries.isEmpty() && plannedEntries.isEmpty()) return emptyList()

        val foodCounts = HashMap<LocalDate, Int>()
        val drinkCounts = HashMap<LocalDate, Int>()
        val plannedCounts = HashMap<LocalDate, Int>()
        var minDate = today
        var maxDate = today

        for (entry in entries) {
            val date = entry.consumedAt.atZone(zoneId).toLocalDate()
            if (date < minDate) minDate = date
            if (date > maxDate) maxDate = date
            for (item in entry.items) {
                when (item.type) {
                    ItemType.FOOD -> foodCounts[date] = (foodCounts[date] ?: 0) + 1
                    ItemType.DRINK -> drinkCounts[date] = (drinkCounts[date] ?: 0) + 1
                }
            }
        }
        for (plan in plannedEntries) {
            val date = plan.plannedDate
            if (date < minDate) minDate = date
            if (date > maxDate) maxDate = date
            plannedCounts[date] = (plannedCounts[date] ?: 0) + 1
        }

        val latestMonth = YearMonth.from(maxDate)
        val earliestMonth = YearMonth.from(minDate)
        val months = ArrayList<CalendarMonthSection>()
        var current = latestMonth
        while (!current.isBefore(earliestMonth)) {
            val firstDay = current.atDay(1)
            val leadingEmptyCells = (firstDay.dayOfWeek.value - firstDayOfWeek.value + DAYS_IN_WEEK) % DAYS_IN_WEEK
            val days = (1..current.lengthOfMonth()).map { dayOfMonth ->
                val date = current.atDay(dayOfMonth)
                MonthDaySummary(
                    date = date,
                    isToday = date == today,
                    isFuture = date.isAfter(today),
                    foodCount = foodCounts[date] ?: 0,
                    drinkCount = drinkCounts[date] ?: 0,
                    plannedCount = plannedCounts[date] ?: 0
                )
            }
            months.add(
                CalendarMonthSection(
                    yearMonth = current,
                    firstDayOfWeek = firstDayOfWeek,
                    leadingEmptyCells = leadingEmptyCells,
                    days = days
                )
            )
            current = current.minusMonths(1)
        }
        return months
    }

    private val PLANNED_IN_DAY_COMPARATOR: Comparator<PlannedEntry> =
        compareBy<PlannedEntry> { it.effectiveTime }
            .thenBy { it.slot.ordinal }
            .thenBy { it.createdAt }
            .thenBy { it.id }

    fun findDayTargetIndex(daySections: List<CalendarDaySection>, anchorDate: LocalDate): Int {
        if (daySections.isEmpty()) return 0
        val exact = daySections.indexOfFirst { it.date == anchorDate }
        if (exact >= 0) return exact

        var bestIndex = 0
        var bestDistance = Long.MAX_VALUE
        for (index in daySections.indices) {
            val date = daySections[index].date
            val distance = abs(ChronoUnit.DAYS.between(date, anchorDate))
            if (distance < bestDistance || (distance == bestDistance && date > daySections[bestIndex].date)) {
                bestDistance = distance
                bestIndex = index
            }
        }
        return bestIndex
    }

    fun findWeekTargetIndex(weekSections: List<CalendarWeekSection>, anchorDate: LocalDate): Int {
        if (weekSections.isEmpty()) return 0
        val containing = weekSections.indexOfFirst { anchorDate in it.weekStart..it.weekEnd }
        if (containing >= 0) return containing

        var bestIndex = 0
        var bestDistance = Long.MAX_VALUE
        for (index in weekSections.indices) {
            val week = weekSections[index]
            val distance = when {
                anchorDate < week.weekStart -> ChronoUnit.DAYS.between(anchorDate, week.weekStart)
                anchorDate > week.weekEnd -> ChronoUnit.DAYS.between(week.weekEnd, anchorDate)
                else -> 0L
            }
            if (distance < bestDistance ||
                (distance == bestDistance && week.weekStart > weekSections[bestIndex].weekStart)
            ) {
                bestDistance = distance
                bestIndex = index
            }
        }
        return bestIndex
    }

    fun findMonthTargetIndex(monthSections: List<CalendarMonthSection>, anchorDate: LocalDate): Int {
        if (monthSections.isEmpty()) return 0
        val target = YearMonth.from(anchorDate)
        val exact = monthSections.indexOfFirst { it.yearMonth == target }
        if (exact >= 0) return exact
        return if (target.isAfter(monthSections.first().yearMonth)) 0 else monthSections.lastIndex
    }
}

data class PinchStepResult(
    val committedLevel: CalendarZoomLevel?,
    val nextCumulativeScale: Float,
    val previewTarget: CalendarZoomLevel?,
    val previewProgress: Float,
    val visualScale: Float
)

object CalendarPinchStateMachine {
    const val ZOOM_OUT_COMMIT_SCALE = 0.78f
    const val ZOOM_OUT_RELEASE_SCALE = 0.86f
    const val ZOOM_IN_COMMIT_SCALE = 1.28f
    const val ZOOM_IN_RELEASE_SCALE = 1.16f
    private const val MAX_VISUAL_DELTA = 0.12f
    private const val MAX_RUBBER_BAND_DELTA = 0.04f
    private const val RUBBER_BAND_DAMPING = 0.15f

    fun evaluateStep(
        currentLevel: CalendarZoomLevel,
        cumulativeScale: Float,
        alreadyCommittedInGesture: Boolean = false
    ): PinchStepResult {
        if (alreadyCommittedInGesture) {
            return PinchStepResult(
                committedLevel = null,
                nextCumulativeScale = 1f,
                previewTarget = null,
                previewProgress = 0f,
                visualScale = 1f
            )
        }
        if (cumulativeScale < 1f) {
            val target = currentLevel.zoomOut()
            if (target == null) {
                val damped = (1f - (1f - cumulativeScale) * RUBBER_BAND_DAMPING)
                    .coerceAtLeast(1f - MAX_RUBBER_BAND_DELTA)
                return PinchStepResult(
                    committedLevel = null,
                    nextCumulativeScale = cumulativeScale,
                    previewTarget = null,
                    previewProgress = 0f,
                    visualScale = damped
                )
            }
            if (cumulativeScale <= ZOOM_OUT_COMMIT_SCALE) {
                return PinchStepResult(
                    committedLevel = target,
                    nextCumulativeScale = 1f,
                    previewTarget = null,
                    previewProgress = 0f,
                    visualScale = 1f
                )
            }
            val progress = ((1f - cumulativeScale) / (1f - ZOOM_OUT_COMMIT_SCALE)).coerceIn(0f, 1f)
            return PinchStepResult(
                committedLevel = null,
                nextCumulativeScale = cumulativeScale,
                previewTarget = target,
                previewProgress = progress,
                visualScale = 1f - progress * MAX_VISUAL_DELTA
            )
        }

        if (cumulativeScale > 1f) {
            val target = currentLevel.zoomIn()
            if (target == null) {
                val damped = (1f + (cumulativeScale - 1f) * RUBBER_BAND_DAMPING)
                    .coerceAtMost(1f + MAX_RUBBER_BAND_DELTA)
                return PinchStepResult(
                    committedLevel = null,
                    nextCumulativeScale = cumulativeScale,
                    previewTarget = null,
                    previewProgress = 0f,
                    visualScale = damped
                )
            }
            if (cumulativeScale >= ZOOM_IN_COMMIT_SCALE) {
                return PinchStepResult(
                    committedLevel = target,
                    nextCumulativeScale = 1f,
                    previewTarget = null,
                    previewProgress = 0f,
                    visualScale = 1f
                )
            }
            val progress = ((cumulativeScale - 1f) / (ZOOM_IN_COMMIT_SCALE - 1f)).coerceIn(0f, 1f)
            return PinchStepResult(
                committedLevel = null,
                nextCumulativeScale = cumulativeScale,
                previewTarget = target,
                previewProgress = progress,
                visualScale = 1f + progress * MAX_VISUAL_DELTA
            )
        }

        return PinchStepResult(
            committedLevel = null,
            nextCumulativeScale = 1f,
            previewTarget = null,
            previewProgress = 0f,
            visualScale = 1f
        )
    }

    fun evaluateRelease(
        currentLevel: CalendarZoomLevel,
        cumulativeScale: Float,
        alreadyCommittedInGesture: Boolean = false
    ): CalendarZoomLevel? = if (alreadyCommittedInGesture) {
        null
    } else {
        when {
            cumulativeScale <= ZOOM_OUT_RELEASE_SCALE -> currentLevel.zoomOut()
            cumulativeScale >= ZOOM_IN_RELEASE_SCALE -> currentLevel.zoomIn()
            else -> null
        }
    }
}
