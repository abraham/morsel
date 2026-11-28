package fyi.morsel.data.location

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import fyi.morsel.data.osm.NominatimEndpoint
import fyi.morsel.data.osm.OsmSettings
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Persists non-sensitive OpenStreetMap lookup preferences (`offlineOnly` and optional custom HTTPS
 * geocoding base URL). Never stores saved places, labels, addresses, coordinates, or search queries.
 */
interface LocationPreferencesStore {
    val settings: StateFlow<OsmSettings>

    suspend fun getSettings(): OsmSettings
    suspend fun setOfflineOnly(offlineOnly: Boolean): OsmSettings
    suspend fun setGeocodingBaseUrl(url: String): OsmSettings
    suspend fun resetGeocodingBaseUrl(): OsmSettings
    suspend fun clear(): OsmSettings
}

class InMemoryLocationPreferencesStore(initial: OsmSettings = OsmSettings()) : LocationPreferencesStore {
    private val _settings = MutableStateFlow(initial)
    override val settings: StateFlow<OsmSettings> = _settings.asStateFlow()

    override suspend fun getSettings(): OsmSettings = _settings.value

    override suspend fun setOfflineOnly(offlineOnly: Boolean): OsmSettings =
        _settings.value.copy(offlineOnly = offlineOnly).also { _settings.value = it }

    override suspend fun setGeocodingBaseUrl(url: String): OsmSettings {
        val normalized = NominatimEndpoint(url).baseUrl
        return _settings.value.copy(geocodingBaseUrl = normalized).also { _settings.value = it }
    }

    override suspend fun resetGeocodingBaseUrl(): OsmSettings =
        _settings.value.copy(geocodingBaseUrl = OsmSettings.DEFAULT_GEOCODING_BASE_URL).also { _settings.value = it }

    override suspend fun clear(): OsmSettings = OsmSettings().also { _settings.value = it }
}

/**
 * Persists non-sensitive OSM lookup configuration off the main thread in `morsel_location_prefs`,
 * cleared cleanly on `EncryptedStorage.reset()`.
 */
class SharedPreferencesLocationPreferencesStore(
    context: Context,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val prefsName: String = PREFS_NAME
) : LocationPreferencesStore {
    private val appContext = context.applicationContext
    private val mutex = Mutex()
    private var loaded = false
    private var cachedPrefs: SharedPreferences? = null

    private val _settings = MutableStateFlow(OsmSettings())
    override val settings: StateFlow<OsmSettings> = _settings.asStateFlow()

    override suspend fun getSettings(): OsmSettings = mutex.withLock { ensureLoadedLocked() }

    override suspend fun setOfflineOnly(offlineOnly: Boolean): OsmSettings = mutex.withLock {
        val updated = ensureLoadedLocked().copy(offlineOnly = offlineOnly)
        withContext(ioDispatcher) {
            prefsLocked().edit(commit = true) { putBoolean(KEY_OFFLINE_ONLY, offlineOnly) }
        }
        _settings.value = updated
        updated
    }

    override suspend fun setGeocodingBaseUrl(url: String): OsmSettings = mutex.withLock {
        val normalized = NominatimEndpoint(url).baseUrl
        val updated = ensureLoadedLocked().copy(geocodingBaseUrl = normalized)
        withContext(ioDispatcher) {
            prefsLocked().edit(commit = true) { putString(KEY_GEOCODING_BASE_URL, normalized) }
        }
        _settings.value = updated
        updated
    }

    override suspend fun resetGeocodingBaseUrl(): OsmSettings = mutex.withLock {
        val updated = ensureLoadedLocked().copy(geocodingBaseUrl = OsmSettings.DEFAULT_GEOCODING_BASE_URL)
        withContext(ioDispatcher) {
            prefsLocked().edit(commit = true) { remove(KEY_GEOCODING_BASE_URL) }
        }
        _settings.value = updated
        updated
    }

    override suspend fun clear(): OsmSettings = mutex.withLock {
        withContext(ioDispatcher) {
            prefsLocked().edit(commit = true) { clear() }
        }
        val reset = OsmSettings()
        loaded = true
        _settings.value = reset
        reset
    }

    private suspend fun ensureLoadedLocked(): OsmSettings {
        if (loaded) return _settings.value
        val diskSettings = withContext(ioDispatcher) {
            val prefs = prefsLocked()
            val offlineOnly = prefs.getBoolean(KEY_OFFLINE_ONLY, false)
            val rawUrl = prefs.getString(KEY_GEOCODING_BASE_URL, null)
            val safeUrl = rawUrl
                ?.let { runCatching { NominatimEndpoint(it).baseUrl }.getOrNull() }
                ?: OsmSettings.DEFAULT_GEOCODING_BASE_URL
            OsmSettings(offlineOnly = offlineOnly, geocodingBaseUrl = safeUrl)
        }
        loaded = true
        _settings.value = diskSettings
        return diskSettings
    }

    private fun prefsLocked(): SharedPreferences =
        cachedPrefs ?: appContext.getSharedPreferences(prefsName, Context.MODE_PRIVATE).also { cachedPrefs = it }

    companion object {
        const val PREFS_NAME = "morsel_location_prefs"
        private const val KEY_OFFLINE_ONLY = "offline_only"
        private const val KEY_GEOCODING_BASE_URL = "geocoding_base_url"
    }
}
