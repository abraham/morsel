package fyi.morsel.data.notifications

import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class MealReminderCalculatorTest {
    @Test
    fun defaultSchedule_hasFiveCanonicalSlotsDisabledAtDefaultTimes() {
        val schedule = MealReminderSchedule.default()

        assertEquals(
            listOf(
                MealReminderSlot.BREAKFAST to LocalTime.of(8, 0),
                MealReminderSlot.MORNING_SNACK to LocalTime.of(10, 30),
                MealReminderSlot.LUNCH to LocalTime.of(12, 0),
                MealReminderSlot.AFTERNOON_SNACK to LocalTime.of(15, 30),
                MealReminderSlot.DINNER to LocalTime.of(18, 0)
            ),
            schedule.reminders.map { it.slot to it.time }
        )
        schedule.reminders.forEach { assertFalse(it.enabled) }
        assertEquals(0, schedule.enabledCount)
    }

    @Test
    fun nextTriggerTime_schedulesTodayBeforeSlotAndTomorrowAtOrAfterSlot() {
        val chicago = ZoneId.of("America/Chicago")
        val lunch = LocalTime.of(12, 0)

        val beforeLunch = ZonedDateTime.of(2026, 11, 21, 11, 59, 0, 0, chicago).toInstant()
        assertEquals(
            ZonedDateTime.of(2026, 11, 21, 12, 0, 0, 0, chicago),
            MealReminderCalculator.nextTriggerTime(lunch, beforeLunch, chicago)
        )

        val exactlyLunch = ZonedDateTime.of(2026, 11, 21, 12, 0, 0, 0, chicago).toInstant()
        assertEquals(
            ZonedDateTime.of(2026, 11, 22, 12, 0, 0, 0, chicago),
            MealReminderCalculator.nextTriggerTime(lunch, exactlyLunch, chicago)
        )

        val afterLunch = ZonedDateTime.of(2026, 11, 21, 14, 15, 0, 0, chicago).toInstant()
        assertEquals(
            ZonedDateTime.of(2026, 11, 22, 12, 0, 0, 0, chicago),
            MealReminderCalculator.nextTriggerTime(lunch, afterLunch, chicago)
        )
    }

    @Test
    fun nextTriggerTime_skipTodayAlwaysAdvancesToTomorrow() {
        val chicago = ZoneId.of("America/Chicago")
        val morning = ZonedDateTime.of(2026, 11, 21, 7, 0, 0, 0, chicago).toInstant()

        val next = MealReminderCalculator.nextTriggerTime(
            slotTime = LocalTime.of(8, 0),
            now = morning,
            zoneId = chicago,
            skipToday = true
        )

        assertEquals(LocalDate.of(2026, 11, 22), next.toLocalDate())
        assertEquals(LocalTime.of(8, 0), next.toLocalTime())
    }

    @Test
    fun nextTriggerTime_handlesDstSpringForwardGapAndFallBackOverlapAndTimezoneChanges() {
        val chicago = ZoneId.of("America/Chicago")

        // 2026-03-08 springs forward from 02:00 CST -> 03:00 CDT; 02:30 shifts forward cleanly to 03:30 CDT.
        val beforeSpringGap = ZonedDateTime.of(2026, 3, 8, 1, 0, 0, 0, chicago).toInstant()
        val springTrigger = MealReminderCalculator.nextTriggerTime(LocalTime.of(2, 30), beforeSpringGap, chicago)
        assertEquals(LocalDate.of(2026, 3, 8), springTrigger.toLocalDate())
        assertEquals(LocalTime.of(3, 30), springTrigger.toLocalTime())

        // 2026-11-01 falls back from 02:00 CDT -> 01:00 CST; 08:00 stays 08:00 local wall clock.
        val beforeFallBack = ZonedDateTime.of(2026, 11, 1, 0, 30, 0, 0, chicago).toInstant()
        val fallTrigger = MealReminderCalculator.nextTriggerTime(LocalTime.of(8, 0), beforeFallBack, chicago)
        assertEquals(ZonedDateTime.of(2026, 11, 1, 8, 0, 0, 0, chicago), fallTrigger)

        // Switching timezone resolves the same wall-clock time in the new zone.
        val tokyo = ZoneId.of("Asia/Tokyo")
        val now = Instant.parse("2026-11-21T02:00:00Z") // 11:00 in Tokyo
        val tokyoLunch = MealReminderCalculator.nextTriggerTime(LocalTime.of(12, 0), now, tokyo)
        assertEquals(ZonedDateTime.of(2026, 11, 21, 12, 0, 0, 0, tokyo), tokyoLunch)
    }
}
