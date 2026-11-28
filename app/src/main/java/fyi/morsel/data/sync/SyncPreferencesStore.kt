package fyi.morsel.data.sync

import android.content.Context
import android.content.SharedPreferences
import androidx.annotation.Keep
import androidx.core.content.edit
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

@Keep
enum class SyncCadence {
    HOURLY,
    EVERY_6_HOURS,
    DAILY,
    FOREGROUND_ONLY
}

/**
 * Non-sensitive sync toggles persisted in `morsel_sync_prefs` (specs/device-sync.md Section 2.1).
 * WebDAV URLs, usernames, passwords/tokens, and `vaultKey` MUST NEVER be stored here.
 */
data class SyncPreferences(
    val enabled: Boolean = false,
    val cadence: SyncCadence = SyncCadence.EVERY_6_HOURS,
    val wifiOnlyPhotos: Boolean = true,
    val recoveryPhraseBackedUp: Boolean = false,
    val lastStatusSummary: String? = null,
    val lastDailyGcAtMs: Long? = null,
    val lastWeeklyStraySweepAtMs: Long? = null
)

interface SyncPreferencesStore {
    val preferences: StateFlow<SyncPreferences>

    suspend fun getPreferences(): SyncPreferences
    suspend fun setEnabled(enabled: Boolean): SyncPreferences
    suspend fun setCadence(cadence: SyncCadence): SyncPreferences
    suspend fun setWifiOnlyPhotos(wifiOnly: Boolean): SyncPreferences
    suspend fun setRecoveryPhraseBackedUp(backedUp: Boolean): SyncPreferences
    suspend fun setLastStatusSummary(summary: String?): SyncPreferences
    suspend fun setLastDailyGcAtMs(epochMs: Long?): SyncPreferences
    suspend fun setLastWeeklyStraySweepAtMs(epochMs: Long?): SyncPreferences
    suspend fun clear(): SyncPreferences
}

class InMemorySyncPreferencesStore(initial: SyncPreferences = SyncPreferences()) : SyncPreferencesStore {
    private val _preferences = MutableStateFlow(initial)
    override val preferences: StateFlow<SyncPreferences> = _preferences.asStateFlow()

    override suspend fun getPreferences(): SyncPreferences = _preferences.value

    override suspend fun setEnabled(enabled: Boolean): SyncPreferences =
        _preferences.value.copy(enabled = enabled).also { _preferences.value = it }

    override suspend fun setCadence(cadence: SyncCadence): SyncPreferences =
        _preferences.value.copy(cadence = cadence).also { _preferences.value = it }

    override suspend fun setWifiOnlyPhotos(wifiOnly: Boolean): SyncPreferences =
        _preferences.value.copy(wifiOnlyPhotos = wifiOnly).also { _preferences.value = it }

    override suspend fun setRecoveryPhraseBackedUp(backedUp: Boolean): SyncPreferences =
        _preferences.value.copy(recoveryPhraseBackedUp = backedUp).also { _preferences.value = it }

    override suspend fun setLastStatusSummary(summary: String?): SyncPreferences =
        _preferences.value.copy(lastStatusSummary = summary).also { _preferences.value = it }

    override suspend fun setLastDailyGcAtMs(epochMs: Long?): SyncPreferences =
        _preferences.value.copy(lastDailyGcAtMs = epochMs).also { _preferences.value = it }

    override suspend fun setLastWeeklyStraySweepAtMs(epochMs: Long?): SyncPreferences =
        _preferences.value.copy(lastWeeklyStraySweepAtMs = epochMs).also { _preferences.value = it }

    override suspend fun clear(): SyncPreferences = SyncPreferences().also { _preferences.value = it }
}

/**
 * Persists non-sensitive Device Sync settings off the main thread in `morsel_sync_prefs`.
 */
class SharedPreferencesSyncPreferencesStore(
    context: Context,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val prefsName: String = PREFS_NAME
) : SyncPreferencesStore {
    private val appContext = context.applicationContext
    private val mutex = Mutex()
    private var loaded = false
    private var cachedPrefs: SharedPreferences? = null

    private val _preferences = MutableStateFlow(SyncPreferences())
    override val preferences: StateFlow<SyncPreferences> = _preferences.asStateFlow()

    override suspend fun getPreferences(): SyncPreferences = mutex.withLock { ensureLoadedLocked() }

    override suspend fun setEnabled(enabled: Boolean): SyncPreferences = mutex.withLock {
        val updated = ensureLoadedLocked().copy(enabled = enabled)
        withContext(ioDispatcher) {
            prefsLocked().edit(commit = true) { putBoolean(KEY_ENABLED, enabled) }
        }
        _preferences.value = updated
        updated
    }

    override suspend fun setCadence(cadence: SyncCadence): SyncPreferences = mutex.withLock {
        val updated = ensureLoadedLocked().copy(cadence = cadence)
        withContext(ioDispatcher) {
            prefsLocked().edit(commit = true) { putString(KEY_CADENCE, cadence.name) }
        }
        _preferences.value = updated
        updated
    }

    override suspend fun setWifiOnlyPhotos(wifiOnly: Boolean): SyncPreferences = mutex.withLock {
        val updated = ensureLoadedLocked().copy(wifiOnlyPhotos = wifiOnly)
        withContext(ioDispatcher) {
            prefsLocked().edit(commit = true) { putBoolean(KEY_WIFI_ONLY_PHOTOS, wifiOnly) }
        }
        _preferences.value = updated
        updated
    }

    override suspend fun setRecoveryPhraseBackedUp(backedUp: Boolean): SyncPreferences = mutex.withLock {
        val updated = ensureLoadedLocked().copy(recoveryPhraseBackedUp = backedUp)
        withContext(ioDispatcher) {
            prefsLocked().edit(commit = true) { putBoolean(KEY_RECOVERY_PHRASE_BACKED_UP, backedUp) }
        }
        _preferences.value = updated
        updated
    }

    override suspend fun setLastStatusSummary(summary: String?): SyncPreferences = mutex.withLock {
        val updated = ensureLoadedLocked().copy(lastStatusSummary = summary)
        withContext(ioDispatcher) {
            prefsLocked().edit(commit = true) {
                if (summary == null) {
                    remove(KEY_LAST_STATUS_SUMMARY)
                } else {
                    putString(KEY_LAST_STATUS_SUMMARY, summary)
                }
            }
        }
        _preferences.value = updated
        updated
    }

    override suspend fun setLastDailyGcAtMs(epochMs: Long?): SyncPreferences = mutex.withLock {
        val updated = ensureLoadedLocked().copy(lastDailyGcAtMs = epochMs)
        withContext(ioDispatcher) {
            prefsLocked().edit(commit = true) {
                if (epochMs == null) remove(KEY_LAST_DAILY_GC_AT) else putLong(KEY_LAST_DAILY_GC_AT, epochMs)
            }
        }
        _preferences.value = updated
        updated
    }

    override suspend fun setLastWeeklyStraySweepAtMs(epochMs: Long?): SyncPreferences = mutex.withLock {
        val updated = ensureLoadedLocked().copy(lastWeeklyStraySweepAtMs = epochMs)
        withContext(ioDispatcher) {
            prefsLocked().edit(commit = true) {
                if (epochMs == null) {
                    remove(KEY_LAST_WEEKLY_STRAY_SWEEP_AT)
                } else {
                    putLong(KEY_LAST_WEEKLY_STRAY_SWEEP_AT, epochMs)
                }
            }
        }
        _preferences.value = updated
        updated
    }

    override suspend fun clear(): SyncPreferences = mutex.withLock {
        withContext(ioDispatcher) {
            prefsLocked().edit(commit = true) { clear() }
        }
        val reset = SyncPreferences()
        loaded = true
        _preferences.value = reset
        reset
    }

    private suspend fun ensureLoadedLocked(): SyncPreferences {
        if (loaded) return _preferences.value
        val diskPrefs = withContext(ioDispatcher) {
            val prefs = prefsLocked()
            val cadenceName = prefs.getString(KEY_CADENCE, null)
            val cadence = cadenceName?.let { name -> SyncCadence.entries.firstOrNull { it.name == name } }
                ?: SyncCadence.EVERY_6_HOURS
            SyncPreferences(
                enabled = prefs.getBoolean(KEY_ENABLED, false),
                cadence = cadence,
                wifiOnlyPhotos = prefs.getBoolean(KEY_WIFI_ONLY_PHOTOS, true),
                recoveryPhraseBackedUp = prefs.getBoolean(KEY_RECOVERY_PHRASE_BACKED_UP, false),
                lastStatusSummary = prefs.getString(KEY_LAST_STATUS_SUMMARY, null),
                lastDailyGcAtMs = if (prefs.contains(KEY_LAST_DAILY_GC_AT)) {
                    prefs.getLong(KEY_LAST_DAILY_GC_AT, 0L)
                } else {
                    null
                },
                lastWeeklyStraySweepAtMs = if (prefs.contains(KEY_LAST_WEEKLY_STRAY_SWEEP_AT)) {
                    prefs.getLong(KEY_LAST_WEEKLY_STRAY_SWEEP_AT, 0L)
                } else {
                    null
                }
            )
        }
        loaded = true
        _preferences.value = diskPrefs
        return diskPrefs
    }

    private fun prefsLocked(): SharedPreferences =
        cachedPrefs ?: appContext.getSharedPreferences(prefsName, Context.MODE_PRIVATE).also { cachedPrefs = it }

    companion object {
        const val PREFS_NAME = "morsel_sync_prefs"
        private const val KEY_ENABLED = "sync_enabled"
        private const val KEY_CADENCE = "sync_cadence"
        private const val KEY_WIFI_ONLY_PHOTOS = "wifi_only_photos"
        private const val KEY_RECOVERY_PHRASE_BACKED_UP = "recovery_phrase_backed_up"
        private const val KEY_LAST_STATUS_SUMMARY = "last_status_summary"
        private const val KEY_LAST_DAILY_GC_AT = "sync_last_daily_gc_at"
        private const val KEY_LAST_WEEKLY_STRAY_SWEEP_AT = "sync_last_weekly_stray_sweep_at"
    }
}
