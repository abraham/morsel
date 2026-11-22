package fyi.morsel.ui.common

import android.text.format.DateFormat
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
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
        val formatter = formatters.getOrPut(locale to "skeleton:$skeleton") {
            // The only allowed ofPattern call: the pattern comes from the locale, not a hard-coded string.
            @Suppress("ForbiddenMethodCall")
            DateTimeFormatter.ofPattern(DateFormat.getBestDateTimePattern(locale, skeleton), locale)
        }
        return date.format(formatter)
    }

    fun formatShortTime(instant: Instant, zoneId: ZoneId, locale: Locale = Locale.getDefault()): String {
        val formatter = formatters.getOrPut(locale to "time:short") {
            DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).withLocale(locale)
        }
        return instant.atZone(zoneId).format(formatter)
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
        instant.atZone(zoneId).toLocalDate().atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()

    /**
     * Combines a Material 3 DatePicker UTC-midnight selection with a local hour/minute into an [Instant].
     */
    fun combinePickedDateAndTime(utcDateMillis: Long, hour: Int, minute: Int, zoneId: ZoneId): Instant {
        val pickedDate = Instant.ofEpochMilli(utcDateMillis).atZone(ZoneOffset.UTC).toLocalDate()
        return pickedDate.atTime(hour, minute).atZone(zoneId).toInstant()
    }
}
