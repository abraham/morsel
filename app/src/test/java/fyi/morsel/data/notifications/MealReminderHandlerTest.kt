package fyi.morsel.data.notifications

import fyi.morsel.data.EntrySlot
import fyi.morsel.data.ItemType
import fyi.morsel.data.MutableClock
import fyi.morsel.data.signals.RecordingSignalEventCollector
import fyi.morsel.data.signals.SignalEventType
import java.time.Instant
import java.time.ZoneOffset
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MealReminderHandlerTest {
    private val clock = MutableClock(Instant.parse("2026-11-22T12:00:00Z"), ZoneOffset.UTC)

    @Test
    fun disabledSlot_doesNotRescheduleOrPostNotification() = runTest {
        val store = InMemoryMealReminderStore()
        val alarmClient = RecordingAlarmClient()
        val scheduler = MealReminderScheduler(store, alarmClient, clock = clock)
        var queriedFood = false
        val posted = mutableListOf<MealReminderSlot>()
        val handler = MealReminderHandler(
            store = store,
            scheduler = scheduler,
            hasRecentFoodInWindow = { _, _ ->
                queriedFood = true
                false
            },
            postReminder = posted::add,
            clock = clock
        )

        handler.onReminderTriggered(MealReminderSlot.LUNCH, isDeviceLocked = false)

        assertTrue(alarmClient.scheduled.isEmpty())
        assertFalse(queriedFood)
        assertTrue(posted.isEmpty())
    }

    @Test
    fun unlockedDeviceWithRecentFood_reschedulesNextDayAndSuppressesNotification() = runTest {
        val store = InMemoryMealReminderStore()
        store.setEnabled(MealReminderSlot.LUNCH, true)
        val alarmClient = RecordingAlarmClient()
        val scheduler = MealReminderScheduler(store, alarmClient, clock = clock)
        val posted = mutableListOf<MealReminderSlot>()
        val signals = RecordingSignalEventCollector()
        val handler = MealReminderHandler(
            store = store,
            scheduler = scheduler,
            hasRecentFoodInWindow = { _, _ -> true },
            postReminder = posted::add,
            clock = clock,
            signalEventCollector = signals
        )

        handler.onReminderTriggered(MealReminderSlot.LUNCH, isDeviceLocked = false)

        assertEquals(listOf(MealReminderSlot.LUNCH), alarmClient.scheduled)
        assertTrue(posted.isEmpty())
        val event = signals.recorded.single()
        assertEquals(SignalEventType.REMINDER_SUPPRESSED, event.eventType)
        assertEquals(ItemType.FOOD, event.itemType)
        assertEquals(EntrySlot.LUNCH, event.slot)
    }

    @Test
    fun lockedDevice_reschedulesNextDayAndPostsWithoutQueryingEncryptedFoodLog() = runTest {
        val store = InMemoryMealReminderStore()
        store.setEnabled(MealReminderSlot.BREAKFAST, true)
        val alarmClient = RecordingAlarmClient()
        val scheduler = MealReminderScheduler(store, alarmClient, clock = clock)
        var queriedFood = false
        val posted = mutableListOf<MealReminderSlot>()
        val signals = RecordingSignalEventCollector()
        val handler = MealReminderHandler(
            store = store,
            scheduler = scheduler,
            hasRecentFoodInWindow = { _, _ ->
                queriedFood = true
                true
            },
            postReminder = posted::add,
            clock = clock,
            signalEventCollector = signals
        )

        handler.onReminderTriggered(MealReminderSlot.BREAKFAST, isDeviceLocked = true)

        assertEquals(listOf(MealReminderSlot.BREAKFAST), alarmClient.scheduled)
        assertFalse(queriedFood)
        assertEquals(listOf(MealReminderSlot.BREAKFAST), posted)
        assertTrue("Must not record or buffer signals while device is locked", signals.recorded.isEmpty())
    }

    @Test
    fun unlockedDeviceWithoutRecentFood_reschedulesAndPostsNotification() = runTest {
        val store = InMemoryMealReminderStore()
        store.setEnabled(MealReminderSlot.DINNER, true)
        val alarmClient = RecordingAlarmClient(exact = true)
        val scheduler = MealReminderScheduler(store, alarmClient, clock = clock)
        val posted = mutableListOf<MealReminderSlot>()
        val signals = RecordingSignalEventCollector()
        val handler = MealReminderHandler(
            store = store,
            scheduler = scheduler,
            hasRecentFoodInWindow = { _, _ -> false },
            postReminder = posted::add,
            clock = clock,
            signalEventCollector = signals
        )

        handler.onReminderTriggered(MealReminderSlot.DINNER, isDeviceLocked = false)

        assertEquals(listOf(MealReminderSlot.DINNER), alarmClient.scheduled)
        assertEquals(listOf(MealReminderSlot.DINNER), posted)
        val event = signals.recorded.single()
        assertEquals(SignalEventType.REMINDER_FIRED, event.eventType)
        assertEquals(ItemType.FOOD, event.itemType)
        assertEquals(EntrySlot.DINNER, event.slot)
        assertEquals(true, event.boolFlag)
    }

    @Test
    fun skipActionWhenUnlocked_dismissesNotificationArmsTomorrowAndSkipsTodaysPlannedSlot() = runTest {
        val store = InMemoryMealReminderStore()
        store.setEnabled(MealReminderSlot.BREAKFAST, true)
        val alarmClient = RecordingAlarmClient()
        val scheduler = MealReminderScheduler(store, alarmClient, clock = clock)
        val skippedPlannedSlots = mutableListOf<EntrySlot>()
        val handler = MealReminderHandler(
            store = store,
            scheduler = scheduler,
            hasRecentFoodInWindow = { _, _ -> false },
            postReminder = {},
            skipPlannedForSlotToday = { entrySlot ->
                skippedPlannedSlots += entrySlot
                1
            },
            clock = clock
        )

        handler.onReminderSkipped(MealReminderSlot.BREAKFAST, isDeviceLocked = false)

        assertEquals(listOf(MealReminderSlot.BREAKFAST), alarmClient.cancelledNotifications)
        assertEquals(listOf(MealReminderSlot.BREAKFAST), alarmClient.scheduled)
        assertEquals(listOf(EntrySlot.BREAKFAST), skippedPlannedSlots)
    }

    @Test
    fun skipActionWhenLocked_dismissesNotificationWithoutTouchingEncryptedPlannedEntries() = runTest {
        val store = InMemoryMealReminderStore()
        store.setEnabled(MealReminderSlot.LUNCH, true)
        val alarmClient = RecordingAlarmClient()
        val scheduler = MealReminderScheduler(store, alarmClient, clock = clock)
        var touchedEncryptedDb = false
        val handler = MealReminderHandler(
            store = store,
            scheduler = scheduler,
            hasRecentFoodInWindow = { _, _ -> false },
            postReminder = {},
            skipPlannedForSlotToday = {
                touchedEncryptedDb = true
                1
            },
            clock = clock
        )

        handler.onReminderSkipped(MealReminderSlot.LUNCH, isDeviceLocked = true)

        assertEquals(listOf(MealReminderSlot.LUNCH), alarmClient.cancelledNotifications)
        assertEquals(listOf(MealReminderSlot.LUNCH), alarmClient.scheduled)
        assertFalse(touchedEncryptedDb)
    }

    @Test
    fun skipActionWhenSlotDisabled_dismissesNotificationWithoutSchedulingAlarm() = runTest {
        val store = InMemoryMealReminderStore()
        val alarmClient = RecordingAlarmClient()
        val scheduler = MealReminderScheduler(store, alarmClient, clock = clock)
        val skippedPlannedSlots = mutableListOf<EntrySlot>()
        val handler = MealReminderHandler(
            store = store,
            scheduler = scheduler,
            hasRecentFoodInWindow = { _, _ -> false },
            postReminder = {},
            skipPlannedForSlotToday = { entrySlot ->
                skippedPlannedSlots += entrySlot
                1
            },
            clock = clock
        )

        handler.onReminderSkipped(MealReminderSlot.DINNER, isDeviceLocked = false)

        assertEquals(listOf(MealReminderSlot.DINNER), alarmClient.cancelledNotifications)
        assertTrue(alarmClient.scheduled.isEmpty())
        assertEquals(listOf(EntrySlot.DINNER), skippedPlannedSlots)
    }

    private class RecordingAlarmClient(private val exact: Boolean = false) : MealAlarmClient {
        val scheduled = mutableListOf<MealReminderSlot>()
        val cancelledNotifications = mutableListOf<MealReminderSlot>()

        override fun canScheduleExactAlarms(): Boolean = exact

        override fun scheduleInexact(slot: MealReminderSlot, triggerAtMillis: Long) {
            scheduled += slot
        }

        override fun scheduleExact(slot: MealReminderSlot, triggerAtMillis: Long) {
            scheduled += slot
        }

        override fun cancelAlarm(slot: MealReminderSlot) = Unit

        override fun cancelNotification(slot: MealReminderSlot) {
            cancelledNotifications += slot
        }
    }
}
