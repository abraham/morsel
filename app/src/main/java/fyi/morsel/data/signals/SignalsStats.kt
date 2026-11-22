package fyi.morsel.data.signals

import fyi.morsel.data.LogEntry
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.math.roundToLong

internal const val DAY_ROLLOVER_HOUR: Int = 4
internal const val MINUTES_PER_DAY: Int = 1440

internal data class ProjectedEntry(
    val entry: LogEntry,
    val calendarDate: LocalDate,
    val calendarHour: Int,
    val logicalDate: LocalDate,
    val logicalMinute: Int
)

internal fun projectEntry(entry: LogEntry, zoneId: ZoneId): ProjectedEntry {
    val zdt = entry.consumedAt.atZone(zoneId)
    val calendarDate = zdt.toLocalDate()
    val hour = zdt.hour
    val minuteOfDay = hour * 60 + zdt.minute
    val logicalDate = if (hour < DAY_ROLLOVER_HOUR) calendarDate.minusDays(1) else calendarDate
    val logicalMinute = if (hour < DAY_ROLLOVER_HOUR) minuteOfDay + MINUTES_PER_DAY else minuteOfDay
    return ProjectedEntry(
        entry = entry,
        calendarDate = calendarDate,
        calendarHour = hour,
        logicalDate = logicalDate,
        logicalMinute = logicalMinute
    )
}

internal fun medianInt(sorted: List<Int>): Int {
    require(sorted.isNotEmpty()) { "Cannot compute median of empty list" }
    val mid = sorted.size / 2
    return if (sorted.size % 2 == 1) {
        sorted[mid]
    } else {
        ((sorted[mid - 1] + sorted[mid]) / 2.0).roundToInt()
    }
}

internal fun medianLong(sorted: List<Long>): Long {
    require(sorted.isNotEmpty()) { "Cannot compute median of empty list" }
    val mid = sorted.size / 2
    return if (sorted.size % 2 == 1) {
        sorted[mid]
    } else {
        ((sorted[mid - 1].toDouble() + sorted[mid].toDouble()) / 2.0).roundToLong()
    }
}

internal fun madInt(sorted: List<Int>, median: Int = medianInt(sorted)): Int {
    val deviations = sorted.map { abs(it - median) }.sorted()
    return medianInt(deviations)
}

internal fun quartilesInt(sorted: List<Int>): Pair<Int, Int> {
    require(sorted.isNotEmpty()) { "Cannot compute quartiles of empty list" }
    if (sorted.size == 1) return sorted[0] to sorted[0]
    val mid = sorted.size / 2
    val lower = sorted.subList(0, mid)
    val upper = sorted.subList((sorted.size + 1) / 2, sorted.size)
    return medianInt(lower) to medianInt(upper)
}

/**
 * Largest-remainder (Hamilton) allocation so integer percentages across buckets always sum to 100.
 */
internal fun allocatePercentages(counts: List<Int>): List<Int> {
    val total = counts.sum()
    if (total <= 0) return List(counts.size) { 0 }
    val exact = counts.map { it * 100.0 / total }
    val floored = exact.map { floor(it).toInt() }.toMutableList()
    var remaining = 100 - floored.sum()
    val order = exact.indices.sortedWith(
        compareByDescending<Int> { exact[it] - floored[it] }.thenBy { it }
    )
    var cursor = 0
    while (remaining > 0 && cursor < order.size) {
        floored[order[cursor]] += 1
        remaining -= 1
        cursor += 1
    }
    return floored
}
