package fyi.morsel.data.ai

import android.app.DownloadManager
import android.content.Context
import androidx.core.net.toUri
import fyi.morsel.R

enum class SystemDownloadStatus {
    PENDING,
    RUNNING,
    PAUSED_WAITING_FOR_WIFI,
    PAUSED_OTHER,
    SUCCESSFUL,
    FAILED_INSUFFICIENT_SPACE,
    FAILED_NETWORK,
    FAILED_OTHER,
    NOT_FOUND
}

data class SystemDownloadProgress(
    val downloadId: Long,
    val status: SystemDownloadStatus,
    val downloadedBytes: Long,
    val totalBytes: Long
)

interface ModelDownloadClient {
    fun enqueue(artifact: GemmaModelArtifact, destinationRelativePath: String, allowMetered: Boolean): Long
    fun query(downloadId: Long): SystemDownloadProgress
    fun remove(downloadId: Long)
}

/**
 * Delegates large Gemma model downloads to Android's system [DownloadManager], writing to
 * app-private external storage (`getExternalFilesDir(null)`), surviving process death/Doze,
 * and honoring metered-network preferences natively.
 */
class AndroidDownloadManagerClient(context: Context) : ModelDownloadClient {
    private val appContext = context.applicationContext
    private val downloadManager: DownloadManager
        get() = checkNotNull(appContext.getSystemService(DownloadManager::class.java)) {
            "DownloadManager system service unavailable"
        }

    override fun enqueue(artifact: GemmaModelArtifact, destinationRelativePath: String, allowMetered: Boolean): Long {
        require(artifact.downloadUrl.startsWith("https://")) {
            "Model downloads must use HTTPS"
        }
        val request = DownloadManager.Request(artifact.downloadUrl.toUri())
            .setTitle(artifact.displayName)
            .setDescription(appContext.getString(R.string.ai_download_notification_description))
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE)
            .setAllowedOverMetered(allowMetered)
            .setAllowedOverRoaming(false)
            .setDestinationInExternalFilesDir(appContext, null, destinationRelativePath)
        return downloadManager.enqueue(request)
    }

    override fun query(downloadId: Long): SystemDownloadProgress {
        val query = DownloadManager.Query().setFilterById(downloadId)
        downloadManager.query(query)?.use { cursor ->
            if (!cursor.moveToFirst()) {
                return SystemDownloadProgress(
                    downloadId = downloadId,
                    status = SystemDownloadStatus.NOT_FOUND,
                    downloadedBytes = 0L,
                    totalBytes = 0L
                )
            }
            val statusIndex = cursor.getColumnIndex(DownloadManager.COLUMN_STATUS)
            val reasonIndex = cursor.getColumnIndex(DownloadManager.COLUMN_REASON)
            val downloadedIndex = cursor.getColumnIndex(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR)
            val totalIndex = cursor.getColumnIndex(DownloadManager.COLUMN_TOTAL_SIZE_BYTES)

            val rawStatus = if (statusIndex >= 0) cursor.getInt(statusIndex) else -1
            val rawReason = if (reasonIndex >= 0) cursor.getInt(reasonIndex) else 0
            val downloaded = if (downloadedIndex >= 0) cursor.getLong(downloadedIndex).coerceAtLeast(0L) else 0L
            val total = if (totalIndex >= 0) cursor.getLong(totalIndex).coerceAtLeast(0L) else 0L

            return SystemDownloadProgress(
                downloadId = downloadId,
                status = mapStatus(rawStatus, rawReason),
                downloadedBytes = downloaded,
                totalBytes = total
            )
        }
        return SystemDownloadProgress(
            downloadId = downloadId,
            status = SystemDownloadStatus.NOT_FOUND,
            downloadedBytes = 0L,
            totalBytes = 0L
        )
    }

    override fun remove(downloadId: Long) {
        downloadManager.remove(downloadId)
    }

    internal companion object {
        fun mapStatus(rawStatus: Int, rawReason: Int): SystemDownloadStatus = when (rawStatus) {
            DownloadManager.STATUS_PENDING -> SystemDownloadStatus.PENDING

            DownloadManager.STATUS_RUNNING -> SystemDownloadStatus.RUNNING

            DownloadManager.STATUS_PAUSED -> when (rawReason) {
                DownloadManager.PAUSED_QUEUED_FOR_WIFI,
                DownloadManager.PAUSED_WAITING_FOR_NETWORK -> SystemDownloadStatus.PAUSED_WAITING_FOR_WIFI

                else -> SystemDownloadStatus.PAUSED_OTHER
            }

            DownloadManager.STATUS_SUCCESSFUL -> SystemDownloadStatus.SUCCESSFUL

            DownloadManager.STATUS_FAILED -> when (rawReason) {
                DownloadManager.ERROR_INSUFFICIENT_SPACE -> SystemDownloadStatus.FAILED_INSUFFICIENT_SPACE

                DownloadManager.ERROR_HTTP_DATA_ERROR,
                DownloadManager.ERROR_CANNOT_RESUME,
                DownloadManager.ERROR_TOO_MANY_REDIRECTS,
                DownloadManager.ERROR_UNHANDLED_HTTP_CODE -> SystemDownloadStatus.FAILED_NETWORK

                else -> SystemDownloadStatus.FAILED_OTHER
            }

            else -> SystemDownloadStatus.NOT_FOUND
        }
    }
}
