package fyi.morsel.data.signals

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

interface SignalsPreferencesStore {
    val preferences: StateFlow<SignalsPreferences>

    suspend fun getPreferences(): SignalsPreferences
    suspend fun setActionCollectionEnabled(enabled: Boolean): SignalsPreferences
    suspend fun setSelectedWindowDays(windowDays: Int): SignalsPreferences
    suspend fun setLateNightHour(hour: Int): SignalsPreferences
    suspend fun clear(): SignalsPreferences
}

class InMemorySignalsPreferencesStore(initial: SignalsPreferences = SignalsPreferences()) : SignalsPreferencesStore {
    private val _preferences = MutableStateFlow(initial.normalized())
    override val preferences: StateFlow<SignalsPreferences> = _preferences.asStateFlow()

    override suspend fun getPreferences(): SignalsPreferences = _preferences.value

    override suspend fun setActionCollectionEnabled(enabled: Boolean): SignalsPreferences =
        _preferences.value.copy(actionCollectionEnabled = enabled).also { _preferences.value = it }

    override suspend fun setSelectedWindowDays(windowDays: Int): SignalsPreferences = _preferences.value
        .copy(selectedWindowDays = SignalsPreferences.normalizeWindowDays(windowDays))
        .also { _preferences.value = it }

    override suspend fun setLateNightHour(hour: Int): SignalsPreferences = _preferences.value
        .copy(lateNightHour = SignalsPreferences.normalizeLateNightHour(hour))
        .also { _preferences.value = it }

    override suspend fun clear(): SignalsPreferences = SignalsPreferences().also { _preferences.value = it }
}

/**
 * Persists non-sensitive Signals settings off the main thread in `morsel_signals_prefs`.
 * Never stores derived metrics, habit scores, meal times, or event counts.
 */
class SharedPreferencesSignalsPreferencesStore(
    context: Context,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val prefsName: String = PREFS_NAME
) : SignalsPreferencesStore {
    private val appContext = context.applicationContext
    private val mutex = Mutex()
    private var loaded = false
    private var cachedPrefs: SharedPreferences? = null

    private val _preferences = MutableStateFlow(SignalsPreferences())
    override val preferences: StateFlow<SignalsPreferences> = _preferences.asStateFlow()

    override suspend fun getPreferences(): SignalsPreferences = mutex.withLock { ensureLoadedLocked() }

    override suspend fun setActionCollectionEnabled(enabled: Boolean): SignalsPreferences = mutex.withLock {
        val updated = ensureLoadedLocked().copy(actionCollectionEnabled = enabled)
        withContext(ioDispatcher) {
            prefsLocked().edit(commit = true) { putBoolean(KEY_ACTION_COLLECTION_ENABLED, enabled) }
        }
        _preferences.value = updated
        updated
    }

    override suspend fun setSelectedWindowDays(windowDays: Int): SignalsPreferences = mutex.withLock {
        val normalized = SignalsPreferences.normalizeWindowDays(windowDays)
        val updated = ensureLoadedLocked().copy(selectedWindowDays = normalized)
        withContext(ioDispatcher) {
            prefsLocked().edit(commit = true) { putInt(KEY_SELECTED_WINDOW_DAYS, normalized) }
        }
        _preferences.value = updated
        updated
    }

    override suspend fun setLateNightHour(hour: Int): SignalsPreferences = mutex.withLock {
        val normalized = SignalsPreferences.normalizeLateNightHour(hour)
        val updated = ensureLoadedLocked().copy(lateNightHour = normalized)
        withContext(ioDispatcher) {
            prefsLocked().edit(commit = true) { putInt(KEY_LATE_NIGHT_HOUR, normalized) }
        }
        _preferences.value = updated
        updated
    }

    override suspend fun clear(): SignalsPreferences = mutex.withLock {
        withContext(ioDispatcher) {
            prefsLocked().edit(commit = true) { clear() }
        }
        val reset = SignalsPreferences()
        loaded = true
        _preferences.value = reset
        reset
    }

    private suspend fun ensureLoadedLocked(): SignalsPreferences {
        if (loaded) return _preferences.value
        val diskPrefs = withContext(ioDispatcher) {
            val prefs = prefsLocked()
            SignalsPreferences(
                actionCollectionEnabled = prefs.getBoolean(KEY_ACTION_COLLECTION_ENABLED, true),
                selectedWindowDays = prefs.getInt(
                    KEY_SELECTED_WINDOW_DAYS,
                    SignalsPreferences.DEFAULT_WINDOW_DAYS
                ),
                lateNightHour = prefs.getInt(
                    KEY_LATE_NIGHT_HOUR,
                    SignalsPreferences.DEFAULT_LATE_NIGHT_HOUR
                )
            ).normalized()
        }
        loaded = true
        _preferences.value = diskPrefs
        return diskPrefs
    }

    private fun prefsLocked(): SharedPreferences =
        cachedPrefs ?: appContext.getSharedPreferences(prefsName, Context.MODE_PRIVATE).also { cachedPrefs = it }

    companion object {
        const val PREFS_NAME = "morsel_signals_prefs"
        private const val KEY_ACTION_COLLECTION_ENABLED = "action_collection_enabled"
        private const val KEY_SELECTED_WINDOW_DAYS = "selected_window_days"
        private const val KEY_LATE_NIGHT_HOUR = "late_night_hour"
    }
}
