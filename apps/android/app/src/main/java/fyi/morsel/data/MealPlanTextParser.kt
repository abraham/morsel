package fyi.morsel.data

import androidx.annotation.Keep
import fyi.morsel.data.parser.ItemTextPipeline
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.temporal.TemporalAdjusters
import java.util.Locale

@Keep
enum class ParseConfidence {
    HIGH,
    PARTIAL,
    LOW
}

data class PlannedEntryItemDraft(val type: ItemType = ItemType.FOOD, val description: String = "")

data class ParsedMealPlanDraft(
    val items: List<PlannedEntryItemDraft>,
    val slot: EntrySlot?,
    val plannedTime: LocalTime?,
    val schedule: PlannedScheduleSpec?,
    val confidence: ParseConfidence
)

/**
 * Tier 1 deterministic natural-language parser for meal planning quick input.
 * Runs completely on-device with no ML model required.
 */
object MealPlanTextParser {
    private val SLOT_PATTERNS: List<Pair<Regex, EntrySlot>> = listOf(
        Regex("""(?i)\bmorning\s+snacks?\b""") to EntrySlot.MORNING_SNACK,
        Regex("""(?i)\bafternoon\s+snacks?\b""") to EntrySlot.AFTERNOON_SNACK,
        Regex("""(?i)\bbreakfasts?\b""") to EntrySlot.BREAKFAST,
        Regex("""(?i)\blunch(?:es)?\b""") to EntrySlot.LUNCH,
        Regex("""(?i)\b(?:dinners?|suppers?)\b""") to EntrySlot.DINNER
    )

    private val TIME_12H_REGEX = Regex("""(?i)\b(?:at\s+)?(1[0-2]|0?[1-9])(?::([0-5]\d))?\s*(a\.?m\.?|p\.?m\.?)\b""")
    private val TIME_24H_REGEX = Regex("""(?i)\bat\s+([01]?\d|2[0-3]):([0-5]\d)\b""")

    private val NEXT_N_DAYS_REGEX = Regex("""(?i)\b(?:for\s+)?(?:the\s+)?next\s+(\d{1,3})\s+days?\b""")
    private val FOR_N_DAYS_REGEX = Regex("""(?i)\bfor\s+(\d{1,3})\s+days?\b""")
    private val FOR_N_WEEKS_REGEX = Regex("""(?i)\bfor\s+(?:the\s+next\s+)?(\d{1,2})\s+weeks?\b""")
    private val NEXT_WEEK_REGEX = Regex("""(?i)\bnext\s+week\b""")
    private val THIS_WEEK_REGEX = Regex("""(?i)\bthis\s+week\b""")
    private val TOMORROW_REGEX = Regex("""(?i)\btomorrow\b""")
    private val TODAY_REGEX = Regex("""(?i)\btoday\b""")
    private val WEEKDAYS_REGEX = Regex("""(?i)\b(?:on\s+weekdays|every\s+weekdays?|weekdays)\b""")
    private val WEEKENDS_REGEX = Regex("""(?i)\b(?:on\s+weekends|every\s+weekends?|weekends)\b""")

    private const val DAY_TOKEN =
        "(?:mon(?:days?)?|tue(?:s(?:days?)?)?|wed(?:nesdays?)?|thu(?:r(?:s(?:days?)?)?)?|" +
            "fri(?:days?)?|sat(?:urdays?)?|sun(?:days?)?)"

    private val DAY_RANGE_REGEX = Regex(
        """(?i)\b(?:on\s+|every\s+)?($DAY_TOKEN)\s*(?:-|–|—|\bto\b|\bthrough\b|\bthru\b)\s*($DAY_TOKEN)\b"""
    )
    private val DAY_LIST_REGEX = Regex(
        """(?i)\b(?:on\s+|every\s+)?($DAY_TOKEN(?:\s*,\s*(?:and\s+)?$DAY_TOKEN|\s+and\s+$DAY_TOKEN)+)\b"""
    )
    private val SINGLE_DAY_REGEX = Regex("""(?i)\b(?:(every|next|this|on)\s+)?($DAY_TOKEN)\b""")
    private val DAY_EXTRACT_REGEX = Regex("""(?i)\b($DAY_TOKEN)\b""")

    private val LEADING_FILLER_REGEX = Regex(
        """(?i)^(?:\s*(?:are\s+going\s+to\s+be|is\s+going\s+to\s+be|going\s+to\s+be|will\s+be|plan|for|every|on|at|to)\b[,;:\s-]*)+"""
    )
    private val TRAILING_FILLER_REGEX = Regex(
        """(?i)(?:[,;:\s-]*(?:are\s+going\s+to\s+be|is\s+going\s+to\s+be|going\s+to\s+be|will\s+be|for|every|on|at|the|next|this)\b)+\s*$"""
    )
    private val INTERNAL_FILLER_REGEX =
        Regex("""(?i)\b(?:are\s+going\s+to\s+be|is\s+going\s+to\s+be|going\s+to\s+be)\b""")
    private val EDGE_PUNCTUATION_REGEX = Regex("""^[\s,.;:\-–—]+|[\s,.;:\-–—]+$""")
    private val MULTI_SPACE_REGEX = Regex("""\s{2,}""")

    private val WEEKDAY_SET: Set<DayOfWeek> = setOf(
        DayOfWeek.MONDAY,
        DayOfWeek.TUESDAY,
        DayOfWeek.WEDNESDAY,
        DayOfWeek.THURSDAY,
        DayOfWeek.FRIDAY
    )
    private val WEEKEND_SET: Set<DayOfWeek> = setOf(DayOfWeek.SATURDAY, DayOfWeek.SUNDAY)

    fun parse(
        input: String,
        now: LocalDateTime,
        slotTimes: Map<EntrySlot, LocalTime> = emptyMap(),
        pipeline: ItemTextPipeline = ItemTextPipeline()
    ): ParsedMealPlanDraft {
        val raw = input.trim()
        if (raw.isEmpty()) {
            return ParsedMealPlanDraft(
                items = emptyList(),
                slot = null,
                plannedTime = null,
                schedule = null,
                confidence = ParseConfidence.LOW
            )
        }

        val rangesToRemove = ArrayList<IntRange>()

        // 1. Extract explicit time first so digits like "7:30am" aren't confused with day counts.
        val plannedTime = extractTime(raw, rangesToRemove)

        // 2. Extract meal slot.
        val slot = extractSlot(raw, rangesToRemove)

        // 3. Extract schedule (span / weekdays / single day).
        val effectiveSlot = slot ?: EntrySlot.BREAKFAST
        val effectiveSlotTime = plannedTime ?: slotTimes[effectiveSlot] ?: effectiveSlot.defaultTime
        val schedule = extractSchedule(
            text = raw,
            now = now,
            effectiveSlot = effectiveSlot,
            effectiveSlotTime = effectiveSlotTime,
            rangesToRemove = rangesToRemove
        )

        // 4. Remove matched clauses and clean up connector filler to recover the meal description.
        val description = extractDescription(raw, rangesToRemove)
        val items = if (description.isNotEmpty()) {
            listOf(
                PlannedEntryItemDraft(
                    type = pipeline.inferItemType(description),
                    description = description
                )
            )
        } else {
            emptyList()
        }

        val confidence = when {
            items.isNotEmpty() && slot != null && schedule != null -> ParseConfidence.HIGH
            items.isNotEmpty() && (slot != null || schedule != null || plannedTime != null) -> ParseConfidence.PARTIAL
            else -> ParseConfidence.LOW
        }

        return ParsedMealPlanDraft(
            items = items,
            slot = slot,
            plannedTime = plannedTime,
            schedule = schedule,
            confidence = confidence
        )
    }

    private fun extractTime(text: String, rangesToRemove: MutableList<IntRange>): LocalTime? {
        TIME_12H_REGEX.find(text)?.let { match ->
            val rawHour = match.groupValues[1].toInt()
            val minute = match.groupValues[2].takeIf { it.isNotEmpty() }?.toInt() ?: 0
            val meridiem = match.groupValues[3].lowercase(Locale.ROOT)
            val hour24 = when {
                meridiem.startsWith("a") && rawHour == 12 -> 0
                meridiem.startsWith("p") && rawHour < 12 -> rawHour + 12
                else -> rawHour
            }
            rangesToRemove.add(match.range)
            return LocalTime.of(hour24, minute)
        }
        TIME_24H_REGEX.find(text)?.let { match ->
            val hour = match.groupValues[1].toInt()
            val minute = match.groupValues[2].toInt()
            rangesToRemove.add(match.range)
            return LocalTime.of(hour, minute)
        }
        return null
    }

    private fun extractSlot(text: String, rangesToRemove: MutableList<IntRange>): EntrySlot? {
        for ((regex, slot) in SLOT_PATTERNS) {
            val match = regex.find(text)
            if (match != null) {
                rangesToRemove.add(match.range)
                return slot
            }
        }
        return null
    }

    private fun extractSchedule(
        text: String,
        now: LocalDateTime,
        effectiveSlot: EntrySlot,
        effectiveSlotTime: LocalTime,
        rangesToRemove: MutableList<IntRange>
    ): PlannedScheduleSpec? {
        val today = now.toLocalDate()
        val weekMatch = FOR_N_WEEKS_REGEX.find(text)
        val weekCount = weekMatch?.groupValues?.get(1)?.toIntOrNull()
            ?.coerceIn(1, PlannedEntryScheduleCalculator.MAX_WEEK_COUNT)

        // Relative "next N days" / "for N days".
        val nextDaysMatch = NEXT_N_DAYS_REGEX.find(text) ?: FOR_N_DAYS_REGEX.find(text)
        if (nextDaysMatch != null) {
            val count = nextDaysMatch.groupValues[1].toIntOrNull()
                ?.coerceIn(1, PlannedEntryScheduleCalculator.MAX_BATCH_DATES)
            if (count != null) {
                rangesToRemove.add(nextDaysMatch.range)
                val startDate = PlannedEntryScheduleCalculator.defaultStartDateForNextDays(
                    slot = effectiveSlot,
                    slotTime = effectiveSlotTime,
                    now = now
                )
                return PlannedScheduleSpec.Span(startDate = startDate, dayCount = count)
            }
        }

        // Weekdays / weekends keywords.
        WEEKDAYS_REGEX.find(text)?.let { match ->
            rangesToRemove.add(match.range)
            weekMatch?.let { rangesToRemove.add(it.range) }
            return PlannedScheduleSpec.Weekdays(
                startDate = today,
                daysOfWeek = WEEKDAY_SET,
                weekCount = weekCount ?: 1
            )
        }
        WEEKENDS_REGEX.find(text)?.let { match ->
            rangesToRemove.add(match.range)
            weekMatch?.let { rangesToRemove.add(it.range) }
            return PlannedScheduleSpec.Weekdays(
                startDate = today,
                daysOfWeek = WEEKEND_SET,
                weekCount = weekCount ?: 1
            )
        }

        // Day ranges like "Mon-Fri" or "Monday through Friday".
        DAY_RANGE_REGEX.find(text)?.let { match ->
            val startDay = parseDayOfWeek(match.groupValues[1])
            val endDay = parseDayOfWeek(match.groupValues[2])
            if (startDay != null && endDay != null) {
                rangesToRemove.add(match.range)
                weekMatch?.let { rangesToRemove.add(it.range) }
                return PlannedScheduleSpec.Weekdays(
                    startDate = today,
                    daysOfWeek = expandDayRange(startDay, endDay),
                    weekCount = weekCount ?: 1
                )
            }
        }

        // Explicit day lists like "Mon, Wed, Fri" or "Mon and Wed".
        DAY_LIST_REGEX.find(text)?.let { match ->
            val days = DAY_EXTRACT_REGEX.findAll(match.groupValues[1])
                .mapNotNull { parseDayOfWeek(it.groupValues[1]) }
                .toSet()
            if (days.size >= 2) {
                rangesToRemove.add(match.range)
                weekMatch?.let { rangesToRemove.add(it.range) }
                return PlannedScheduleSpec.Weekdays(
                    startDate = today,
                    daysOfWeek = days,
                    weekCount = weekCount ?: 1
                )
            }
        }

        // Tomorrow / today.
        TOMORROW_REGEX.find(text)?.let { match ->
            rangesToRemove.add(match.range)
            return PlannedScheduleSpec.SingleDay(today.plusDays(1))
        }
        TODAY_REGEX.find(text)?.let { match ->
            rangesToRemove.add(match.range)
            return PlannedScheduleSpec.SingleDay(today)
        }

        // Next week / this week.
        NEXT_WEEK_REGEX.find(text)?.let { match ->
            rangesToRemove.add(match.range)
            val nextMonday = today.with(TemporalAdjusters.next(DayOfWeek.MONDAY))
            return PlannedScheduleSpec.Span(startDate = nextMonday, dayCount = DAYS_IN_WEEK)
        }
        THIS_WEEK_REGEX.find(text)?.let { match ->
            rangesToRemove.add(match.range)
            val endOfWeek = today.with(TemporalAdjusters.nextOrSame(DayOfWeek.SUNDAY))
            val remainingDays = (endOfWeek.toEpochDay() - today.toEpochDay() + 1).toInt()
                .coerceIn(1, DAYS_IN_WEEK)
            return PlannedScheduleSpec.Span(startDate = today, dayCount = remainingDays)
        }

        // Single named weekday like "Friday" or "every Monday for 2 weeks".
        SINGLE_DAY_REGEX.find(text)?.let { match ->
            val qualifier = match.groupValues[1].lowercase(Locale.ROOT)
            val day = parseDayOfWeek(match.groupValues[2])
            if (day != null) {
                rangesToRemove.add(match.range)
                weekMatch?.let { rangesToRemove.add(it.range) }
                if (qualifier == "every" || weekCount != null) {
                    return PlannedScheduleSpec.Weekdays(
                        startDate = today,
                        daysOfWeek = setOf(day),
                        weekCount = weekCount ?: 1
                    )
                }
                val date = resolveSingleWeekday(
                    today = today,
                    day = day,
                    qualifier = qualifier,
                    now = now,
                    effectiveSlot = effectiveSlot,
                    effectiveSlotTime = effectiveSlotTime
                )
                return PlannedScheduleSpec.SingleDay(date)
            }
        }

        // Standalone "for N weeks" without specific days -> span of N * 7 days capped at 30.
        if (weekMatch != null && weekCount != null) {
            rangesToRemove.add(weekMatch.range)
            val startDate = PlannedEntryScheduleCalculator.defaultStartDateForNextDays(
                slot = effectiveSlot,
                slotTime = effectiveSlotTime,
                now = now
            )
            val dayCount = (weekCount * DAYS_IN_WEEK).coerceAtMost(PlannedEntryScheduleCalculator.MAX_BATCH_DATES)
            return PlannedScheduleSpec.Span(startDate = startDate, dayCount = dayCount)
        }

        return null
    }

    private fun resolveSingleWeekday(
        today: LocalDate,
        day: DayOfWeek,
        qualifier: String,
        now: LocalDateTime,
        effectiveSlot: EntrySlot,
        effectiveSlotTime: LocalTime
    ): LocalDate {
        if (qualifier == "next") {
            return today.with(TemporalAdjusters.next(day))
        }
        val candidate = today.with(TemporalAdjusters.nextOrSame(day))
        if (candidate == today) {
            val defaultStart = PlannedEntryScheduleCalculator.defaultStartDateForNextDays(
                slot = effectiveSlot,
                slotTime = effectiveSlotTime,
                now = now
            )
            if (defaultStart.isAfter(today)) {
                return today.plusWeeks(1)
            }
        }
        return candidate
    }

    private fun extractDescription(raw: String, rangesToRemove: List<IntRange>): String {
        val stripped = if (rangesToRemove.isEmpty()) {
            raw
        } else {
            val merged = mergeRanges(rangesToRemove)
            buildString(raw.length) {
                var cursor = 0
                for (range in merged) {
                    if (cursor < range.first) {
                        append(raw, cursor, range.first)
                        append(' ')
                    }
                    cursor = maxOf(cursor, range.last + 1)
                }
                if (cursor < raw.length) {
                    append(raw, cursor, raw.length)
                }
            }
        }

        var cleaned = INTERNAL_FILLER_REGEX.replace(stripped, " ")
        cleaned = MULTI_SPACE_REGEX.replace(cleaned, " ").trim()
        cleaned = EDGE_PUNCTUATION_REGEX.replace(cleaned, "").trim()
        // Strip leading and trailing connector words iteratively until stable.
        var previous: String
        do {
            previous = cleaned
            cleaned = LEADING_FILLER_REGEX.replace(cleaned, "")
            cleaned = TRAILING_FILLER_REGEX.replace(cleaned, "")
            cleaned = EDGE_PUNCTUATION_REGEX.replace(cleaned, "").trim()
        } while (cleaned != previous)

        cleaned = MULTI_SPACE_REGEX.replace(cleaned, " ").trim()
        if (cleaned.isEmpty()) return ""
        return cleaned.replaceFirstChar { ch ->
            if (ch.isLowerCase()) ch.titlecase(Locale.getDefault()) else ch.toString()
        }
    }

    private fun mergeRanges(ranges: List<IntRange>): List<IntRange> {
        val sorted = ranges.sortedBy { it.first }
        val merged = ArrayList<IntRange>(sorted.size)
        for (range in sorted) {
            val last = merged.lastOrNull()
            if (last == null || range.first > last.last + 1) {
                merged.add(range)
            } else {
                merged[merged.lastIndex] = last.first..maxOf(last.last, range.last)
            }
        }
        return merged
    }

    private fun parseDayOfWeek(token: String): DayOfWeek? = when {
        token.startsWith("mon", ignoreCase = true) -> DayOfWeek.MONDAY
        token.startsWith("tue", ignoreCase = true) -> DayOfWeek.TUESDAY
        token.startsWith("wed", ignoreCase = true) -> DayOfWeek.WEDNESDAY
        token.startsWith("thu", ignoreCase = true) -> DayOfWeek.THURSDAY
        token.startsWith("fri", ignoreCase = true) -> DayOfWeek.FRIDAY
        token.startsWith("sat", ignoreCase = true) -> DayOfWeek.SATURDAY
        token.startsWith("sun", ignoreCase = true) -> DayOfWeek.SUNDAY
        else -> null
    }

    private fun expandDayRange(start: DayOfWeek, end: DayOfWeek): Set<DayOfWeek> = buildSet {
        var current = start
        repeat(DAYS_IN_WEEK) {
            add(current)
            if (current == end) return@buildSet
            current = current.plus(1)
        }
    }

    private const val DAYS_IN_WEEK = 7
}
