package fyi.morsel.data.notifications

import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

class MealReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action
        if (action != ACTION_TRIGGER_MEAL_REMINDER && action != ACTION_SKIP_MEAL_REMINDER) return
        val slot = MealReminderSlot.fromId(intent.getStringExtra(MealReminderNotifications.EXTRA_SLOT_ID)) ?: return
        if (action == ACTION_SKIP_MEAL_REMINDER) {
            // Dismiss immediately so the user gets instant feedback in the notification shade.
            MealReminderNotifications.cancelNotification(context, slot)
        }
        val entryPoint = context.applicationContext as? MealReminderEntryPoint ?: return
        val pendingResult = goAsync()

        entryPoint.reminderScope.launch {
            try {
                withTimeoutOrNull(RECEIVER_TIMEOUT_MS) {
                    val isLocked = context.getSystemService(KeyguardManager::class.java)?.isDeviceLocked == true
                    when (action) {
                        ACTION_TRIGGER_MEAL_REMINDER -> {
                            entryPoint.mealReminderHandler.onReminderTriggered(slot = slot, isDeviceLocked = isLocked)
                        }

                        ACTION_SKIP_MEAL_REMINDER -> {
                            entryPoint.mealReminderHandler.onReminderSkipped(slot = slot, isDeviceLocked = isLocked)
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Failed handling meal reminder action $action for ${slot.id}", e)
            } finally {
                pendingResult.finish()
            }
        }
    }

    companion object {
        const val ACTION_TRIGGER_MEAL_REMINDER = "fyi.morsel.action.TRIGGER_MEAL_REMINDER"
        const val ACTION_SKIP_MEAL_REMINDER = "fyi.morsel.action.SKIP_MEAL_REMINDER"
        private const val RECEIVER_TIMEOUT_MS = 9_000L
        private const val TAG = "MealReminderReceiver"
    }
}
