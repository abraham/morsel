package fyi.morsel.data.notifications

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.util.Log
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.CancellationException

interface MealAlarmClient {
    fun canScheduleExactAlarms(): Boolean
    fun scheduleInexact(slot: MealReminderSlot, triggerAtMillis: Long)
    fun scheduleExact(slot: MealReminderSlot, triggerAtMillis: Long)
    fun cancelAlarm(slot: MealReminderSlot)
    fun cancelNotification(slot: MealReminderSlot)
}

class AndroidMealAlarmClient(context: Context) : MealAlarmClient {
    private val appContext = context.applicationContext
    private val alarmManager: AlarmManager?
        get() = appContext.getSystemService(AlarmManager::class.java)

    override fun canScheduleExactAlarms(): Boolean = alarmManager?.canScheduleExactAlarms() == true

    override fun scheduleInexact(slot: MealReminderSlot, triggerAtMillis: Long) {
        val manager = alarmManager ?: return
        manager.setAndAllowWhileIdle(
            AlarmManager.RTC_WAKEUP,
            triggerAtMillis,
            alarmPendingIntent(slot, create = true) ?: return
        )
    }

    override fun scheduleExact(slot: MealReminderSlot, triggerAtMillis: Long) {
        val manager = alarmManager ?: return
        val pendingIntent = alarmPendingIntent(slot, create = true) ?: return
        if (manager.canScheduleExactAlarms()) {
            try {
                manager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMillis, pendingIntent)
                return
            } catch (e: SecurityException) {
                Log.w(TAG, "Exact alarm permission revoked mid-schedule; falling back to inexact", e)
            }
        }
        manager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMillis, pendingIntent)
    }

    override fun cancelAlarm(slot: MealReminderSlot) {
        val manager = alarmManager ?: return
        val existing = alarmPendingIntent(slot, create = false) ?: return
        manager.cancel(existing)
        existing.cancel()
    }

    override fun cancelNotification(slot: MealReminderSlot) {
        MealReminderNotifications.cancelNotification(appContext, slot)
    }

    private fun alarmPendingIntent(slot: MealReminderSlot, create: Boolean): PendingIntent? {
        val intent = Intent(appContext, MealReminderReceiver::class.java).apply {
            action = MealReminderReceiver.ACTION_TRIGGER_MEAL_REMINDER
            putExtra(MealReminderNotifications.EXTRA_SLOT_ID, slot.id)
        }
        val flags = if (create) {
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        } else {
            PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE
        }
        return PendingIntent.getBroadcast(appContext, slot.notificationId, intent, flags)
    }

    private companion object {
        const val TAG = "AndroidMealAlarmClient"
    }
}

class MealReminderScheduler(
    private val store: MealReminderStore,
    private val alarmClient: MealAlarmClient,
    private val hasFoodConsumedBetween: suspend (Instant, Instant) -> Boolean? = { _, _ -> null },
    private val clock: Clock = Clock.systemUTC(),
    private val zoneIdProvider: () -> ZoneId = { ZoneId.systemDefault() }
) {
    fun canScheduleExactAlarms(): Boolean = alarmClient.canScheduleExactAlarms()

    fun dismissNotification(slot: MealReminderSlot) {
        alarmClient.cancelNotification(slot)
    }

    suspend fun rescheduleSlot(slot: MealReminderSlot, skipToday: Boolean = false) {
        val config = store.getSchedule().configFor(slot)
        scheduleConfig(config, skipToday = skipToday)
    }

    suspend fun rescheduleAll(skipSlotToday: MealReminderSlot? = null) {
        val schedule = store.getSchedule()
        for (config in schedule.reminders) {
            scheduleConfig(config, skipToday = config.slot == skipSlotToday)
        }
    }

    suspend fun cancelAllAndClear() {
        for (slot in MealReminderSlot.entries) {
            alarmClient.cancelAlarm(slot)
            alarmClient.cancelNotification(slot)
        }
        store.clear()
    }

    private suspend fun scheduleConfig(config: MealReminderConfig, skipToday: Boolean) {
        if (!config.enabled) {
            alarmClient.cancelAlarm(config.slot)
            alarmClient.cancelNotification(config.slot)
            return
        }

        val now = clock.instant()
        val zoneId = zoneIdProvider()
        val today = now.atZone(zoneId).toLocalDate()
        var nextTrigger = MealReminderCalculator.nextTriggerTime(
            slotTime = config.time,
            now = now,
            zoneId = zoneId,
            skipToday = skipToday
        )

        // Proactive suppression: if food was already logged within the suppression window of today's
        // upcoming trigger, advance today's alarm to tomorrow so suppression works even if locked later.
        if (!skipToday && nextTrigger.toLocalDate() == today) {
            val (windowStart, windowEnd) = MealReminderCalculator.suppressionWindowFor(nextTrigger.toInstant())
            val suppressed = try {
                hasFoodConsumedBetween(windowStart, windowEnd) == true
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                false
            }
            if (suppressed) {
                alarmClient.cancelNotification(config.slot)
                nextTrigger = MealReminderCalculator.nextTriggerTime(
                    slotTime = config.time,
                    now = now,
                    zoneId = zoneId,
                    skipToday = true
                )
            }
        }

        val triggerMillis = nextTrigger.toInstant().toEpochMilli()
        if (alarmClient.canScheduleExactAlarms()) {
            try {
                alarmClient.scheduleExact(config.slot, triggerMillis)
            } catch (_: SecurityException) {
                alarmClient.scheduleInexact(config.slot, triggerMillis)
            }
        } else {
            alarmClient.scheduleInexact(config.slot, triggerMillis)
        }
    }
}
