package fyi.morsel.data.onboarding

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Non-sensitive completion metadata for Morsel's first-time onboarding flow.
 * Never contains meal descriptions, goals, or any user-entered content.
 */
data class OnboardingPreferences(val completedVersion: Int = 0, val completedAtEpochMillis: Long? = null) {
    val isCompleted: Boolean
        get() = completedVersion >= CURRENT_ONBOARDING_VERSION

    companion object {
        const val CURRENT_ONBOARDING_VERSION = 1
    }
}

interface OnboardingPreferencesStore {
    val preferences: StateFlow<OnboardingPreferences>

    suspend fun getPreferences(): OnboardingPreferences

    suspend fun markCompleted(
        version: Int = OnboardingPreferences.CURRENT_ONBOARDING_VERSION,
        completedAtEpochMillis: Long
    ): OnboardingPreferences

    suspend fun clear(): OnboardingPreferences
}

class InMemoryOnboardingPreferencesStore(initial: OnboardingPreferences = OnboardingPreferences()) :
    OnboardingPreferencesStore {
    private val _preferences = MutableStateFlow(initial)
    override val preferences: StateFlow<OnboardingPreferences> = _preferences.asStateFlow()

    override suspend fun getPreferences(): OnboardingPreferences = _preferences.value

    override suspend fun markCompleted(version: Int, completedAtEpochMillis: Long): OnboardingPreferences {
        val updated = OnboardingPreferences(
            completedVersion = version.coerceAtLeast(_preferences.value.completedVersion),
            completedAtEpochMillis = completedAtEpochMillis.takeIf { it > 0L }
        )
        _preferences.value = updated
        return updated
    }

    override suspend fun clear(): OnboardingPreferences = OnboardingPreferences().also { _preferences.value = it }
}

/**
 * Persists non-sensitive onboarding completion metadata off the main thread in
 * `morsel_onboarding_prefs`, cleared cleanly on `EncryptedStorage.reset()`.
 */
class SharedPreferencesOnboardingPreferencesStore(
    context: Context,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val prefsName: String = PREFS_NAME
) : OnboardingPreferencesStore {
    private val appContext = context.applicationContext
    private val mutex = Mutex()
    private var loaded = false
    private var cachedPrefs: SharedPreferences? = null

    private val _preferences = MutableStateFlow(OnboardingPreferences())
    override val preferences: StateFlow<OnboardingPreferences> = _preferences.asStateFlow()

    override suspend fun getPreferences(): OnboardingPreferences = mutex.withLock { ensureLoadedLocked() }

    override suspend fun markCompleted(version: Int, completedAtEpochMillis: Long): OnboardingPreferences =
        mutex.withLock {
            val current = ensureLoadedLocked()
            val resolvedVersion = version.coerceAtLeast(current.completedVersion)
            val resolvedTimestamp = completedAtEpochMillis.takeIf { it > 0L }
            val updated = OnboardingPreferences(
                completedVersion = resolvedVersion,
                completedAtEpochMillis = resolvedTimestamp
            )
            withContext(ioDispatcher) {
                prefsLocked().edit(commit = true) {
                    putInt(KEY_COMPLETED_VERSION, resolvedVersion)
                    if (resolvedTimestamp != null) {
                        putLong(KEY_COMPLETED_AT_EPOCH_MILLIS, resolvedTimestamp)
                    } else {
                        remove(KEY_COMPLETED_AT_EPOCH_MILLIS)
                    }
                }
            }
            _preferences.value = updated
            updated
        }

    override suspend fun clear(): OnboardingPreferences = mutex.withLock {
        withContext(ioDispatcher) {
            prefsLocked().edit(commit = true) { clear() }
        }
        val reset = OnboardingPreferences()
        loaded = true
        _preferences.value = reset
        reset
    }

    private suspend fun ensureLoadedLocked(): OnboardingPreferences {
        if (loaded) return _preferences.value
        val diskPrefs = withContext(ioDispatcher) {
            val prefs = prefsLocked()
            val version = prefs.getInt(KEY_COMPLETED_VERSION, 0)
            val completedAt = prefs.getLong(KEY_COMPLETED_AT_EPOCH_MILLIS, -1L).takeIf { it > 0L }
            OnboardingPreferences(
                completedVersion = version,
                completedAtEpochMillis = completedAt
            )
        }
        loaded = true
        _preferences.value = diskPrefs
        return diskPrefs
    }

    private fun prefsLocked(): SharedPreferences =
        cachedPrefs ?: appContext.getSharedPreferences(prefsName, Context.MODE_PRIVATE).also { cachedPrefs = it }

    companion object {
        const val PREFS_NAME = "morsel_onboarding_prefs"
        private const val KEY_COMPLETED_VERSION = "completed_version"
        private const val KEY_COMPLETED_AT_EPOCH_MILLIS = "completed_at_epoch_millis"
    }
}
