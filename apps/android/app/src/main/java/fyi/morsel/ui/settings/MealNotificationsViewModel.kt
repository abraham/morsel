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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class MealNotificationsUiState(
    val isLoading: Boolean = false,
    val actionError: Boolean = false,
    val schedule: MealReminderSchedule = MealReminderSchedule.default(),
    val notificationsAllowed: Boolean = true,
    val exactAlarmsAllowed: Boolean = false,
    val permissionDenied: Boolean = false
) {
    val showNotificationsBlockedBanner: Boolean
        get() = !notificationsAllowed && (schedule.enabledCount > 0 || permissionDenied)
}

private data class NotificationSystemState(
    val isLoading: Boolean = true,
    val actionError: Boolean = false,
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
            isLoading = system.isLoading,
            actionError = system.actionError,
            schedule = schedule,
            notificationsAllowed = system.notificationsAllowed,
            exactAlarmsAllowed = system.exactAlarmsAllowed,
            permissionDenied = system.permissionDenied
        )
    }
        .catch { e ->
            if (e is CancellationException) throw e
            emit(
                MealNotificationsUiState(
                    isLoading = false,
                    actionError = true,
                    notificationsAllowed = initialNotificationsAllowed,
                    exactAlarmsAllowed = initialExactAlarmsAllowed
                )
            )
        }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
            initialValue = MealNotificationsUiState(
                isLoading = true,
                schedule = store.schedule.value,
                notificationsAllowed = initialNotificationsAllowed,
                exactAlarmsAllowed = initialExactAlarmsAllowed
            )
        )

    init {
        viewModelScope.launch {
            try {
                store.getSchedule()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                systemState.update { it.copy(actionError = true) }
            } finally {
                systemState.update { it.copy(isLoading = false) }
            }
        }
    }

    fun onDismissActionError() {
        systemState.update { it.copy(actionError = false) }
    }

    /**
     * Toggles [slot]. Returns `true` when the caller should launch the runtime `POST_NOTIFICATIONS`
     * permission prompt before enabling the slot.
     */
    fun onToggleSlot(slot: MealReminderSlot, enabled: Boolean, hasRuntimePermission: Boolean): Boolean {
        if (!enabled) {
            if (pendingPermissionSlot == slot) pendingPermissionSlot = null
            viewModelScope.launch {
                try {
                    store.setEnabled(slot, false)
                    scheduler?.rescheduleSlot(slot)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    systemState.update { it.copy(actionError = true) }
                }
            }
            return false
        }

        if (!hasRuntimePermission) {
            pendingPermissionSlot = slot
            return true
        }

        pendingPermissionSlot = null
        viewModelScope.launch {
            try {
                store.setEnabled(slot, true)
                scheduler?.rescheduleSlot(slot)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                systemState.update { it.copy(actionError = true) }
            }
        }
        return false
    }

    fun onNotificationPermissionResult(granted: Boolean, notificationsAllowed: Boolean) {
        val slot = pendingPermissionSlot
        pendingPermissionSlot = null
        systemState.update { state ->
            state.copy(
                notificationsAllowed = notificationsAllowed,
                permissionDenied = !granted
            )
        }
        if (granted && slot != null) {
            viewModelScope.launch {
                try {
                    store.setEnabled(slot, true)
                    scheduler?.rescheduleSlot(slot)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    systemState.update { it.copy(actionError = true) }
                }
            }
        }
    }

    fun onChangeTime(slot: MealReminderSlot, time: LocalTime) {
        viewModelScope.launch {
            try {
                val updated = store.setTime(slot, time)
                if (updated.configFor(slot).enabled) {
                    scheduler?.rescheduleSlot(slot)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                systemState.update { it.copy(actionError = true) }
            }
        }
    }

    fun onSystemStateRefreshed(notificationsAllowed: Boolean, exactAlarmsAllowed: Boolean) {
        var changed = false
        systemState.update { previous ->
            changed = previous.notificationsAllowed != notificationsAllowed ||
                previous.exactAlarmsAllowed != exactAlarmsAllowed
            previous.copy(
                notificationsAllowed = notificationsAllowed,
                exactAlarmsAllowed = exactAlarmsAllowed,
                permissionDenied = if (notificationsAllowed) false else previous.permissionDenied
            )
        }
        if (changed) {
            viewModelScope.launch {
                try {
                    if (store.getSchedule().enabledCount > 0) {
                        scheduler?.rescheduleAll()
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // Best-effort reschedule on resume.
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
