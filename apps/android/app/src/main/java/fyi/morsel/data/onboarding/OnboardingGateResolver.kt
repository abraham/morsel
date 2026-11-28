package fyi.morsel.data.onboarding

import java.time.Clock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

enum class OnboardingGateState {
    CHECKING,
    SHOW_ONBOARDING,
    COMPLETED
}

/**
 * Resolves whether first-time onboarding should appear once encrypted storage is ready.
 *
 * Upgrade-safe: if onboarding has not been recorded yet (`completedVersion == 0`), checks
 * [hasExistingUserData] off the main thread and silently marks onboarding complete when any
 * existing entries, planned entries, goals, or enabled reminders are present.
 */
class OnboardingGateResolver(
    private val preferencesStore: OnboardingPreferencesStore,
    private val hasExistingUserData: suspend () -> Boolean,
    private val clock: Clock = Clock.systemUTC(),
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) {
    private val mutex = Mutex()
    private val _state = MutableStateFlow(OnboardingGateState.CHECKING)
    val state: StateFlow<OnboardingGateState> = _state.asStateFlow()

    suspend fun resolve(): OnboardingGateState = mutex.withLock {
        val current = _state.value
        if (current != OnboardingGateState.CHECKING) return current

        val prefs = preferencesStore.getPreferences()
        if (prefs.isCompleted) {
            _state.value = OnboardingGateState.COMPLETED
            return OnboardingGateState.COMPLETED
        }

        val hasData = try {
            withContext(ioDispatcher) { hasExistingUserData() }
        } catch (e: CancellationException) {
            throw e
        }

        return if (hasData) {
            preferencesStore.markCompleted(
                version = OnboardingPreferences.CURRENT_ONBOARDING_VERSION,
                completedAtEpochMillis = clock.millis()
            )
            _state.value = OnboardingGateState.COMPLETED
            OnboardingGateState.COMPLETED
        } else {
            _state.value = OnboardingGateState.SHOW_ONBOARDING
            OnboardingGateState.SHOW_ONBOARDING
        }
    }

    suspend fun markCompleted(): OnboardingGateState = mutex.withLock {
        preferencesStore.markCompleted(
            version = OnboardingPreferences.CURRENT_ONBOARDING_VERSION,
            completedAtEpochMillis = clock.millis()
        )
        _state.value = OnboardingGateState.COMPLETED
        OnboardingGateState.COMPLETED
    }

    suspend fun reset() = mutex.withLock {
        preferencesStore.clear()
        _state.value = OnboardingGateState.CHECKING
    }
}
