package fyi.morsel.ui.settings

import fyi.morsel.data.MutableClock
import fyi.morsel.data.notifications.InMemoryMealReminderStore
import fyi.morsel.data.notifications.MealAlarmClient
import fyi.morsel.data.notifications.MealReminderScheduler
import fyi.morsel.data.notifications.MealReminderSlot
import fyi.morsel.ui.MainDispatcherRule
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneOffset
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class MealNotificationsViewModelTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    @Test
    fun freshState_startsDisabledAndTimeEditDoesNotEnableSlot() = runTest {
        val store = InMemoryMealReminderStore()
        val alarmClient = RecordingAlarmClient()
        val viewModel = MealNotificationsViewModel(
            store = store,
            scheduler = MealReminderScheduler(
                store = store,
                alarmClient = alarmClient,
                clock = MutableClock(Instant.parse("2026-11-21T07:00:00Z")),
                zoneIdProvider = { ZoneOffset.UTC }
            ),
            initialNotificationsAllowed = false,
            initialExactAlarmsAllowed = false
        )
        val collector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            viewModel.uiState.collect {}
        }

        val initial = viewModel.uiState.value
        assertEquals(0, initial.schedule.enabledCount)
        assertFalse(initial.showNotificationsBlockedBanner)

        // Changing a disabled slot's time updates the stored time without enabling or scheduling it.
        viewModel.onChangeTime(MealReminderSlot.BREAKFAST, LocalTime.of(7, 45))
        val afterEdit = viewModel.uiState.value.schedule.configFor(MealReminderSlot.BREAKFAST)
        assertEquals(LocalTime.of(7, 45), afterEdit.time)
        assertFalse(afterEdit.enabled)
        assertTrue(alarmClient.scheduledSlots.isEmpty())

        collector.cancel()
    }

    @Test
    fun toggleOn_requestsPermissionWhenMissingAndHandlesGrantDenialAndExactUpgrade() = runTest {
        val store = InMemoryMealReminderStore()
        val alarmClient = RecordingAlarmClient(exactAllowed = false)
        val viewModel = MealNotificationsViewModel(
            store = store,
            scheduler = MealReminderScheduler(
                store = store,
                alarmClient = alarmClient,
                clock = MutableClock(Instant.parse("2026-11-21T07:00:00Z")),
                zoneIdProvider = { ZoneOffset.UTC }
            ),
            initialNotificationsAllowed = false,
            initialExactAlarmsAllowed = false
        )
        val collector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            viewModel.uiState.collect {}
        }

        // First toggle without runtime permission asks the UI to launch the permission prompt.
        assertTrue(viewModel.onToggleSlot(MealReminderSlot.LUNCH, enabled = true, hasRuntimePermission = false))
        assertFalse(viewModel.uiState.value.schedule.configFor(MealReminderSlot.LUNCH).enabled)

        // Denying permission keeps the slot off and shows the settings banner.
        viewModel.onNotificationPermissionResult(granted = false, notificationsAllowed = false)
        assertFalse(viewModel.uiState.value.schedule.configFor(MealReminderSlot.LUNCH).enabled)
        assertTrue(viewModel.uiState.value.showNotificationsBlockedBanner)

        // Re-toggling and granting permission enables and schedules the slot.
        assertTrue(viewModel.onToggleSlot(MealReminderSlot.LUNCH, enabled = true, hasRuntimePermission = false))
        viewModel.onNotificationPermissionResult(granted = true, notificationsAllowed = true)
        assertTrue(viewModel.uiState.value.schedule.configFor(MealReminderSlot.LUNCH).enabled)
        assertFalse(viewModel.uiState.value.showNotificationsBlockedBanner)
        assertEquals(listOf(MealReminderSlot.LUNCH), alarmClient.scheduledSlots)

        // Returning from Android Settings with exact alarms granted reschedules enabled reminders.
        alarmClient.exactAllowed = true
        alarmClient.scheduledSlots.clear()
        viewModel.onSystemStateRefreshed(notificationsAllowed = true, exactAlarmsAllowed = true)
        assertTrue(viewModel.uiState.value.exactAlarmsAllowed)
        assertEquals(listOf(MealReminderSlot.LUNCH), alarmClient.exactScheduledSlots)

        collector.cancel()
    }

    private class RecordingAlarmClient(var exactAllowed: Boolean = false) : MealAlarmClient {
        val scheduledSlots = ArrayList<MealReminderSlot>()
        val exactScheduledSlots = ArrayList<MealReminderSlot>()

        override fun canScheduleExactAlarms(): Boolean = exactAllowed

        override fun scheduleInexact(slot: MealReminderSlot, triggerAtMillis: Long) {
            scheduledSlots += slot
        }

        override fun scheduleExact(slot: MealReminderSlot, triggerAtMillis: Long) {
            exactScheduledSlots += slot
        }

        override fun cancelAlarm(slot: MealReminderSlot) = Unit
        override fun cancelNotification(slot: MealReminderSlot) = Unit
    }
}
