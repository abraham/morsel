package fyi.morsel.ui.common

import android.text.format.DateFormat
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.YearMonth
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.time.format.TextStyle
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

sealed interface DayHeaderLabel {
    data object Today : DayHeaderLabel
    data object Yesterday : DayHeaderLabel

    /** Formatted in the UI with the user's locale; the year is shown only outside the current year. */
    data class Date(val date: LocalDate, val includeYear: Boolean) : DayHeaderLabel
}

object DateTimeFormatting {
    // DateTimeFormatter is immutable and thread-safe, so one instance per locale/format is reused
    // instead of allocating a new formatter for every list row.
    private val formatters = ConcurrentHashMap<Pair<Locale, String>, DateTimeFormatter>()

    fun dayHeader(date: LocalDate, today: LocalDate): DayHeaderLabel = when (date) {
        today -> DayHeaderLabel.Today
        today.minusDays(1) -> DayHeaderLabel.Yesterday
        else -> DayHeaderLabel.Date(date, includeYear = date.year != today.year)
    }

    /** Formats a day like "Tue, Nov 17" (or "Di., 17. Nov.") using the locale's preferred field order. */
    fun formatDay(date: LocalDate, includeYear: Boolean, locale: Locale = Locale.getDefault()): String {
        val skeleton = if (includeYear) "EEEMMMdyyyy" else "EEEMMMd"
        return date.format(skeletonFormatter(skeleton, locale))
    }

    /** Formats a month heading like "November" or "November 2026" using the locale's preferred order. */
    fun formatMonthYear(yearMonth: YearMonth, includeYear: Boolean, locale: Locale = Locale.getDefault()): String {
        val skeleton = if (includeYear) "yMMMM" else "MMMM"
        return yearMonth.atDay(1).format(skeletonFormatter(skeleton, locale))
    }

    /** Formats a short month + day like "Nov 17" or "Nov 17, 2025". */
    fun formatMonthDay(date: LocalDate, includeYear: Boolean, locale: Locale = Locale.getDefault()): String {
        val skeleton = if (includeYear) "MMMdyyyy" else "MMMd"
        return date.format(skeletonFormatter(skeleton, locale))
    }

    /** Formats a full spoken date like "November 21, 2026" for accessibility announcements. */
    fun formatFullDate(date: LocalDate, locale: Locale = Locale.getDefault()): String =
        date.format(skeletonFormatter("MMMMdyyyy", locale))

    /** Formats a locale-aware week span like "Nov 15 – Nov 21" or "Dec 28, 2026 – Jan 3, 2027". */
    fun formatWeekRange(
        weekStart: LocalDate,
        weekEnd: LocalDate,
        currentYear: Int,
        locale: Locale = Locale.getDefault()
    ): String {
        val startIncludesYear = weekStart.year != currentYear && weekStart.year != weekEnd.year
        val endIncludesYear = weekEnd.year != currentYear || weekStart.year != weekEnd.year
        val startText = formatMonthDay(weekStart, includeYear = startIncludesYear, locale = locale)
        val endText = formatMonthDay(weekEnd, includeYear = endIncludesYear, locale = locale)
        return "$startText – $endText"
    }

    fun formatShortWeekday(dayOfWeek: DayOfWeek, locale: Locale = Locale.getDefault()): String =
        dayOfWeek.getDisplayName(TextStyle.SHORT_STANDALONE, locale)

    fun formatNarrowWeekday(dayOfWeek: DayOfWeek, locale: Locale = Locale.getDefault()): String =
        dayOfWeek.getDisplayName(TextStyle.NARROW_STANDALONE, locale)

    fun formatFullWeekday(dayOfWeek: DayOfWeek, locale: Locale = Locale.getDefault()): String =
        dayOfWeek.getDisplayName(TextStyle.FULL_STANDALONE, locale)

    fun orderedDaysOfWeek(firstDayOfWeek: DayOfWeek): List<DayOfWeek> =
        List(DAYS_IN_WEEK) { offset -> firstDayOfWeek.plus(offset.toLong()) }

    private fun skeletonFormatter(skeleton: String, locale: Locale): DateTimeFormatter =
        formatters.getOrPut(locale to "skeleton:$skeleton") {
            // The only allowed ofPattern call: the pattern comes from the locale, not a hard-coded string.
            @Suppress("ForbiddenMethodCall")
            DateTimeFormatter.ofPattern(DateFormat.getBestDateTimePattern(locale, skeleton), locale)
        }

    private const val DAYS_IN_WEEK = 7

    fun formatShortTime(instant: Instant, zoneId: ZoneId, locale: Locale = Locale.getDefault()): String {
        val formatter = formatters.getOrPut(locale to "time:short") {
            DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).withLocale(locale)
        }
        return instant.atZone(zoneId).format(formatter)
    }

    /** Formats a wall-clock [LocalTime] honoring the device's 12-hour vs. 24-hour preference and [locale]. */
    fun formatLocalTime(time: LocalTime, is24Hour: Boolean, locale: Locale = Locale.getDefault()): String {
        val skeleton = if (is24Hour) "Hm" else "hm"
        return time.format(skeletonFormatter(skeleton, locale))
    }

    fun formatMetadataDateTime(instant: Instant, zoneId: ZoneId, locale: Locale = Locale.getDefault()): String {
        val formatter = formatters.getOrPut(locale to "datetime:medium-short") {
            DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT).withLocale(locale)
        }
        return instant.atZone(zoneId).format(formatter)
    }

    /**
     * Converts a local [Instant] into the UTC-midnight epoch millis expected by Material 3 DatePicker.
     */
    fun toDatePickerUtcMillis(instant: Instant, zoneId: ZoneId): Long =
        toDatePickerUtcMillis(instant.atZone(zoneId).toLocalDate())

    /** Converts a civil [LocalDate] into the UTC-midnight epoch millis expected by Material 3 DatePicker. */
    fun toDatePickerUtcMillis(date: LocalDate): Long = date.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()

    /** Converts a Material 3 DatePicker UTC-midnight epoch millis selection into a civil [LocalDate]. */
    fun fromDatePickerUtcMillis(utcDateMillis: Long): LocalDate =
        Instant.ofEpochMilli(utcDateMillis).atZone(ZoneOffset.UTC).toLocalDate()

    /**
     * Combines a Material 3 DatePicker UTC-midnight selection with a local hour/minute into an [Instant].
     */
    fun combinePickedDateAndTime(utcDateMillis: Long, hour: Int, minute: Int, zoneId: ZoneId): Instant {
        val pickedDate = Instant.ofEpochMilli(utcDateMillis).atZone(ZoneOffset.UTC).toLocalDate()
        return pickedDate.atTime(hour, minute).atZone(zoneId).toInstant()
    }
}
