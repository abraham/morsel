package fyi.morsel.ui.common

/**
 * UI display state for a synced `ITEM_PHOTO` whose JPEG blob has not yet been downloaded locally
 * (specs/device-sync.md Sections 5.5 step 6, 7.5 step 5, and 7.7 step 3).
 */
enum class PendingPhotoUiStatus {
    PENDING,
    DOWNLOADING,
    UNAVAILABLE
}

data class EditorPendingPhoto(
    val uuid: String,
    val blobId: String?,
    val status: PendingPhotoUiStatus = PendingPhotoUiStatus.PENDING
)
