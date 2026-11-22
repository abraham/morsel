package fyi.morsel.data.notifications

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import java.time.LocalTime
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

interface MealReminderStore {
    val schedule: StateFlow<MealReminderSchedule>

    suspend fun getSchedule(): MealReminderSchedule
    suspend fun setEnabled(slot: MealReminderSlot, enabled: Boolean): MealReminderSchedule
    suspend fun setTime(slot: MealReminderSlot, time: LocalTime): MealReminderSchedule
    suspend fun clear(): MealReminderSchedule
}

class InMemoryMealReminderStore(initial: MealReminderSchedule = MealReminderSchedule.default()) : MealReminderStore {
    private val _schedule = MutableStateFlow(initial)
    override val schedule: StateFlow<MealReminderSchedule> = _schedule.asStateFlow()

    override suspend fun getSchedule(): MealReminderSchedule = _schedule.value

    override suspend fun setEnabled(slot: MealReminderSlot, enabled: Boolean): MealReminderSchedule =
        updateSlot(slot) { it.copy(enabled = enabled) }

    override suspend fun setTime(slot: MealReminderSlot, time: LocalTime): MealReminderSchedule =
        updateSlot(slot) { it.copy(time = time) }

    override suspend fun clear(): MealReminderSchedule {
        val reset = MealReminderSchedule.default()
        _schedule.value = reset
        return reset
    }

    private fun updateSlot(
        slot: MealReminderSlot,
        transform: (MealReminderConfig) -> MealReminderConfig
    ): MealReminderSchedule {
        val updated = MealReminderSchedule(
            reminders = MealReminderSlot.entries.map { entry ->
                val current = _schedule.value.configFor(entry)
                if (entry == slot) transform(current) else current
            }
        )
        _schedule.value = updated
        return updated
    }
}

/**
 * Persists only the five fixed reminder slots' on/off toggles and wall-clock times (never meal data)
 * in app-private credential-encrypted SharedPreferences, performing all disk access off the main thread.
 */
class SharedPreferencesMealReminderStore(
    context: Context,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val prefsName: String = PREFS_NAME
) : MealReminderStore {
    private val appContext = context.applicationContext
    private val mutex = Mutex()
    private var loaded = false
    private var cachedPrefs: SharedPreferences? = null

    private val _schedule = MutableStateFlow(MealReminderSchedule.default())
    override val schedule: StateFlow<MealReminderSchedule> = _schedule.asStateFlow()

    override suspend fun getSchedule(): MealReminderSchedule = mutex.withLock {
        ensureLoadedLocked()
    }

    override suspend fun setEnabled(slot: MealReminderSlot, enabled: Boolean): MealReminderSchedule = mutex.withLock {
        val current = ensureLoadedLocked()
        val updated = MealReminderSchedule(
            reminders = MealReminderSlot.entries.map { entry ->
                val config = current.configFor(entry)
                if (entry == slot) config.copy(enabled = enabled) else config
            }
        )
        withContext(ioDispatcher) {
            prefsLocked().edit(commit = true) {
                putBoolean(enabledKey(slot), enabled)
            }
        }
        _schedule.value = updated
        updated
    }

    override suspend fun setTime(slot: MealReminderSlot, time: LocalTime): MealReminderSchedule = mutex.withLock {
        val current = ensureLoadedLocked()
        val normalized = LocalTime.of(time.hour, time.minute)
        val updated = MealReminderSchedule(
            reminders = MealReminderSlot.entries.map { entry ->
                val config = current.configFor(entry)
                if (entry == slot) config.copy(time = normalized) else config
            }
        )
        withContext(ioDispatcher) {
            prefsLocked().edit(commit = true) {
                putInt(hourKey(slot), normalized.hour)
                putInt(minuteKey(slot), normalized.minute)
            }
        }
        _schedule.value = updated
        updated
    }

    override suspend fun clear(): MealReminderSchedule = mutex.withLock {
        withContext(ioDispatcher) {
            prefsLocked().edit(commit = true) { clear() }
        }
        val reset = MealReminderSchedule.default()
        loaded = true
        _schedule.value = reset
        reset
    }

    private suspend fun ensureLoadedLocked(): MealReminderSchedule {
        if (loaded) return _schedule.value
        val diskSchedule = withContext(ioDispatcher) {
            val prefs = prefsLocked()
            MealReminderSchedule(
                reminders = MealReminderSlot.entries.map { slot ->
                    val enabled = prefs.getBoolean(enabledKey(slot), false)
                    val hour = prefs.getInt(hourKey(slot), slot.defaultHour)
                    val minute = prefs.getInt(minuteKey(slot), slot.defaultMinute)
                    val validTime = if (hour in 0..23 && minute in 0..59) {
                        LocalTime.of(hour, minute)
                    } else {
                        slot.defaultTime
                    }
                    MealReminderConfig(slot = slot, enabled = enabled, time = validTime)
                }
            )
        }
        loaded = true
        _schedule.value = diskSchedule
        return diskSchedule
    }

    private fun prefsLocked(): SharedPreferences =
        cachedPrefs ?: appContext.getSharedPreferences(prefsName, Context.MODE_PRIVATE).also { cachedPrefs = it }

    companion object {
        const val PREFS_NAME = "morsel_meal_reminders"

        private fun enabledKey(slot: MealReminderSlot): String = "enabled_${slot.id}"
        private fun hourKey(slot: MealReminderSlot): String = "hour_${slot.id}"
        private fun minuteKey(slot: MealReminderSlot): String = "minute_${slot.id}"
    }
}
