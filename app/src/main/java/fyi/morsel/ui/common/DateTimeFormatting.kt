package fyi.morsel.ui.common

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

sealed interface DayHeaderLabel {
    data object Today : DayHeaderLabel
    data object Yesterday : DayHeaderLabel
    data class Formatted(val text: String) : DayHeaderLabel
}

object DateTimeFormatting {
    fun dayHeader(date: LocalDate, today: LocalDate, locale: Locale = Locale.getDefault()): DayHeaderLabel =
        when (date) {
            today -> DayHeaderLabel.Today

            today.minusDays(1) -> DayHeaderLabel.Yesterday

            else -> {
                val pattern = if (date.year == today.year) "EEE, MMM d" else "EEE, MMM d, yyyy"
                val formatter = DateTimeFormatter.ofPattern(pattern, locale)
                DayHeaderLabel.Formatted(date.format(formatter))
            }
        }

    fun formatShortTime(instant: Instant, zoneId: ZoneId, locale: Locale = Locale.getDefault()): String {
        val formatter = DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).withLocale(locale)
        return instant.atZone(zoneId).format(formatter)
    }

    fun formatMetadataDateTime(instant: Instant, zoneId: ZoneId, locale: Locale = Locale.getDefault()): String {
        val formatter = DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)
            .withLocale(locale)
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
