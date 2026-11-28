package fyi.morsel.data.notifications

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import fyi.morsel.MainActivity
import fyi.morsel.R
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

object MealReminderNotifications {
    const val CHANNEL_ID = "meal_reminders"
    const val ACTION_LOG_FOOD_REMINDER = "fyi.morsel.action.LOG_FOOD_REMINDER"
    const val EXTRA_SLOT_ID = "fyi.morsel.extra.MEAL_REMINDER_SLOT"
    private const val SKIP_ACTION_REQUEST_CODE_OFFSET = 1_000

    suspend fun ensureChannelOffMain(context: Context, ioDispatcher: CoroutineDispatcher = Dispatchers.IO) {
        withContext(ioDispatcher) { ensureChannel(context) }
    }

    fun ensureChannel(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        val channel = NotificationChannel(
            CHANNEL_ID,
            context.getString(R.string.notification_channel_meal_reminders_name),
            NotificationManager.IMPORTANCE_DEFAULT
        ).apply {
            description = context.getString(R.string.notification_channel_meal_reminders_description)
            // Keep channel lockscreenVisibility at VISIBILITY_NO_OVERRIDE so each notification's
            // VISIBILITY_PRIVATE and the user's Android "Sensitive notifications" setting apply.
        }
        manager.createNotificationChannel(channel)
    }

    fun buildNotification(context: Context, slot: MealReminderSlot): Notification {
        val launchIntent = Intent(context, MainActivity::class.java).apply {
            action = ACTION_LOG_FOOD_REMINDER
            putExtra(EXTRA_SLOT_ID, slot.id)
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val contentIntent = PendingIntent.getActivity(
            context,
            slot.notificationId,
            launchIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val skipIntent = Intent(context, MealReminderReceiver::class.java).apply {
            action = MealReminderReceiver.ACTION_SKIP_MEAL_REMINDER
            putExtra(EXTRA_SLOT_ID, slot.id)
        }
        val skipPendingIntent = PendingIntent.getBroadcast(
            context,
            slot.notificationId + SKIP_ACTION_REQUEST_CODE_OFFSET,
            skipIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val skipAction = NotificationCompat.Action.Builder(
            0,
            context.getString(R.string.meal_reminder_action_skip),
            skipPendingIntent
        )
            .setShowsUserInterface(false)
            .build()

        // VISIBILITY_PRIVATE with no publicVersion override ensures Android automatically redacts
        // meal reminder text on locked screens when the user hides sensitive notifications.
        return NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_food)
            .setContentTitle(context.getString(titleRes(slot)))
            .setContentText(context.getString(bodyRes(slot)))
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setAutoCancel(true)
            .setContentIntent(contentIntent)
            .addAction(skipAction)
            .build()
    }

    fun areNotificationsEnabled(context: Context): Boolean {
        val hasPermission = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.POST_NOTIFICATIONS
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasPermission) return false
        val compatManager = NotificationManagerCompat.from(context)
        if (!compatManager.areNotificationsEnabled()) return false
        val systemManager = context.getSystemService(NotificationManager::class.java)
        val channel = systemManager?.getNotificationChannel(CHANNEL_ID)
        return channel == null || channel.importance != NotificationManager.IMPORTANCE_NONE
    }

    fun postReminder(context: Context, slot: MealReminderSlot): Boolean {
        if (ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            return false
        }
        ensureChannel(context)
        if (!areNotificationsEnabled(context)) return false
        NotificationManagerCompat.from(context).notify(slot.notificationId, buildNotification(context, slot))
        return true
    }

    fun cancelNotification(context: Context, slot: MealReminderSlot) {
        NotificationManagerCompat.from(context).cancel(slot.notificationId)
    }

    fun cancelAllNotifications(context: Context) {
        val manager = NotificationManagerCompat.from(context)
        MealReminderSlot.entries.forEach { slot ->
            manager.cancel(slot.notificationId)
        }
    }

    fun titleRes(slot: MealReminderSlot): Int = when (slot) {
        MealReminderSlot.BREAKFAST -> R.string.meal_reminder_slot_breakfast
        MealReminderSlot.MORNING_SNACK -> R.string.meal_reminder_slot_morning_snack
        MealReminderSlot.LUNCH -> R.string.meal_reminder_slot_lunch
        MealReminderSlot.AFTERNOON_SNACK -> R.string.meal_reminder_slot_afternoon_snack
        MealReminderSlot.DINNER -> R.string.meal_reminder_slot_dinner
    }

    fun bodyRes(slot: MealReminderSlot): Int = when (slot) {
        MealReminderSlot.BREAKFAST -> R.string.meal_reminder_body_breakfast
        MealReminderSlot.MORNING_SNACK -> R.string.meal_reminder_body_morning_snack
        MealReminderSlot.LUNCH -> R.string.meal_reminder_body_lunch
        MealReminderSlot.AFTERNOON_SNACK -> R.string.meal_reminder_body_afternoon_snack
        MealReminderSlot.DINNER -> R.string.meal_reminder_body_dinner
    }
}
