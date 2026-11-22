package fyi.morsel.data.ai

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

data class AiPreferences(
    val wifiOnlyDownload: Boolean = true,
    val autoDescribePhotos: Boolean = true,
    val installedArtifactId: String? = null,
    val pendingDownloadId: Long? = null,
    val pendingArtifactId: String? = null
)

interface AiPreferencesStore {
    val preferences: StateFlow<AiPreferences>

    suspend fun getPreferences(): AiPreferences
    suspend fun setWifiOnlyDownload(enabled: Boolean): AiPreferences
    suspend fun setAutoDescribePhotos(enabled: Boolean): AiPreferences
    suspend fun setInstalledArtifactId(artifactId: String?): AiPreferences
    suspend fun setPendingDownload(downloadId: Long?, artifactId: String?): AiPreferences
    suspend fun clear(): AiPreferences
}

class InMemoryAiPreferencesStore(initial: AiPreferences = AiPreferences()) : AiPreferencesStore {
    private val _preferences = MutableStateFlow(initial)
    override val preferences: StateFlow<AiPreferences> = _preferences.asStateFlow()

    override suspend fun getPreferences(): AiPreferences = _preferences.value

    override suspend fun setWifiOnlyDownload(enabled: Boolean): AiPreferences =
        _preferences.value.copy(wifiOnlyDownload = enabled).also { _preferences.value = it }

    override suspend fun setAutoDescribePhotos(enabled: Boolean): AiPreferences =
        _preferences.value.copy(autoDescribePhotos = enabled).also { _preferences.value = it }

    override suspend fun setInstalledArtifactId(artifactId: String?): AiPreferences =
        _preferences.value.copy(installedArtifactId = artifactId).also { _preferences.value = it }

    override suspend fun setPendingDownload(downloadId: Long?, artifactId: String?): AiPreferences = _preferences.value
        .copy(pendingDownloadId = downloadId, pendingArtifactId = artifactId)
        .also { _preferences.value = it }

    override suspend fun clear(): AiPreferences = AiPreferences().also { _preferences.value = it }
}

/**
 * Persists non-sensitive on-device AI settings and installed model artifact ID off the main thread.
 */
class SharedPreferencesAiPreferencesStore(
    context: Context,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val prefsName: String = PREFS_NAME
) : AiPreferencesStore {
    private val appContext = context.applicationContext
    private val mutex = Mutex()
    private var loaded = false
    private var cachedPrefs: SharedPreferences? = null

    private val _preferences = MutableStateFlow(AiPreferences())
    override val preferences: StateFlow<AiPreferences> = _preferences.asStateFlow()

    override suspend fun getPreferences(): AiPreferences = mutex.withLock { ensureLoadedLocked() }

    override suspend fun setWifiOnlyDownload(enabled: Boolean): AiPreferences = mutex.withLock {
        val updated = ensureLoadedLocked().copy(wifiOnlyDownload = enabled)
        withContext(ioDispatcher) {
            prefsLocked().edit(commit = true) { putBoolean(KEY_WIFI_ONLY, enabled) }
        }
        _preferences.value = updated
        updated
    }

    override suspend fun setAutoDescribePhotos(enabled: Boolean): AiPreferences = mutex.withLock {
        val updated = ensureLoadedLocked().copy(autoDescribePhotos = enabled)
        withContext(ioDispatcher) {
            prefsLocked().edit(commit = true) { putBoolean(KEY_AUTO_DESCRIBE, enabled) }
        }
        _preferences.value = updated
        updated
    }

    override suspend fun setInstalledArtifactId(artifactId: String?): AiPreferences = mutex.withLock {
        val updated = ensureLoadedLocked().copy(installedArtifactId = artifactId)
        withContext(ioDispatcher) {
            prefsLocked().edit(commit = true) {
                if (artifactId ==
                    null
                ) {
                    remove(KEY_INSTALLED_ARTIFACT_ID)
                } else {
                    putString(KEY_INSTALLED_ARTIFACT_ID, artifactId)
                }
            }
        }
        _preferences.value = updated
        updated
    }

    override suspend fun setPendingDownload(downloadId: Long?, artifactId: String?): AiPreferences = mutex.withLock {
        val updated = ensureLoadedLocked().copy(
            pendingDownloadId = downloadId,
            pendingArtifactId = artifactId
        )
        withContext(ioDispatcher) {
            prefsLocked().edit(commit = true) {
                if (downloadId == null || artifactId == null) {
                    remove(KEY_PENDING_DOWNLOAD_ID)
                    remove(KEY_PENDING_ARTIFACT_ID)
                } else {
                    putLong(KEY_PENDING_DOWNLOAD_ID, downloadId)
                    putString(KEY_PENDING_ARTIFACT_ID, artifactId)
                }
            }
        }
        _preferences.value = updated
        updated
    }

    override suspend fun clear(): AiPreferences = mutex.withLock {
        withContext(ioDispatcher) {
            prefsLocked().edit(commit = true) { clear() }
        }
        val reset = AiPreferences()
        loaded = true
        _preferences.value = reset
        reset
    }

    private suspend fun ensureLoadedLocked(): AiPreferences {
        if (loaded) return _preferences.value
        val diskPrefs = withContext(ioDispatcher) {
            val prefs = prefsLocked()
            val pendingId = if (prefs.contains(KEY_PENDING_DOWNLOAD_ID)) {
                prefs.getLong(KEY_PENDING_DOWNLOAD_ID, -1L).takeIf { it >= 0L }
            } else {
                null
            }
            val pendingArtifact = prefs.getString(KEY_PENDING_ARTIFACT_ID, null)
            AiPreferences(
                wifiOnlyDownload = prefs.getBoolean(KEY_WIFI_ONLY, true),
                autoDescribePhotos = prefs.getBoolean(KEY_AUTO_DESCRIBE, true),
                installedArtifactId = prefs.getString(KEY_INSTALLED_ARTIFACT_ID, null),
                pendingDownloadId = if (pendingId != null && pendingArtifact != null) pendingId else null,
                pendingArtifactId = if (pendingId != null && pendingArtifact != null) pendingArtifact else null
            )
        }
        loaded = true
        _preferences.value = diskPrefs
        return diskPrefs
    }

    private fun prefsLocked(): SharedPreferences =
        cachedPrefs ?: appContext.getSharedPreferences(prefsName, Context.MODE_PRIVATE).also { cachedPrefs = it }

    companion object {
        const val PREFS_NAME = "morsel_ai_prefs"
        private const val KEY_WIFI_ONLY = "wifi_only_download"
        private const val KEY_AUTO_DESCRIBE = "auto_describe_photos"
        private const val KEY_INSTALLED_ARTIFACT_ID = "installed_artifact_id"
        private const val KEY_PENDING_DOWNLOAD_ID = "pending_download_id"
        private const val KEY_PENDING_ARTIFACT_ID = "pending_artifact_id"
    }
}
