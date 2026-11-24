package fyi.morsel.ui.signals

import fyi.morsel.ui.common.DateTimeFormatting
import java.time.LocalTime
import java.util.Locale

internal enum class SignalCardTopic {
    MEAL_BALANCE,
    MEAL_TIMING,
    EATING_WINDOW,
    LOGGING_RHYTHM,
    FOOD_DRINK_CADENCE,
    PLACES_HABITS,
    LOGGING_HABITS
}

internal object SignalsFormatting {
    private const val MINUTES_PER_HOUR = 60
    private const val MINUTES_PER_DAY = 1440
    private const val MILLIS_PER_SECOND = 1000.0

    /** Formats a wall-clock minute of day (including extended `1440..1679` rollover minutes). */
    fun formatMinuteOfDay(minuteOfDay: Int, is24Hour: Boolean, locale: Locale): String {
        val normalized = ((minuteOfDay % MINUTES_PER_DAY) + MINUTES_PER_DAY) % MINUTES_PER_DAY
        val time = LocalTime.of(normalized / MINUTES_PER_HOUR, normalized % MINUTES_PER_HOUR)
        return DateTimeFormatting.formatLocalTime(time, is24Hour = is24Hour, locale = locale)
    }

    /** Formats an hour boundary (`0..23`) using the device clock setting and locale. */
    fun formatHour(hour: Int, is24Hour: Boolean, locale: Locale): String {
        val normalized = ((hour % 24) + 24) % 24
        return DateTimeFormatting.formatLocalTime(LocalTime.of(normalized, 0), is24Hour = is24Hour, locale = locale)
    }

    /** Formats a duration in minutes concisely, e.g. `10h 30m`, `14h`, or `45m`. */
    fun formatDurationMinutes(totalMinutes: Int): String {
        val safe = totalMinutes.coerceAtLeast(0)
        val hours = safe / MINUTES_PER_HOUR
        val minutes = safe % MINUTES_PER_HOUR
        return when {
            hours == 0 -> "${minutes}m"
            minutes == 0 -> "${hours}h"
            else -> "${hours}h ${minutes}m"
        }
    }

    /** Formats inference latency, e.g. `1.9s` or `450 ms`. */
    fun formatLatencyMs(latencyMs: Long, locale: Locale): String {
        val safe = latencyMs.coerceAtLeast(0L)
        return if (safe >= 1000L) {
            String.format(locale, "%.1fs", safe / MILLIS_PER_SECOND)
        } else {
            "$safe ms"
        }
    }

    fun formatOneDecimal(value: Float, locale: Locale): String = String.format(locale, "%.1f", value)
}
