package fyi.morsel.ui.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import fyi.morsel.data.notifications.MealReminderSchedule
import fyi.morsel.data.notifications.MealReminderScheduler
import fyi.morsel.data.notifications.MealReminderSlot
import fyi.morsel.data.notifications.MealReminderStore
import java.time.LocalTime
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class MealNotificationsUiState(
    val schedule: MealReminderSchedule = MealReminderSchedule.default(),
    val notificationsAllowed: Boolean = true,
    val exactAlarmsAllowed: Boolean = false,
    val permissionDenied: Boolean = false
) {
    val showNotificationsBlockedBanner: Boolean
        get() = !notificationsAllowed && (schedule.enabledCount > 0 || permissionDenied)
}

private data class NotificationSystemState(
    val notificationsAllowed: Boolean,
    val exactAlarmsAllowed: Boolean,
    val permissionDenied: Boolean = false
)

class MealNotificationsViewModel(
    private val store: MealReminderStore,
    private val scheduler: MealReminderScheduler?,
    initialNotificationsAllowed: Boolean,
    initialExactAlarmsAllowed: Boolean
) : ViewModel() {
    private val systemState = MutableStateFlow(
        NotificationSystemState(
            notificationsAllowed = initialNotificationsAllowed,
            exactAlarmsAllowed = initialExactAlarmsAllowed
        )
    )
    private var pendingPermissionSlot: MealReminderSlot? = null

    val uiState: StateFlow<MealNotificationsUiState> = combine(
        store.schedule,
        systemState
    ) { schedule, system ->
        MealNotificationsUiState(
            schedule = schedule,
            notificationsAllowed = system.notificationsAllowed,
            exactAlarmsAllowed = system.exactAlarmsAllowed,
            permissionDenied = system.permissionDenied
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
        initialValue = MealNotificationsUiState(
            schedule = store.schedule.value,
            notificationsAllowed = initialNotificationsAllowed,
            exactAlarmsAllowed = initialExactAlarmsAllowed
        )
    )

    init {
        viewModelScope.launch {
            store.getSchedule()
        }
    }

    /**
     * Toggles [slot]. Returns `true` when the caller should launch the runtime `POST_NOTIFICATIONS`
     * permission prompt before enabling the slot.
     */
    fun onToggleSlot(slot: MealReminderSlot, enabled: Boolean, hasRuntimePermission: Boolean): Boolean {
        if (!enabled) {
            if (pendingPermissionSlot == slot) pendingPermissionSlot = null
            viewModelScope.launch {
                store.setEnabled(slot, false)
                scheduler?.rescheduleSlot(slot)
            }
            return false
        }

        if (!hasRuntimePermission) {
            pendingPermissionSlot = slot
            return true
        }

        pendingPermissionSlot = null
        viewModelScope.launch {
            store.setEnabled(slot, true)
            scheduler?.rescheduleSlot(slot)
        }
        return false
    }

    fun onNotificationPermissionResult(granted: Boolean, notificationsAllowed: Boolean) {
        val slot = pendingPermissionSlot
        pendingPermissionSlot = null
        systemState.update { state ->
            state.copy(
                notificationsAllowed = notificationsAllowed,
                permissionDenied = if (granted) false else true
            )
        }
        if (granted && slot != null) {
            viewModelScope.launch {
                store.setEnabled(slot, true)
                scheduler?.rescheduleSlot(slot)
            }
        }
    }

    fun onChangeTime(slot: MealReminderSlot, time: LocalTime) {
        viewModelScope.launch {
            val updated = store.setTime(slot, time)
            if (updated.configFor(slot).enabled) {
                scheduler?.rescheduleSlot(slot)
            }
        }
    }

    fun onSystemStateRefreshed(notificationsAllowed: Boolean, exactAlarmsAllowed: Boolean) {
        val previous = systemState.value
        systemState.value = NotificationSystemState(
            notificationsAllowed = notificationsAllowed,
            exactAlarmsAllowed = exactAlarmsAllowed,
            permissionDenied = if (notificationsAllowed) false else previous.permissionDenied
        )
        val changed = previous.notificationsAllowed != notificationsAllowed ||
            previous.exactAlarmsAllowed != exactAlarmsAllowed
        if (changed) {
            viewModelScope.launch {
                if (store.getSchedule().enabledCount > 0) {
                    scheduler?.rescheduleAll()
                }
            }
        }
    }

    companion object {
        private const val STOP_TIMEOUT_MILLIS = 5_000L

        fun factory(
            store: MealReminderStore,
            scheduler: MealReminderScheduler?,
            initialNotificationsAllowed: Boolean,
            initialExactAlarmsAllowed: Boolean
        ): ViewModelProvider.Factory = viewModelFactory {
            initializer {
                MealNotificationsViewModel(
                    store = store,
                    scheduler = scheduler,
                    initialNotificationsAllowed = initialNotificationsAllowed,
                    initialExactAlarmsAllowed = initialExactAlarmsAllowed
                )
            }
        }
    }
}
