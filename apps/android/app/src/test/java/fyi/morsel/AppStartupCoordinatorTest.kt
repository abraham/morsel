package fyi.morsel

import fyi.morsel.data.StorageStatus
import java.io.IOException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class AppStartupCoordinatorTest {
    @Test
    fun waitsUntilStorageReadyBeforeRunningCleanupAndReschedulesWhenRemindersEnabled() = runTest {
        val status = MutableStateFlow<StorageStatus>(StorageStatus.Checking)
        val events = mutableListOf<String>()
        val coordinator = AppStartupCoordinator(
            ensureNotificationChannel = { events += "channel" },
            hasEnabledReminders = { true },
            rescheduleReminders = { events += "reschedule" },
            checkStorage = {
                events += "checkStorage"
                status.value = StorageStatus.Failed(unrecoverable = true)
            },
            storageStatus = status,
            resolveOnboardingGate = { events += "resolveOnboarding" },
            sweepAbandonedDrafts = { events += "sweepDrafts" },
            getReferencedPhotoFileNames = {
                events += "referencedPhotos"
                setOf("a.enc")
            },
            sweepOrphanPhotos = { referenced -> events += "sweepOrphans:${referenced.joinToString(",")}" },
            pruneSignalEvents = { events += "pruneSignals" },
            sweepExpiredShoppingList = { events += "sweepShoppingList" },
            logWarning = { _, _ -> }
        )

        val job = launch { coordinator.run() }
        advanceUntilIdle()

        // Must not touch drafts or photos while storage is still Failed.
        assertEquals(listOf("channel", "reschedule", "checkStorage"), events)
        assertTrue(job.isActive)

        // Once user resets/recovers storage and it becomes Ready, cleanup runs.
        status.value = StorageStatus.Ready
        advanceUntilIdle()

        assertEquals(
            listOf(
                "channel",
                "reschedule",
                "checkStorage",
                "resolveOnboarding",
                "sweepDrafts",
                "referencedPhotos",
                "sweepOrphans:a.enc",
                "pruneSignals",
                "sweepShoppingList",
                "reschedule"
            ),
            events
        )
    }

    @Test
    fun reminderInitFailureDoesNotBlockStorageCheckOrCleanup() = runTest {
        val status = MutableStateFlow<StorageStatus>(StorageStatus.Checking)
        val events = mutableListOf<String>()
        val coordinator = AppStartupCoordinator(
            ensureNotificationChannel = { throw IOException("channel error") },
            hasEnabledReminders = { false },
            rescheduleReminders = { events += "reschedule" },
            checkStorage = {
                events += "checkStorage"
                status.value = StorageStatus.Ready
            },
            storageStatus = status,
            sweepAbandonedDrafts = { events += "sweepDrafts" },
            getReferencedPhotoFileNames = { emptySet() },
            sweepOrphanPhotos = { events += "sweepOrphans" },
            logWarning = { _, _ -> events += "warn" }
        )

        coordinator.run()

        assertEquals(listOf("warn", "checkStorage", "sweepDrafts", "sweepOrphans"), events)
    }
}
