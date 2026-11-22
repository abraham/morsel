package fyi.morsel.data.notifications

import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import fyi.morsel.MorselApplication
import fyi.morsel.data.StorageStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

class MealReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_TRIGGER_MEAL_REMINDER) return
        val slot = MealReminderSlot.fromId(intent.getStringExtra(MealReminderNotifications.EXTRA_SLOT_ID)) ?: return
        val app = context.applicationContext as? MorselApplication ?: return
        val container = app.container
        val pendingResult = goAsync()

        container.applicationScope.launch {
            try {
                withTimeoutOrNull(RECEIVER_TIMEOUT_MS) {
                    val config = container.mealReminderStore.getSchedule().configFor(slot)
                    if (!config.enabled) return@withTimeoutOrNull

                    // Always arm tomorrow's alarm first so the daily cadence survives errors or suppression.
                    container.mealReminderScheduler.rescheduleSlot(slot, skipToday = true)

                    val isLocked = context.getSystemService(KeyguardManager::class.java)?.isDeviceLocked == true
                    val suppressed = if (!isLocked) {
                        checkRecentFoodIfUnlocked(container)
                    } else {
                        false
                    }

                    if (!suppressed) {
                        MealReminderNotifications.postReminder(context.applicationContext, slot)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Failed handling meal reminder for ${slot.id}", e)
            } finally {
                pendingResult.finish()
            }
        }
    }

    private suspend fun checkRecentFoodIfUnlocked(container: fyi.morsel.AppContainer): Boolean {
        if (container.storage.status.value != StorageStatus.Ready) {
            container.storage.check()
        }
        if (container.storage.status.value != StorageStatus.Ready) {
            return false
        }
        val (windowStart, windowEnd) = MealReminderCalculator.suppressionWindowFor(container.clock.instant())
        return container.entryRepository.hasFoodConsumedBetween(windowStart, windowEnd)
    }

    companion object {
        const val ACTION_TRIGGER_MEAL_REMINDER = "fyi.morsel.action.TRIGGER_MEAL_REMINDER"
        private const val RECEIVER_TIMEOUT_MS = 9_000L
        private const val TAG = "MealReminderReceiver"
    }
}
