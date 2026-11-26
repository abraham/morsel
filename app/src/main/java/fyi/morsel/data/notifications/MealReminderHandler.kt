package fyi.morsel.data.notifications

import fyi.morsel.data.EntrySlot
import fyi.morsel.data.signals.NoOpSignalEventCollector
import fyi.morsel.data.signals.SignalEventCollector
import fyi.morsel.data.signals.SignalEventDraft
import java.time.Clock
import java.time.Instant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope

/**
 * Narrow entry point implemented by the `Application` subclass so notification BroadcastReceivers
 * stay decoupled from concrete app-level DI classes (`MorselApplication`, `AppContainer`).
 */
interface MealReminderEntryPoint {
    val reminderScope: CoroutineScope
    val mealReminderHandler: MealReminderHandler
}

/**
 * Orchestrates meal reminder trigger, skip, and reschedule events independently of Android's
 * `BroadcastReceiver` lifecycle so suppression and rescheduling rules can be unit-tested on JVM.
 */
class MealReminderHandler(
    private val store: MealReminderStore,
    private val scheduler: MealReminderScheduler,
    private val hasRecentFoodInWindow: suspend (windowStart: Instant, windowEnd: Instant) -> Boolean,
    private val postReminder: (MealReminderSlot) -> Unit,
    private val skipPlannedForSlotToday: suspend (EntrySlot) -> Int = { 0 },
    private val clock: Clock = Clock.systemUTC(),
    private val signalEventCollector: SignalEventCollector = NoOpSignalEventCollector
) {
    suspend fun onReminderTriggered(slot: MealReminderSlot, isDeviceLocked: Boolean) {
        val config = store.getSchedule().configFor(slot)
        if (!config.enabled) return

        // Always arm tomorrow's alarm first so the daily cadence survives errors or suppression.
        scheduler.rescheduleSlot(slot, skipToday = true)

        val suppressed = if (!isDeviceLocked) {
            val (windowStart, windowEnd) = MealReminderCalculator.suppressionWindowFor(clock.instant())
            hasRecentFoodInWindow(windowStart, windowEnd)
        } else {
            false
        }

        if (suppressed) {
            signalEventCollector.record(SignalEventDraft.reminderSuppressed(slot))
        } else {
            postReminder(slot)
            // Never attempt encrypted DB writes or unencrypted buffering while locked.
            if (!isDeviceLocked) {
                signalEventCollector.record(
                    SignalEventDraft.reminderFired(
                        slot = slot,
                        exactAlarm = scheduler.canScheduleExactAlarms()
                    )
                )
            }
        }
    }

    suspend fun onReminderSkipped(slot: MealReminderSlot, isDeviceLocked: Boolean) {
        scheduler.dismissNotification(slot)

        val config = store.getSchedule().configFor(slot)
        if (config.enabled) {
            scheduler.rescheduleSlot(slot, skipToday = true)
        }

        // Only update the encrypted planned_entries table when the device is unlocked.
        if (!isDeviceLocked) {
            try {
                skipPlannedForSlotToday(slot.toEntrySlot())
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Best-effort: notification is already dismissed and next day's alarm is armed.
            }
        }
    }

    suspend fun onRescheduleRequested() {
        scheduler.rescheduleAll()
    }
}
