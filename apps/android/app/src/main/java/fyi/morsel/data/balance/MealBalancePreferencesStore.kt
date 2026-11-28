package fyi.morsel.data.balance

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
 * Non-sensitive Meal Balance display preferences. Never contains food descriptions, personal
 * phrase overrides, or meal contents.
 */
data class MealBalancePreferences(val highlightsEnabled: Boolean = true)

interface MealBalancePreferencesStore {
    val preferences: StateFlow<MealBalancePreferences>

    suspend fun getPreferences(): MealBalancePreferences
    suspend fun setHighlightsEnabled(enabled: Boolean): MealBalancePreferences
    suspend fun clear(): MealBalancePreferences
}

class InMemoryMealBalancePreferencesStore(initial: MealBalancePreferences = MealBalancePreferences()) :
    MealBalancePreferencesStore {
    private val _preferences = MutableStateFlow(initial)
    override val preferences: StateFlow<MealBalancePreferences> = _preferences.asStateFlow()

    override suspend fun getPreferences(): MealBalancePreferences = _preferences.value

    override suspend fun setHighlightsEnabled(enabled: Boolean): MealBalancePreferences =
        _preferences.value.copy(highlightsEnabled = enabled).also { _preferences.value = it }

    override suspend fun clear(): MealBalancePreferences = MealBalancePreferences().also { _preferences.value = it }
}

/**
 * Persists the non-sensitive `highlightsEnabled` toggle off the main thread in
 * `morsel_meal_balance_prefs`, cleared cleanly on `EncryptedStorage.reset()`.
 */
class SharedPreferencesMealBalancePreferencesStore(
    context: Context,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val prefsName: String = PREFS_NAME
) : MealBalancePreferencesStore {
    private val appContext = context.applicationContext
    private val mutex = Mutex()
    private var loaded = false
    private var cachedPrefs: SharedPreferences? = null

    private val _preferences = MutableStateFlow(MealBalancePreferences())
    override val preferences: StateFlow<MealBalancePreferences> = _preferences.asStateFlow()

    override suspend fun getPreferences(): MealBalancePreferences = mutex.withLock { ensureLoadedLocked() }

    override suspend fun setHighlightsEnabled(enabled: Boolean): MealBalancePreferences = mutex.withLock {
        val updated = ensureLoadedLocked().copy(highlightsEnabled = enabled)
        withContext(ioDispatcher) {
            prefsLocked().edit(commit = true) { putBoolean(KEY_HIGHLIGHTS_ENABLED, enabled) }
        }
        _preferences.value = updated
        updated
    }

    override suspend fun clear(): MealBalancePreferences = mutex.withLock {
        withContext(ioDispatcher) {
            prefsLocked().edit(commit = true) { clear() }
        }
        val reset = MealBalancePreferences()
        loaded = true
        _preferences.value = reset
        reset
    }

    private suspend fun ensureLoadedLocked(): MealBalancePreferences {
        if (loaded) return _preferences.value
        val diskPrefs = withContext(ioDispatcher) {
            val prefs = prefsLocked()
            MealBalancePreferences(
                highlightsEnabled = prefs.getBoolean(KEY_HIGHLIGHTS_ENABLED, true)
            )
        }
        loaded = true
        _preferences.value = diskPrefs
        return diskPrefs
    }

    private fun prefsLocked(): SharedPreferences =
        cachedPrefs ?: appContext.getSharedPreferences(prefsName, Context.MODE_PRIVATE).also { cachedPrefs = it }

    companion object {
        const val PREFS_NAME = "morsel_meal_balance_prefs"
        private const val KEY_HIGHLIGHTS_ENABLED = "highlights_enabled"
    }
}
