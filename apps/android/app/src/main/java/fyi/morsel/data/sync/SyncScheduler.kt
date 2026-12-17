package fyi.morsel.data.sync

import android.content.Context
import android.util.Log
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import java.time.Clock
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Abstraction over WorkManager scheduling so [SyncScheduler] cadence, constraints, and cancellation
 * are fully testable without Android framework initialization.
 */
interface SyncWorkBackend {
    fun schedulePeriodicSync(intervalHours: Long)
    fun cancelPeriodicSync()
    fun schedulePeriodicPhotoSync(intervalHours: Long)
    fun cancelPeriodicPhotoSync()
    fun cancelAllSyncWork()
}

class WorkManagerSyncWorkBackend(context: Context) : SyncWorkBackend {
    private val appContext = context.applicationContext

    private fun workManager(): WorkManager = WorkManager.getInstance(appContext)

    override fun schedulePeriodicSync(intervalHours: Long) {
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .setRequiresBatteryNotLow(true)
            .build()
        val request = PeriodicWorkRequestBuilder<SyncWorker>(intervalHours, TimeUnit.HOURS)
            .setConstraints(constraints)
            .setInputData(workDataOf(SyncWorker.KEY_SYNC_MODE to SyncWorker.MODE_FULL))
            .build()
        workManager().enqueueUniquePeriodicWork(
            UNIQUE_PERIODIC_SYNC_WORK,
            ExistingPeriodicWorkPolicy.UPDATE,
            request
        )
    }

    override fun cancelPeriodicSync() {
        workManager().cancelUniqueWork(UNIQUE_PERIODIC_SYNC_WORK)
    }

    override fun schedulePeriodicPhotoSync(intervalHours: Long) {
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.UNMETERED)
            .setRequiresBatteryNotLow(true)
            .build()
        val request = PeriodicWorkRequestBuilder<SyncWorker>(intervalHours, TimeUnit.HOURS)
            .setConstraints(constraints)
            .setInputData(workDataOf(SyncWorker.KEY_SYNC_MODE to SyncWorker.MODE_PHOTOS_ONLY))
            .build()
        workManager().enqueueUniquePeriodicWork(
            UNIQUE_PERIODIC_PHOTO_WORK,
            ExistingPeriodicWorkPolicy.UPDATE,
            request
        )
    }

    override fun cancelPeriodicPhotoSync() {
        workManager().cancelUniqueWork(UNIQUE_PERIODIC_PHOTO_WORK)
    }

    override fun cancelAllSyncWork() {
        val wm = workManager()
        wm.cancelUniqueWork(UNIQUE_PERIODIC_SYNC_WORK)
        wm.cancelUniqueWork(UNIQUE_PERIODIC_PHOTO_WORK)
    }

    companion object {
        const val UNIQUE_PERIODIC_SYNC_WORK = "morsel_periodic_sync"
        const val UNIQUE_PERIODIC_PHOTO_WORK = "morsel_periodic_photo_sync"
    }
}

/**
 * Coordinates all four Device Sync triggers from specs/device-sync.md Section 7.6:
 * - **Periodic background:** `PeriodicWorkRequest` (`ExistingPeriodicWorkPolicy.UPDATE`), `1 h` / `6 h` /
 *   `24 h` / `FOREGROUND_ONLY`, with `CONNECTED` + `requiresBatteryNotLow`, plus an `UNMETERED` photo worker
 *   when `wifiOnlyPhotos` is enabled.
 * - **App foreground:** debounced full cycle (`30 s` minimum since last completed cycle).
 * - **Local mutation:** `5 s` debounced cycle coalescing rapid foreground edits.
 * - **Manual ("Sync now"):** immediate cycle bypassing debounce.
 */
class SyncScheduler(
    private val preferencesStore: SyncPreferencesStore,
    private val workBackend: SyncWorkBackend,
    private val runSyncCycle: suspend () -> SyncCycleOutcome,
    private val scope: CoroutineScope,
    private val clock: Clock = Clock.systemUTC(),
    private val logWarning: (String, Throwable) -> Unit = { message, e -> Log.w(TAG, message, e) },
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) {
    private val debounceLock = Any()
    private var mutationDebounceJob: Job? = null
    private var foregroundJob: Job? = null

    @Volatile
    private var lastCompletedCycleAtMs: Long? = null

    /** Applies [prefs] (or reloads from [preferencesStore]) to WorkManager periodic schedules. */
    suspend fun refreshPeriodicSchedule(prefs: SyncPreferences? = null) = withContext(ioDispatcher) {
        val current = prefs ?: preferencesStore.getPreferences()
        if (!current.enabled || current.cadence == SyncCadence.FOREGROUND_ONLY) {
            workBackend.cancelAllSyncWork()
            return@withContext
        }
        val hours = intervalHoursFor(current.cadence)
        workBackend.schedulePeriodicSync(hours)
        if (current.wifiOnlyPhotos) {
            workBackend.schedulePeriodicPhotoSync(hours)
        } else {
            workBackend.cancelPeriodicPhotoSync()
        }
    }

    /**
     * Triggered when the app enters the foreground. Runs a full sync cycle if enabled and at least
     * [FOREGROUND_MIN_INTERVAL_MS] (`30 s`) have elapsed since the last completed cycle.
     */
    fun onAppForeground(): Job? {
        if (!preferencesStore.preferences.value.enabled) return null
        val last = lastCompletedCycleAtMs
        if (last != null && (clock.millis() - last) < FOREGROUND_MIN_INTERVAL_MS) {
            return null
        }
        synchronized(debounceLock) {
            if (foregroundJob?.isActive == true) return foregroundJob
            val job = scope.launch {
                try {
                    val prefs = preferencesStore.getPreferences()
                    if (!prefs.enabled) return@launch
                    executeAndRecordCompletion()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    logWarning("Foreground sync failed unexpectedly", e)
                }
            }
            foregroundJob = job
            return job
        }
    }

    /**
     * Triggered on local mutations to synced tables. Coalesces rapid edits with a [MUTATION_DEBOUNCE_MS] (`5 s`)
     * debounce window before launching a sync cycle.
     */
    fun onLocalMutation() {
        if (!preferencesStore.preferences.value.enabled) return
        synchronized(debounceLock) {
            mutationDebounceJob?.cancel()
            mutationDebounceJob = scope.launch {
                try {
                    delay(MUTATION_DEBOUNCE_MS)
                    val prefs = preferencesStore.getPreferences()
                    if (!prefs.enabled) return@launch
                    executeAndRecordCompletion()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    logWarning("Mutation-triggered sync failed unexpectedly", e)
                }
            }
        }
    }

    /** Immediate manual sync ("Sync now"), bypassing both the 30 s foreground and 5 s mutation debounces. */
    suspend fun syncNow(): SyncCycleOutcome {
        synchronized(debounceLock) {
            mutationDebounceJob?.cancel()
            mutationDebounceJob = null
        }
        return executeAndRecordCompletion()
    }

    /** Cancels all pending debounced triggers and periodic WorkManager jobs (used on turn-off & reset). */
    fun cancelAll() {
        synchronized(debounceLock) {
            mutationDebounceJob?.cancel()
            mutationDebounceJob = null
            foregroundJob?.cancel()
            foregroundJob = null
        }
        lastCompletedCycleAtMs = null
        workBackend.cancelAllSyncWork()
    }

    private suspend fun executeAndRecordCompletion(): SyncCycleOutcome = try {
        val outcome = runSyncCycle()
        if (outcome is SyncCycleOutcome.Completed) {
            lastCompletedCycleAtMs = outcome.syncedAtEpochMs
        }
        outcome
    } catch (e: CancellationException) {
        throw e
    }

    companion object {
        private const val TAG = "SyncScheduler"
        const val FOREGROUND_MIN_INTERVAL_MS: Long = 30_000L
        const val MUTATION_DEBOUNCE_MS: Long = 5_000L

        fun intervalHoursFor(cadence: SyncCadence): Long = when (cadence) {
            SyncCadence.HOURLY -> 1L
            SyncCadence.EVERY_6_HOURS -> 6L
            SyncCadence.DAILY -> 24L
            SyncCadence.FOREGROUND_ONLY -> 0L
        }
    }
}
