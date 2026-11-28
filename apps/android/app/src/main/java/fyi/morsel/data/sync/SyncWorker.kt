package fyi.morsel.data.sync

import android.app.KeyguardManager
import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ListenableWorker
import androidx.work.WorkerParameters
import fyi.morsel.data.EncryptedStorage
import fyi.morsel.data.StorageStatus

/**
 * Implemented by [fyi.morsel.MorselApplication] so [SyncWorker] accesses sync services without
 * depending on UI or concrete application internals.
 */
interface SyncEntryPoint {
    val encryptedStorage: EncryptedStorage
    val syncEngine: SyncEngine
    val syncPreferencesStore: SyncPreferencesStore
}

/**
 * Pure decision runner for [SyncWorker] so locked-device skipping, retry classification, and
 * full vs. photo-only modes are unit-testable on the JVM as well as via WorkManager.
 */
object SyncWorkerRunner {
    suspend fun execute(
        mode: String,
        isDeviceLocked: () -> Boolean,
        ensureStorageReady: suspend () -> Boolean,
        isSyncEnabled: suspend () -> Boolean,
        runFullCycle: suspend () -> SyncCycleOutcome,
        runPhotoSyncOnly: suspend () -> SyncCycleOutcome
    ): ListenableWorker.Result {
        // Section 7.6: All three wrapped keys require an unlocked device; check lock state FIRST
        // and return Result.success() silently (NEVER Result.retry()).
        if (isDeviceLocked()) {
            return ListenableWorker.Result.success()
        }
        if (!isSyncEnabled()) {
            return ListenableWorker.Result.success()
        }
        if (!ensureStorageReady()) {
            return ListenableWorker.Result.success()
        }

        val outcome = if (mode == SyncWorker.MODE_PHOTOS_ONLY) {
            runPhotoSyncOnly()
        } else {
            runFullCycle()
        }

        return when (outcome) {
            is SyncCycleOutcome.Completed,
            is SyncCycleOutcome.Skipped,
            is SyncCycleOutcome.Paused -> ListenableWorker.Result.success()

            is SyncCycleOutcome.Failed -> {
                if (outcome.errorKind == SyncStorageErrorKind.TRANSIENT || outcome.errorKind == null) {
                    ListenableWorker.Result.retry()
                } else {
                    ListenableWorker.Result.success()
                }
            }
        }
    }
}

/**
 * Opportunistic WorkManager background sync worker (specs/device-sync.md Section 7.6).
 *
 * Checks [KeyguardManager.isDeviceLocked] first and returns [Result.success] silently while locked.
 * Never calls `setForeground()`.
 */
class SyncWorker(appContext: Context, params: WorkerParameters) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val keyguard = applicationContext.getSystemService(KeyguardManager::class.java)
        val entryPoint = applicationContext as? SyncEntryPoint ?: return Result.success()
        val mode = inputData.getString(KEY_SYNC_MODE) ?: MODE_FULL

        return SyncWorkerRunner.execute(
            mode = mode,
            isDeviceLocked = { keyguard?.isDeviceLocked == true },
            ensureStorageReady = {
                if (entryPoint.encryptedStorage.status.value != StorageStatus.Ready) {
                    entryPoint.encryptedStorage.checkIfNeeded()
                }
                entryPoint.encryptedStorage.status.value == StorageStatus.Ready
            },
            isSyncEnabled = { entryPoint.syncPreferencesStore.getPreferences().enabled },
            runFullCycle = { entryPoint.syncEngine.runSyncCycle() },
            runPhotoSyncOnly = { entryPoint.syncEngine.runPhotoSyncOnly() }
        )
    }

    companion object {
        const val KEY_SYNC_MODE = "sync_mode"
        const val MODE_FULL = "FULL"
        const val MODE_PHOTOS_ONLY = "PHOTOS_ONLY"
    }
}
