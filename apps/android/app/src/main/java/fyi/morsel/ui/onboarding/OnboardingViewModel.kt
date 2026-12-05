package fyi.morsel.ui.onboarding

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import fyi.morsel.data.EntrySlot
import fyi.morsel.data.ItemType
import fyi.morsel.data.ai.NpuCapability
import fyi.morsel.data.ai.NpuCapabilityDetector
import fyi.morsel.data.balance.InMemoryMealBalancePreferencesStore
import fyi.morsel.data.balance.MealBalanceCalculator
import fyi.morsel.data.balance.MealBalanceEngine
import fyi.morsel.data.balance.MealBalanceParser
import fyi.morsel.data.balance.MealBalancePreferencesStore
import fyi.morsel.data.balance.SlotBalanceSummary
import fyi.morsel.data.notifications.InMemoryMealReminderStore
import fyi.morsel.data.notifications.MealReminderSchedule
import fyi.morsel.data.notifications.MealReminderScheduler
import fyi.morsel.data.notifications.MealReminderSlot
import fyi.morsel.data.notifications.MealReminderStore
import fyi.morsel.data.onboarding.InMemoryOnboardingPreferencesStore
import fyi.morsel.data.onboarding.OnboardingGateResolver
import fyi.morsel.data.onboarding.OnboardingPreferences
import fyi.morsel.data.onboarding.OnboardingPreferencesStore
import java.time.Clock
import java.time.LocalTime
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class OnboardingFinishAction {
    OPEN_LOG,
    LOG_FIRST_MEAL,
    PLAN_MEAL
}

sealed interface OnboardingEvent {
    data class Completed(val action: OnboardingFinishAction) : OnboardingEvent
}

data class OnboardingUiState(
    val isLoading: Boolean = false,
    val isReplay: Boolean = false,
    val isCompleting: Boolean = false,
    val mealBalanceHighlightsEnabled: Boolean = true,
    val sampleMealDescription: String = DEFAULT_SAMPLE_MEAL_DESCRIPTION,
    val sampleSlotSummary: SlotBalanceSummary? = null,
    val reminderSchedule: MealReminderSchedule = MealReminderSchedule.default(),
    val notificationPermissionDenied: Boolean = false,
    val supportsOnDeviceAi: Boolean = false,
    val canCapturePhotos: Boolean = false
) {
    companion object {
        const val DEFAULT_SAMPLE_MEAL_DESCRIPTION = "Grilled salmon, brown rice, and steamed broccoli"
    }
}

private data class OnboardingLocalState(
    val isLoading: Boolean = true,
    val isCompleting: Boolean = false,
    val sampleSlotSummary: SlotBalanceSummary? = null,
    val notificationPermissionDenied: Boolean = false,
    val supportsOnDeviceAi: Boolean = false
)

class OnboardingViewModel(
    private val isReplay: Boolean,
    private val onboardingPreferencesStore: OnboardingPreferencesStore = InMemoryOnboardingPreferencesStore(),
    private val onboardingGateResolver: OnboardingGateResolver? = null,
    private val mealBalanceEngine: MealBalanceEngine? = null,
    private val mealBalancePreferencesStore: MealBalancePreferencesStore = InMemoryMealBalancePreferencesStore(),
    private val mealReminderStore: MealReminderStore = InMemoryMealReminderStore(),
    private val mealReminderScheduler: MealReminderScheduler? = null,
    private val npuCapabilityDetector: NpuCapabilityDetector? = null,
    private val canCapturePhotos: Boolean = false,
    private val sampleMealDescription: String = OnboardingUiState.DEFAULT_SAMPLE_MEAL_DESCRIPTION,
    private val clock: Clock = Clock.systemUTC(),
    private val computationDispatcher: CoroutineDispatcher = Dispatchers.Default
) : ViewModel() {
    private val localState = MutableStateFlow(OnboardingLocalState())

    val uiState: StateFlow<OnboardingUiState> = combine(
        localState,
        mealBalancePreferencesStore.preferences,
        mealReminderStore.schedule
    ) { local, balancePrefs, schedule ->
        OnboardingUiState(
            isLoading = local.isLoading,
            isReplay = isReplay,
            isCompleting = local.isCompleting,
            mealBalanceHighlightsEnabled = balancePrefs.highlightsEnabled,
            sampleMealDescription = sampleMealDescription,
            sampleSlotSummary = local.sampleSlotSummary,
            reminderSchedule = schedule,
            notificationPermissionDenied = local.notificationPermissionDenied,
            supportsOnDeviceAi = local.supportsOnDeviceAi,
            canCapturePhotos = canCapturePhotos
        )
    }
        .catch { e ->
            if (e is CancellationException) throw e
            emit(
                OnboardingUiState(
                    isLoading = false,
                    isReplay = isReplay,
                    sampleMealDescription = sampleMealDescription,
                    canCapturePhotos = canCapturePhotos
                )
            )
        }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
            initialValue = OnboardingUiState(
                isLoading = true,
                isReplay = isReplay,
                mealBalanceHighlightsEnabled = mealBalancePreferencesStore.preferences.value.highlightsEnabled,
                sampleMealDescription = sampleMealDescription,
                reminderSchedule = mealReminderStore.schedule.value,
                canCapturePhotos = canCapturePhotos
            )
        )

    private val _events = Channel<OnboardingEvent>(Channel.BUFFERED)
    val events: Flow<OnboardingEvent> = _events.receiveAsFlow()

    private var pendingPermissionSlot: MealReminderSlot? = null

    init {
        viewModelScope.launch {
            val summary = try {
                mealBalancePreferencesStore.getPreferences()
                mealReminderStore.getSchedule()
                mealBalanceEngine?.warmUp()
                val parser = mealBalanceEngine?.parser?.value ?: MealBalanceParser()
                withContext(computationDispatcher) {
                    val parsed = parser.parseItem(sampleMealDescription, ItemType.FOOD)
                    MealBalanceCalculator.evaluateSlot(EntrySlot.LUNCH, listOf(parsed))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
            localState.update { it.copy(isLoading = false, sampleSlotSummary = summary) }
        }

        val detector = npuCapabilityDetector
        if (detector != null) {
            viewModelScope.launch {
                val supported = try {
                    withContext(computationDispatcher) { detector.detect() is NpuCapability.Supported }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    false
                }
                localState.update { it.copy(supportsOnDeviceAi = supported) }
            }
        }
    }

    fun onToggleMealBalanceHighlights(enabled: Boolean) {
        viewModelScope.launch {
            try {
                mealBalancePreferencesStore.setHighlightsEnabled(enabled)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Best-effort preference update during onboarding.
            }
        }
    }

    /**
     * Toggles [slot] on or off. Returns `true` when the caller must request Android's
     * `POST_NOTIFICATIONS` runtime permission before enabling the reminder.
     */
    fun onToggleReminderSlot(slot: MealReminderSlot, enabled: Boolean, hasRuntimePermission: Boolean): Boolean {
        if (enabled && !hasRuntimePermission) {
            pendingPermissionSlot = slot
            return true
        }
        pendingPermissionSlot = null
        if (enabled) {
            localState.update { it.copy(notificationPermissionDenied = false) }
        }
        viewModelScope.launch {
            try {
                mealReminderStore.setEnabled(slot, enabled)
                mealReminderScheduler?.rescheduleAll()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Best-effort reminder update during onboarding.
            }
        }
        return false
    }

    fun onNotificationPermissionResult(granted: Boolean) {
        val pendingSlot = pendingPermissionSlot
        pendingPermissionSlot = null
        if (granted && pendingSlot != null) {
            localState.update { it.copy(notificationPermissionDenied = false) }
            viewModelScope.launch {
                try {
                    mealReminderStore.setEnabled(pendingSlot, true)
                    mealReminderScheduler?.rescheduleAll()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // Best-effort reminder update during onboarding.
                }
            }
        } else if (!granted) {
            localState.update { it.copy(notificationPermissionDenied = true) }
        }
    }

    fun onSetReminderTime(slot: MealReminderSlot, time: LocalTime) {
        viewModelScope.launch {
            try {
                mealReminderStore.setTime(slot, time)
                if (mealReminderStore.getSchedule().configFor(slot).enabled) {
                    mealReminderScheduler?.rescheduleAll()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Best-effort reminder update during onboarding.
            }
        }
    }

    fun completeOnboarding(action: OnboardingFinishAction) {
        var started = false
        localState.update { state ->
            if (state.isCompleting) {
                state
            } else {
                started = true
                state.copy(isCompleting = true)
            }
        }
        if (!started) return

        viewModelScope.launch {
            var sent = false
            try {
                if (!isReplay) {
                    try {
                        if (onboardingGateResolver != null) {
                            onboardingGateResolver.markCompleted()
                        } else {
                            onboardingPreferencesStore.markCompleted(
                                version = OnboardingPreferences.CURRENT_ONBOARDING_VERSION,
                                completedAtEpochMillis = clock.millis()
                            )
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        // Best-effort persistence: never trap the user on onboarding if preferences fail.
                    }
                }
                _events.send(OnboardingEvent.Completed(action))
                sent = true
            } finally {
                if (!sent) {
                    localState.update { it.copy(isCompleting = false) }
                }
            }
        }
    }

    companion object {
        private const val STOP_TIMEOUT_MILLIS = 5_000L

        val ONBOARDING_REMINDER_SLOTS: List<MealReminderSlot> = listOf(
            MealReminderSlot.BREAKFAST,
            MealReminderSlot.LUNCH,
            MealReminderSlot.DINNER
        )

        @Suppress("LongParameterList")
        fun factory(
            isReplay: Boolean,
            onboardingPreferencesStore: OnboardingPreferencesStore,
            onboardingGateResolver: OnboardingGateResolver?,
            mealBalanceEngine: MealBalanceEngine?,
            mealBalancePreferencesStore: MealBalancePreferencesStore,
            mealReminderStore: MealReminderStore,
            mealReminderScheduler: MealReminderScheduler?,
            npuCapabilityDetector: NpuCapabilityDetector?,
            canCapturePhotos: Boolean,
            sampleMealDescription: String,
            clock: Clock
        ): ViewModelProvider.Factory = viewModelFactory {
            initializer {
                OnboardingViewModel(
                    isReplay = isReplay,
                    onboardingPreferencesStore = onboardingPreferencesStore,
                    onboardingGateResolver = onboardingGateResolver,
                    mealBalanceEngine = mealBalanceEngine,
                    mealBalancePreferencesStore = mealBalancePreferencesStore,
                    mealReminderStore = mealReminderStore,
                    mealReminderScheduler = mealReminderScheduler,
                    npuCapabilityDetector = npuCapabilityDetector,
                    canCapturePhotos = canCapturePhotos,
                    sampleMealDescription = sampleMealDescription,
                    clock = clock
                )
            }
        }
    }
}
