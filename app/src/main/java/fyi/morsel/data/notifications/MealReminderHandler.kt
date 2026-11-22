package fyi.morsel.data.notifications

import fyi.morsel.data.signals.NoOpSignalEventCollector
import fyi.morsel.data.signals.SignalEventCollector
import fyi.morsel.data.signals.SignalEventDraft
import java.time.Clock
import java.time.Instant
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
 * Orchestrates meal reminder trigger and reschedule events independently of Android's
 * `BroadcastReceiver` lifecycle so suppression and rescheduling rules can be unit-tested on JVM.
 */
class MealReminderHandler(
    private val store: MealReminderStore,
    private val scheduler: MealReminderScheduler,
    private val hasRecentFoodInWindow: suspend (windowStart: Instant, windowEnd: Instant) -> Boolean,
    private val postReminder: (MealReminderSlot) -> Unit,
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

    suspend fun onRescheduleRequested() {
        scheduler.rescheduleAll()
    }
}
