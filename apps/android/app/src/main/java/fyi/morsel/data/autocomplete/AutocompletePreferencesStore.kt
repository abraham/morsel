package fyi.morsel.data.autocomplete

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
 * Non-sensitive autocomplete display settings. Never contains food text or user history.
 */
data class AutocompletePreferences(val bundledCatalogEnabled: Boolean = true)

interface AutocompletePreferencesStore {
    val preferences: StateFlow<AutocompletePreferences>

    suspend fun getPreferences(): AutocompletePreferences
    suspend fun setBundledCatalogEnabled(enabled: Boolean): AutocompletePreferences
    suspend fun clear(): AutocompletePreferences
}

class InMemoryAutocompletePreferencesStore(initial: AutocompletePreferences = AutocompletePreferences()) :
    AutocompletePreferencesStore {
    private val _preferences = MutableStateFlow(initial)
    override val preferences: StateFlow<AutocompletePreferences> = _preferences.asStateFlow()

    override suspend fun getPreferences(): AutocompletePreferences = _preferences.value

    override suspend fun setBundledCatalogEnabled(enabled: Boolean): AutocompletePreferences =
        _preferences.value.copy(bundledCatalogEnabled = enabled).also { _preferences.value = it }

    override suspend fun clear(): AutocompletePreferences = AutocompletePreferences().also { _preferences.value = it }
}

/**
 * Persists the non-sensitive `bundledCatalogEnabled` toggle off the main thread in
 * `morsel_autocomplete_prefs`, cleared cleanly on `EncryptedStorage.reset()`.
 */
class SharedPreferencesAutocompletePreferencesStore(
    context: Context,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val prefsName: String = PREFS_NAME
) : AutocompletePreferencesStore {
    private val appContext = context.applicationContext
    private val mutex = Mutex()
    private var loaded = false
    private var cachedPrefs: SharedPreferences? = null

    private val _preferences = MutableStateFlow(AutocompletePreferences())
    override val preferences: StateFlow<AutocompletePreferences> = _preferences.asStateFlow()

    override suspend fun getPreferences(): AutocompletePreferences = mutex.withLock { ensureLoadedLocked() }

    override suspend fun setBundledCatalogEnabled(enabled: Boolean): AutocompletePreferences = mutex.withLock {
        val updated = ensureLoadedLocked().copy(bundledCatalogEnabled = enabled)
        withContext(ioDispatcher) {
            prefsLocked().edit(commit = true) { putBoolean(KEY_BUNDLED_CATALOG_ENABLED, enabled) }
        }
        _preferences.value = updated
        updated
    }

    override suspend fun clear(): AutocompletePreferences = mutex.withLock {
        withContext(ioDispatcher) {
            prefsLocked().edit(commit = true) { clear() }
        }
        val reset = AutocompletePreferences()
        loaded = true
        _preferences.value = reset
        reset
    }

    private suspend fun ensureLoadedLocked(): AutocompletePreferences {
        if (loaded) return _preferences.value
        val diskPrefs = withContext(ioDispatcher) {
            val prefs = prefsLocked()
            AutocompletePreferences(
                bundledCatalogEnabled = prefs.getBoolean(KEY_BUNDLED_CATALOG_ENABLED, true)
            )
        }
        loaded = true
        _preferences.value = diskPrefs
        return diskPrefs
    }

    private fun prefsLocked(): SharedPreferences =
        cachedPrefs ?: appContext.getSharedPreferences(prefsName, Context.MODE_PRIVATE).also { cachedPrefs = it }

    companion object {
        const val PREFS_NAME = "morsel_autocomplete_prefs"
        private const val KEY_BUNDLED_CATALOG_ENABLED = "bundled_catalog_enabled"
    }
}
