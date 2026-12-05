package fyi.morsel.ui.editor

import fyi.morsel.data.sync.SinglePhotoDownloadResult
import fyi.morsel.ui.common.PendingPhotoUiStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * Manages on-demand downloads and removals for synced pending photos inside [EditorViewModel].
 */
internal class EditorPendingPhotoController(
    private val scope: CoroutineScope,
    private val downloadPhotoNow: (suspend (String) -> SinglePhotoDownloadResult)?,
    private val deletePendingPhoto: suspend (String) -> Unit,
    private val canAnalyzePhotos: (List<String>) -> Boolean,
    private val currentState: () -> EditorUiState,
    private val updateState: ((EditorUiState) -> EditorUiState) -> Unit
) {
    fun onDownloadPendingPhoto(itemIndex: Int, photoUuid: String) {
        val downloader = downloadPhotoNow ?: return
        var targetLocalId: Int? = null
        updateState { state ->
            val targetItem = state.items.getOrNull(itemIndex) ?: return@updateState state
            val pending = targetItem.pendingPhotos.firstOrNull { it.uuid == photoUuid } ?: return@updateState state
            if (pending.status == PendingPhotoUiStatus.DOWNLOADING) return@updateState state
            targetLocalId = targetItem.localId
            state.copy(
                photoImportError = false,
                items = state.items.map { item ->
                    if (item.localId != targetItem.localId) {
                        item
                    } else {
                        item.copy(
                            pendingPhotos = item.pendingPhotos.map { p ->
                                if (p.uuid == photoUuid) p.copy(status = PendingPhotoUiStatus.DOWNLOADING) else p
                            }
                        )
                    }
                }
            )
        }
        val localId = targetLocalId ?: return

        scope.launch {
            var completed = false
            try {
                val result = downloader(photoUuid)
                completed = true
                applyDownloadResult(localId, photoUuid, result)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                completed = true
                updatePendingPhotoStatus(localId, photoUuid, PendingPhotoUiStatus.PENDING, showError = true)
            } finally {
                if (!completed) {
                    updatePendingPhotoStatus(localId, photoUuid, PendingPhotoUiStatus.PENDING, showError = false)
                }
            }
        }
    }

    fun onRemovePendingPhoto(itemIndex: Int, photoUuid: String) {
        val targetItem = currentState().items.getOrNull(itemIndex) ?: return
        removePendingPhotoFromUi(targetItem.localId, photoUuid)
        scope.launch {
            try {
                deletePendingPhoto(photoUuid)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Best-effort cleanup of pending photo metadata.
            }
        }
    }

    private fun applyDownloadResult(localId: Int, photoUuid: String, result: SinglePhotoDownloadResult) {
        when (result) {
            is SinglePhotoDownloadResult.Downloaded -> {
                attachDownloadedPendingPhoto(localId, photoUuid, result.fileName)
            }

            is SinglePhotoDownloadResult.AlreadyPresent -> {
                attachDownloadedPendingPhoto(localId, photoUuid, result.fileName)
            }

            SinglePhotoDownloadResult.Unavailable -> {
                updatePendingPhotoStatus(localId, photoUuid, PendingPhotoUiStatus.UNAVAILABLE, showError = false)
            }

            SinglePhotoDownloadResult.NotFoundLocally -> {
                removePendingPhotoFromUi(localId, photoUuid)
            }

            is SinglePhotoDownloadResult.TransientError,
            is SinglePhotoDownloadResult.IntegrityError -> {
                updatePendingPhotoStatus(localId, photoUuid, PendingPhotoUiStatus.PENDING, showError = true)
            }
        }
    }

    private fun updatePendingPhotoStatus(
        localId: Int,
        photoUuid: String,
        status: PendingPhotoUiStatus,
        showError: Boolean
    ) {
        updateState { state ->
            state.copy(
                photoImportError = if (showError) true else state.photoImportError,
                items = state.items.map { item ->
                    if (item.localId != localId) {
                        item
                    } else {
                        item.copy(
                            pendingPhotos = item.pendingPhotos.map { p ->
                                if (p.uuid == photoUuid) p.copy(status = status) else p
                            }
                        )
                    }
                }
            )
        }
    }

    private fun attachDownloadedPendingPhoto(localId: Int, photoUuid: String, fileName: String) {
        updateState { state ->
            state.copy(
                items = state.items.map { item ->
                    if (item.localId != localId) {
                        item
                    } else {
                        val updatedFiles = if (fileName in item.photoFileNames) {
                            item.photoFileNames
                        } else {
                            item.photoFileNames + fileName
                        }
                        item.copy(
                            photoFileNames = updatedFiles,
                            pendingPhotos = item.pendingPhotos.filterNot { it.uuid == photoUuid },
                            canAnalyzePhotos = canAnalyzePhotos(updatedFiles)
                        )
                    }
                }
            )
        }
    }

    private fun removePendingPhotoFromUi(localId: Int, photoUuid: String) {
        updateState { state ->
            state.copy(
                items = state.items.map { item ->
                    if (item.localId != localId) {
                        item
                    } else {
                        item.copy(pendingPhotos = item.pendingPhotos.filterNot { it.uuid == photoUuid })
                    }
                }
            )
        }
    }
}
