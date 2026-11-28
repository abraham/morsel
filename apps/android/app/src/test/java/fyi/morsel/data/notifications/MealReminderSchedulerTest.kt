package fyi.morsel.data.notifications

import fyi.morsel.data.EntryRepository
import fyi.morsel.data.FakeEntryDao
import fyi.morsel.data.ItemType
import fyi.morsel.data.MutableClock
import fyi.morsel.data.NewItemInput
import fyi.morsel.data.RecordingTransactionRunner
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MealReminderSchedulerTest {
    private val chicago = ZoneId.of("America/Chicago")

    @Test
    fun schedule_usesInexactByDefaultAndExactWhenAllowedWithSecurityFallback() = runTest {
        val now = ZonedDateTime.of(2026, 11, 21, 7, 0, 0, 0, chicago).toInstant()
        val store = InMemoryMealReminderStore()
        store.setEnabled(MealReminderSlot.BREAKFAST, true)
        val alarmClient = FakeMealAlarmClient(exactAllowed = false)
        val scheduler = MealReminderScheduler(
            store = store,
            alarmClient = alarmClient,
            clock = MutableClock(now, chicago),
            zoneIdProvider = { chicago }
        )

        scheduler.rescheduleAll()
        val expectedMillis = ZonedDateTime.of(2026, 11, 21, 8, 0, 0, 0, chicago).toInstant().toEpochMilli()
        assertEquals(expectedMillis, alarmClient.inexactAlarms[MealReminderSlot.BREAKFAST])
        assertNull(alarmClient.exactAlarms[MealReminderSlot.BREAKFAST])

        // Granting exact alarms upgrades delivery.
        alarmClient.clearRecorded()
        alarmClient.exactAllowed = true
        scheduler.rescheduleAll()
        assertEquals(expectedMillis, alarmClient.exactAlarms[MealReminderSlot.BREAKFAST])
        assertNull(alarmClient.inexactAlarms[MealReminderSlot.BREAKFAST])

        // Revoking exact alarms mid-call (SecurityException) falls back to inexact.
        alarmClient.clearRecorded()
        alarmClient.throwOnExact = true
        scheduler.rescheduleAll()
        assertEquals(expectedMillis, alarmClient.inexactAlarms[MealReminderSlot.BREAKFAST])
    }

    @Test
    fun smartSuppression_skipsTodayForRecentFoodOnlyAndRearmsWhenFoodDeleted() = runTest {
        // 11:00 local; Lunch is scheduled for 12:00 local (suppression window: 10:30..12:15).
        val now = ZonedDateTime.of(2026, 11, 21, 11, 0, 0, 0, chicago).toInstant()
        val clock = MutableClock(now, chicago)
        val repository = EntryRepository(FakeEntryDao(), RecordingTransactionRunner(), clock)
        val store = InMemoryMealReminderStore()
        store.setEnabled(MealReminderSlot.LUNCH, true)
        val alarmClient = FakeMealAlarmClient()
        val scheduler = MealReminderScheduler(
            store = store,
            alarmClient = alarmClient,
            hasFoodConsumedBetween = { start, end -> repository.hasFoodConsumedBetween(start, end) },
            clock = clock,
            zoneIdProvider = { chicago }
        )

        val todayLunch = ZonedDateTime.of(2026, 11, 21, 12, 0, 0, 0, chicago).toInstant().toEpochMilli()
        val tomorrowLunch = ZonedDateTime.of(2026, 11, 22, 12, 0, 0, 0, chicago).toInstant().toEpochMilli()

        // Logging only a drink inside the window does not suppress lunch.
        repository.createEntry(
            consumedAt = ZonedDateTime.of(2026, 11, 21, 11, 15, 0, 0, chicago).toInstant(),
            items = listOf(NewItemInput(type = ItemType.DRINK, description = "Sparkling water"))
        )
        // Logging food more than 90 minutes before lunch (10:15) also does not suppress lunch.
        repository.createEntry(
            consumedAt = ZonedDateTime.of(2026, 11, 21, 10, 15, 0, 0, chicago).toInstant(),
            items = listOf(NewItemInput(type = ItemType.FOOD, description = "Early snack"))
        )
        scheduler.rescheduleAll()
        assertEquals(todayLunch, alarmClient.inexactAlarms[MealReminderSlot.LUNCH])

        // Logging food within 90 minutes before lunch (11:10) advances today's lunch alarm to tomorrow.
        val lunchId = repository.createEntry(
            consumedAt = ZonedDateTime.of(2026, 11, 21, 11, 10, 0, 0, chicago).toInstant(),
            items = listOf(NewItemInput(type = ItemType.FOOD, description = "Early sandwich"))
        )
        scheduler.rescheduleAll()
        assertEquals(tomorrowLunch, alarmClient.inexactAlarms[MealReminderSlot.LUNCH])
        assertTrue(MealReminderSlot.LUNCH in alarmClient.cancelledNotifications)

        // Deleting that food entry while today's lunch is still ahead re-arms today's alarm.
        repository.deleteEntry(lunchId)
        scheduler.rescheduleAll()
        assertEquals(todayLunch, alarmClient.inexactAlarms[MealReminderSlot.LUNCH])
    }

    @Test
    fun disableAndCancelAllAndClear_cancelAlarmsAndResetStore() = runTest {
        val now = ZonedDateTime.of(2026, 11, 21, 7, 0, 0, 0, chicago).toInstant()
        val store = InMemoryMealReminderStore()
        store.setEnabled(MealReminderSlot.BREAKFAST, true)
        store.setTime(MealReminderSlot.DINNER, LocalTime.of(19, 15))
        store.setEnabled(MealReminderSlot.DINNER, true)
        val alarmClient = FakeMealAlarmClient()
        val scheduler = MealReminderScheduler(
            store = store,
            alarmClient = alarmClient,
            clock = MutableClock(now, chicago),
            zoneIdProvider = { chicago }
        )

        scheduler.rescheduleAll()
        assertEquals(2, alarmClient.inexactAlarms.size)

        store.setEnabled(MealReminderSlot.BREAKFAST, false)
        scheduler.rescheduleSlot(MealReminderSlot.BREAKFAST)
        assertTrue(MealReminderSlot.BREAKFAST in alarmClient.cancelledAlarms)
        assertTrue(MealReminderSlot.BREAKFAST in alarmClient.cancelledNotifications)

        scheduler.cancelAllAndClear()
        assertEquals(MealReminderSlot.entries.toSet(), alarmClient.cancelledAlarms)
        assertEquals(0, store.getSchedule().enabledCount)
        assertFalse(store.getSchedule().configFor(MealReminderSlot.DINNER).enabled)
        assertEquals(LocalTime.of(18, 0), store.getSchedule().configFor(MealReminderSlot.DINNER).time)
    }

    @Test
    fun dismissNotification_cancelsOnlyTargetSlotNotificationWithoutCancellingAlarm() = runTest {
        val now = ZonedDateTime.of(2026, 11, 21, 7, 0, 0, 0, chicago).toInstant()
        val store = InMemoryMealReminderStore()
        store.setEnabled(MealReminderSlot.BREAKFAST, true)
        store.setEnabled(MealReminderSlot.LUNCH, true)
        val alarmClient = FakeMealAlarmClient()
        val scheduler = MealReminderScheduler(
            store = store,
            alarmClient = alarmClient,
            clock = MutableClock(now, chicago),
            zoneIdProvider = { chicago }
        )

        scheduler.rescheduleAll()
        alarmClient.cancelledNotifications.clear()
        alarmClient.cancelledAlarms.clear()

        scheduler.dismissNotification(MealReminderSlot.BREAKFAST)

        assertEquals(setOf(MealReminderSlot.BREAKFAST), alarmClient.cancelledNotifications)
        assertTrue(alarmClient.cancelledAlarms.isEmpty())
        assertTrue(MealReminderSlot.BREAKFAST in alarmClient.inexactAlarms)
        assertTrue(MealReminderSlot.LUNCH in alarmClient.inexactAlarms)
    }

    private class FakeMealAlarmClient(var exactAllowed: Boolean = false) : MealAlarmClient {
        val inexactAlarms = LinkedHashMap<MealReminderSlot, Long>()
        val exactAlarms = LinkedHashMap<MealReminderSlot, Long>()
        val cancelledAlarms = LinkedHashSet<MealReminderSlot>()
        val cancelledNotifications = LinkedHashSet<MealReminderSlot>()
        var throwOnExact: Boolean = false

        fun clearRecorded() {
            inexactAlarms.clear()
            exactAlarms.clear()
            cancelledAlarms.clear()
            cancelledNotifications.clear()
        }

        override fun canScheduleExactAlarms(): Boolean = exactAllowed

        override fun scheduleInexact(slot: MealReminderSlot, triggerAtMillis: Long) {
            inexactAlarms[slot] = triggerAtMillis
        }

        override fun scheduleExact(slot: MealReminderSlot, triggerAtMillis: Long) {
            if (throwOnExact) throw SecurityException("exact alarm revoked")
            exactAlarms[slot] = triggerAtMillis
        }

        override fun cancelAlarm(slot: MealReminderSlot) {
            cancelledAlarms += slot
            inexactAlarms.remove(slot)
            exactAlarms.remove(slot)
        }

        override fun cancelNotification(slot: MealReminderSlot) {
            cancelledNotifications += slot
        }
    }
}
