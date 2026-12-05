package fyi.morsel.ui.recovery

import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class StorageRecoveryViewModelTest {

    @Test
    fun retry_marksBusyWhileInFlightAndIgnoresOverlappingActions() = runTest {
        val gate = CompletableDeferred<Unit>()
        var checks = 0
        var resets = 0
        val viewModel = StorageRecoveryViewModel(
            checkStorage = {
                checks += 1
                gate.await()
            },
            resetStorage = { resets += 1 },
            isStorageReady = { true },
            actionScope = this
        )

        viewModel.retry()
        assertTrue(viewModel.uiState.value.isBusy)

        // Overlapping actions while busy are ignored.
        viewModel.retry()
        viewModel.reset()
        viewModel.resetAndRestoreFromSync()

        testScheduler.runCurrent()
        assertEquals(1, checks)
        assertEquals(0, resets)
        assertTrue(viewModel.uiState.value.isBusy)

        gate.complete(Unit)
        advanceUntilIdle()

        assertFalse(viewModel.uiState.value.isBusy)
        assertEquals(0, viewModel.uiState.value.openSyncRestoreTrigger)
    }

    @Test
    fun resetAndRestoreFromSync_triggersRestoreOnlyWhenStorageBecomesReady() = runTest {
        var ready = false
        val viewModel = StorageRecoveryViewModel(
            checkStorage = {},
            resetStorage = { ready = true },
            isStorageReady = { ready },
            actionScope = this
        )

        viewModel.resetAndRestoreFromSync()
        advanceUntilIdle()

        assertFalse(viewModel.uiState.value.isBusy)
        assertEquals(1, viewModel.uiState.value.openSyncRestoreTrigger)

        viewModel.consumeOpenSyncRestoreTrigger()
        assertEquals(0, viewModel.uiState.value.openSyncRestoreTrigger)
    }

    @Test
    fun resetAndRestoreFromSync_doesNotTriggerRestoreWhenResetLeavesStorageFailed() = runTest {
        val viewModel = StorageRecoveryViewModel(
            checkStorage = {},
            resetStorage = {},
            isStorageReady = { false },
            actionScope = this
        )

        viewModel.resetAndRestoreFromSync()
        advanceUntilIdle()

        assertFalse(viewModel.uiState.value.isBusy)
        assertEquals(0, viewModel.uiState.value.openSyncRestoreTrigger)
    }

    @Test
    fun unexpectedFailure_clearsBusyWithoutTriggeringSyncRestore() = runTest(StandardTestDispatcher()) {
        val viewModel = StorageRecoveryViewModel(
            checkStorage = { throw IOException("disk full") },
            resetStorage = { throw IOException("wipe failed") },
            isStorageReady = { true },
            actionScope = this
        )

        viewModel.retry()
        advanceUntilIdle()
        assertFalse(viewModel.uiState.value.isBusy)

        viewModel.resetAndRestoreFromSync()
        advanceUntilIdle()
        assertFalse(viewModel.uiState.value.isBusy)
        assertEquals(0, viewModel.uiState.value.openSyncRestoreTrigger)
    }
}
