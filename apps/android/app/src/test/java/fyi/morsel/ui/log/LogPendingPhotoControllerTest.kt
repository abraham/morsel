package fyi.morsel.ui.log

import fyi.morsel.data.EntryRepository
import fyi.morsel.data.FakeEntryDao
import fyi.morsel.data.MutableClock
import fyi.morsel.data.RecordingTransactionRunner
import fyi.morsel.data.sync.SinglePhotoDownloadResult
import fyi.morsel.ui.MainDispatcherRule
import fyi.morsel.ui.common.PendingPhotoUiStatus
import java.io.IOException
import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class LogPendingPhotoControllerTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    @Test
    fun download_preventsDuplicateInFlightCallsAndHandlesAllResultBranches() = runTest {
        val gate = CompletableDeferred<SinglePhotoDownloadResult>()
        val callCounts = mutableMapOf<String, Int>()
        val responses = mapOf(
            "u-already" to SinglePhotoDownloadResult.AlreadyPresent("already.enc"),
            "u-missing" to SinglePhotoDownloadResult.NotFoundLocally,
            "u-unavailable" to SinglePhotoDownloadResult.Unavailable,
            "u-transient" to SinglePhotoDownloadResult.TransientError("timeout"),
            "u-integrity" to SinglePhotoDownloadResult.IntegrityError("bad hash")
        )
        val controller = LogPendingPhotoController(
            scope = this,
            downloadPhotoNow = { uuid ->
                callCounts[uuid] = (callCounts[uuid] ?: 0) + 1
                if (uuid == "u-downloaded") gate.await() else responses.getValue(uuid)
            }
        )

        controller.download("u-downloaded")
        assertEquals(PendingPhotoUiStatus.DOWNLOADING, controller.state.value.states["u-downloaded"])

        // Duplicate tap while downloading is ignored.
        controller.download("u-downloaded")
        testScheduler.runCurrent()
        assertEquals(1, callCounts["u-downloaded"])

        gate.complete(SinglePhotoDownloadResult.Downloaded("done.enc"))
        controller.download("u-already")
        controller.download("u-missing")
        controller.download("u-unavailable")
        advanceUntilIdle()

        assertEquals(mapOf("u-unavailable" to PendingPhotoUiStatus.UNAVAILABLE), controller.state.value.states)
        assertNull(controller.state.value.error)

        controller.download("u-transient")
        advanceUntilIdle()
        val transientError = controller.state.value.error
        assertNotNull(transientError)
        assertEquals("u-transient", transientError?.photoUuid)
        assertNull(controller.state.value.states["u-transient"])

        // Stale eventId does not clear a newer error.
        controller.download("u-integrity")
        advanceUntilIdle()
        val integrityError = controller.state.value.error
        assertNotNull(integrityError)
        assertEquals("u-integrity", integrityError?.photoUuid)
        assertTrue(integrityError!!.eventId > transientError!!.eventId)

        controller.dismissError(transientError.eventId)
        assertEquals(integrityError, controller.state.value.error)

        controller.dismissError(integrityError.eventId)
        assertNull(controller.state.value.error)
    }

    @Test
    fun download_unexpectedExceptionClearsDownloadingAndSurfacesError() = runTest {
        val controller = LogPendingPhotoController(
            scope = this,
            downloadPhotoNow = { throw IOException("network reset") }
        )

        controller.download("u-crash")
        advanceUntilIdle()

        assertTrue(controller.state.value.states.isEmpty())
        assertEquals("u-crash", controller.state.value.error?.photoUuid)
    }

    @Test
    fun logViewModel_exposesPendingPhotoStateAndErrorInUiState() = runTest {
        val zone = ZoneId.of("America/Chicago")
        val clock = MutableClock(Instant.parse("2026-11-21T20:00:00Z"), zone)
        val repository = EntryRepository(FakeEntryDao(), RecordingTransactionRunner(), clock)
        val gate = CompletableDeferred<SinglePhotoDownloadResult>()
        val viewModel = LogViewModel(
            entryRepository = repository,
            clock = clock,
            zoneId = zone,
            locale = Locale.US,
            computationDispatcher = mainDispatcherRule.dispatcher,
            downloadPendingPhotoNow = { gate.await() }
        )
        val collector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            viewModel.uiState.collect {}
        }

        viewModel.downloadPendingPhoto("u-1")
        assertEquals(PendingPhotoUiStatus.DOWNLOADING, viewModel.uiState.value.pendingPhotoStates["u-1"])

        gate.complete(SinglePhotoDownloadResult.TransientError("offline"))
        advanceUntilIdle()

        assertTrue(viewModel.uiState.value.pendingPhotoStates.isEmpty())
        val error = viewModel.uiState.value.pendingPhotoDownloadError
        assertNotNull(error)
        assertEquals("u-1", error?.photoUuid)

        viewModel.dismissPendingPhotoError(error!!.eventId)
        assertNull(viewModel.uiState.value.pendingPhotoDownloadError)

        collector.cancel()
    }
}
