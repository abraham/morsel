package fyi.morsel

import android.util.Log
import fyi.morsel.data.StorageStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first

/**
 * Coordinates process startup: ensures reminder channels/schedules, opens encrypted storage, and
 * performs post-unlock draft/photo cleanup once [storageStatus] reaches [StorageStatus.Ready].
 */
internal class AppStartupCoordinator(
    private val ensureNotificationChannel: () -> Unit,
    private val hasEnabledReminders: suspend () -> Boolean,
    private val rescheduleReminders: suspend () -> Unit,
    private val checkStorage: suspend () -> Unit,
    private val storageStatus: Flow<StorageStatus>,
    private val resolveOnboardingGate: suspend () -> Unit = {},
    private val sweepAbandonedDrafts: suspend () -> Unit,
    private val getReferencedPhotoFileNames: suspend () -> Set<String>,
    private val sweepOrphanPhotos: suspend (Set<String>) -> Unit,
    private val pruneSignalEvents: suspend () -> Unit = {},
    private val sweepExpiredShoppingList: suspend () -> Unit = {},
    private val warmUpAutocomplete: suspend () -> Unit = {},
    private val initializeSyncSchedule: suspend () -> Unit = {},
    private val logWarning: (String, Throwable) -> Unit = { message, e -> Log.w(TAG, message, e) }
) {
    suspend fun run() {
        try {
            ensureNotificationChannel()
            if (hasEnabledReminders()) {
                rescheduleReminders()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logWarning("Meal reminder initialization failed", e)
        }

        checkStorage()

        // Cleanup only runs once encrypted storage has opened (possibly after a user-confirmed reset).
        storageStatus.first { it == StorageStatus.Ready }

        try {
            resolveOnboardingGate()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logWarning("Onboarding gate check failed", e)
        }

        try {
            sweepAbandonedDrafts()
            val referenced = getReferencedPhotoFileNames()
            sweepOrphanPhotos(referenced)
            pruneSignalEvents()
            sweepExpiredShoppingList()
            warmUpAutocomplete()
            initializeSyncSchedule()
            if (hasEnabledReminders()) {
                rescheduleReminders()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Best-effort cleanup; orphans are retried on the next launch.
            logWarning("Orphan cleanup failed", e)
        }
    }

    private companion object {
        const val TAG = "AppStartupCoordinator"
    }
}
