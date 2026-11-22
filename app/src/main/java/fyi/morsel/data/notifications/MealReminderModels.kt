package fyi.morsel.data.notifications

import fyi.morsel.data.EntrySlot
import java.time.LocalTime

enum class MealReminderSlot(val id: String, val notificationId: Int, val defaultHour: Int, val defaultMinute: Int) {
    BREAKFAST(id = "breakfast", notificationId = 1001, defaultHour = 8, defaultMinute = 0),
    MORNING_SNACK(id = "morning_snack", notificationId = 1002, defaultHour = 10, defaultMinute = 30),
    LUNCH(id = "lunch", notificationId = 1003, defaultHour = 12, defaultMinute = 0),
    AFTERNOON_SNACK(id = "afternoon_snack", notificationId = 1004, defaultHour = 15, defaultMinute = 30),
    DINNER(id = "dinner", notificationId = 1005, defaultHour = 18, defaultMinute = 0);

    val defaultTime: LocalTime
        get() = LocalTime.of(defaultHour, defaultMinute)

    fun toEntrySlot(): EntrySlot = when (this) {
        BREAKFAST -> EntrySlot.BREAKFAST
        MORNING_SNACK -> EntrySlot.MORNING_SNACK
        LUNCH -> EntrySlot.LUNCH
        AFTERNOON_SNACK -> EntrySlot.AFTERNOON_SNACK
        DINNER -> EntrySlot.DINNER
    }

    companion object {
        fun fromId(id: String?): MealReminderSlot? = entries.firstOrNull { it.id == id }

        fun fromEntrySlot(slot: EntrySlot): MealReminderSlot = when (slot) {
            EntrySlot.BREAKFAST -> BREAKFAST
            EntrySlot.MORNING_SNACK -> MORNING_SNACK
            EntrySlot.LUNCH -> LUNCH
            EntrySlot.AFTERNOON_SNACK -> AFTERNOON_SNACK
            EntrySlot.DINNER -> DINNER
        }
    }
}

data class MealReminderConfig(val slot: MealReminderSlot, val enabled: Boolean, val time: LocalTime)

data class MealReminderSchedule(val reminders: List<MealReminderConfig>) {
    fun configFor(slot: MealReminderSlot): MealReminderConfig = reminders.firstOrNull { it.slot == slot }
        ?: MealReminderConfig(slot = slot, enabled = false, time = slot.defaultTime)

    val enabledReminders: List<MealReminderConfig>
        get() = reminders.filter { it.enabled }

    val enabledCount: Int
        get() = reminders.count { it.enabled }

    companion object {
        fun default(): MealReminderSchedule = MealReminderSchedule(
            reminders = MealReminderSlot.entries.map { slot ->
                MealReminderConfig(slot = slot, enabled = false, time = slot.defaultTime)
            }
        )
    }
}
