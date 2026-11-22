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
        if (intent.action != ACTION_TRIGGER_MEAL_REMINDER) return
        val slot = MealReminderSlot.fromId(intent.getStringExtra(MealReminderNotifications.EXTRA_SLOT_ID)) ?: return
        val entryPoint = context.applicationContext as? MealReminderEntryPoint ?: return
        val pendingResult = goAsync()

        entryPoint.reminderScope.launch {
            try {
                withTimeoutOrNull(RECEIVER_TIMEOUT_MS) {
                    val isLocked = context.getSystemService(KeyguardManager::class.java)?.isDeviceLocked == true
                    entryPoint.mealReminderHandler.onReminderTriggered(slot = slot, isDeviceLocked = isLocked)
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

    companion object {
        const val ACTION_TRIGGER_MEAL_REMINDER = "fyi.morsel.action.TRIGGER_MEAL_REMINDER"
        private const val RECEIVER_TIMEOUT_MS = 9_000L
        private const val TAG = "MealReminderReceiver"
    }
}
