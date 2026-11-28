package fyi.morsel.ui.editor

import fyi.morsel.data.sync.SinglePhotoDownloadResult
import fyi.morsel.ui.common.PendingPhotoUiStatus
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
        val targetItem = currentState().items.getOrNull(itemIndex) ?: return
        val localId = targetItem.localId
        updatePendingPhotoStatus(localId, photoUuid, PendingPhotoUiStatus.DOWNLOADING)

        scope.launch {
            when (val result = downloader(photoUuid)) {
                is SinglePhotoDownloadResult.Downloaded -> {
                    attachDownloadedPendingPhoto(localId, photoUuid, result.fileName)
                }

                is SinglePhotoDownloadResult.AlreadyPresent -> {
                    attachDownloadedPendingPhoto(localId, photoUuid, result.fileName)
                }

                SinglePhotoDownloadResult.Unavailable -> {
                    updatePendingPhotoStatus(localId, photoUuid, PendingPhotoUiStatus.UNAVAILABLE)
                }

                SinglePhotoDownloadResult.NotFoundLocally -> {
                    removePendingPhotoFromUi(localId, photoUuid)
                }

                is SinglePhotoDownloadResult.TransientError,
                is SinglePhotoDownloadResult.IntegrityError -> {
                    updatePendingPhotoStatus(localId, photoUuid, PendingPhotoUiStatus.PENDING)
                }
            }
        }
    }

    fun onRemovePendingPhoto(itemIndex: Int, photoUuid: String) {
        val targetItem = currentState().items.getOrNull(itemIndex) ?: return
        removePendingPhotoFromUi(targetItem.localId, photoUuid)
        scope.launch {
            deletePendingPhoto(photoUuid)
        }
    }

    private fun updatePendingPhotoStatus(localId: Int, photoUuid: String, status: PendingPhotoUiStatus) {
        updateState { state ->
            state.copy(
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
