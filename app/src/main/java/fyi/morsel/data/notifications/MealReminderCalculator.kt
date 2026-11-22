package fyi.morsel.data.notifications

import java.time.Duration
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

object MealReminderCalculator {
    val SUPPRESSION_WINDOW: Duration = Duration.ofMinutes(90)
    val POST_TRIGGER_GRACE: Duration = Duration.ofMinutes(15)

    fun nextTriggerTime(slotTime: LocalTime, now: Instant, zoneId: ZoneId, skipToday: Boolean = false): ZonedDateTime {
        val nowZoned = now.atZone(zoneId)
        val today = nowZoned.toLocalDate()
        val initialDate = if (skipToday) today.plusDays(1) else today
        val candidate = ZonedDateTime.of(initialDate, slotTime, zoneId)
        return if (!skipToday && !candidate.toInstant().isAfter(now)) {
            ZonedDateTime.of(today.plusDays(1), slotTime, zoneId)
        } else {
            candidate
        }
    }

    fun suppressionWindowFor(triggerTime: Instant): Pair<Instant, Instant> =
        triggerTime.minus(SUPPRESSION_WINDOW) to triggerTime.plus(POST_TRIGGER_GRACE)
}
