package fyi.morsel.ui.editor

import fyi.morsel.data.sync.SinglePhotoDownloadResult
import fyi.morsel.ui.common.EditorPendingPhoto
import fyi.morsel.ui.common.PendingPhotoUiStatus
import java.time.Instant
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class EditorPendingPhotoControllerTest {
    private val now = Instant.parse("2026-11-22T12:00:00Z")

    @Test
    fun onDownloadPendingPhoto_handlesEveryResultBranchCleanly() = runTest {
        val state = MutableStateFlow(
            EditorUiState(
                isEditMode = true,
                isLoading = false,
                consumedAt = now,
                items = listOf(
                    EditorItemUiState(
                        localId = 1,
                        description = "Ramen",
                        pendingPhotos = listOf(
                            EditorPendingPhoto(uuid = "u-download", blobId = "b1"),
                            EditorPendingPhoto(uuid = "u-unavailable", blobId = "b2"),
                            EditorPendingPhoto(uuid = "u-missing", blobId = "b3"),
                            EditorPendingPhoto(uuid = "u-transient", blobId = "b4")
                        )
                    )
                )
            )
        )
        val responses = mapOf(
            "u-download" to SinglePhotoDownloadResult.Downloaded("downloaded.enc"),
            "u-unavailable" to SinglePhotoDownloadResult.Unavailable,
            "u-missing" to SinglePhotoDownloadResult.NotFoundLocally,
            "u-transient" to SinglePhotoDownloadResult.TransientError("timeout")
        )
        val deletedUuids = mutableListOf<String>()
        val controller = EditorPendingPhotoController(
            scope = this,
            downloadPhotoNow = { uuid -> responses.getValue(uuid) },
            deletePendingPhoto = { deletedUuids += it },
            canAnalyzePhotos = { it.isNotEmpty() },
            currentState = { state.value },
            updateState = { transform -> state.update(transform) }
        )

        controller.onDownloadPendingPhoto(0, "u-download")
        controller.onDownloadPendingPhoto(0, "u-unavailable")
        controller.onDownloadPendingPhoto(0, "u-missing")
        controller.onDownloadPendingPhoto(0, "u-transient")
        advanceUntilIdle()

        val item = state.value.items.single()
        assertEquals(listOf("downloaded.enc"), item.photoFileNames)
        assertTrue(item.canAnalyzePhotos)
        assertEquals(
            mapOf(
                "u-unavailable" to PendingPhotoUiStatus.UNAVAILABLE,
                "u-transient" to PendingPhotoUiStatus.PENDING
            ),
            item.pendingPhotos.associate { it.uuid to it.status }
        )

        controller.onRemovePendingPhoto(0, "u-unavailable")
        advanceUntilIdle()
        assertEquals(listOf("u-unavailable"), deletedUuids)
        assertEquals(listOf("u-transient"), state.value.items.single().pendingPhotos.map { it.uuid })
        assertTrue(state.value.photoImportError)
    }

    @Test
    fun onDownloadPendingPhoto_deduplicatesInFlightAndRecoversFromException() = runTest {
        val state = MutableStateFlow(
            EditorUiState(
                isEditMode = true,
                isLoading = false,
                consumedAt = now,
                items = listOf(
                    EditorItemUiState(
                        localId = 1,
                        description = "Ramen",
                        pendingPhotos = listOf(EditorPendingPhoto(uuid = "u-boom", blobId = "b1"))
                    )
                )
            )
        )
        var calls = 0
        val controller = EditorPendingPhotoController(
            scope = this,
            downloadPhotoNow = {
                calls += 1
                throw java.io.IOException("network down")
            },
            deletePendingPhoto = {},
            canAnalyzePhotos = { it.isNotEmpty() },
            currentState = { state.value },
            updateState = { transform -> state.update(transform) }
        )

        controller.onDownloadPendingPhoto(0, "u-boom")
        controller.onDownloadPendingPhoto(0, "u-boom")
        advanceUntilIdle()

        assertEquals(1, calls)
        assertEquals(PendingPhotoUiStatus.PENDING, state.value.items.single().pendingPhotos.single().status)
        assertTrue(state.value.photoImportError)
    }
}
