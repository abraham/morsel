package fyi.morsel.data.ai

import android.content.Context
import android.net.ConnectivityManager
import android.os.StatFs
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

enum class ModelDownloadError {
    METERED_NETWORK_BLOCKED,
    INSUFFICIENT_STORAGE,
    NETWORK_ERROR,
    VERIFICATION_FAILED,
    IO_ERROR
}

sealed interface ModelDownloadState {
    data object Idle : ModelDownloadState

    data class Downloading(
        val artifactId: String,
        val downloadedBytes: Long,
        val totalBytes: Long,
        val waitingForWifi: Boolean = false
    ) : ModelDownloadState {
        val progress: Float
            get() = if (totalBytes > 0L) {
                (downloadedBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
            } else {
                0f
            }
    }

    data class Verifying(val artifactId: String) : ModelDownloadState

    data class Ready(val artifactId: String, val modelFile: File) : ModelDownloadState

    data class Failed(val artifactId: String, val error: ModelDownloadError) : ModelDownloadState
}

/**
 * Manages Gemma `.litertlm` model downloads via Android's [android.app.DownloadManager] into
 * app-private external storage (`getExternalFilesDir(null)/ai_models`), with free-space preflight,
 * process-death resumption via persisted download IDs, constant-time SHA-256 verification, atomic
 * commit, and cleanup.
 */
class GemmaModelDownloader(
    private val modelsDirectory: Lazy<File>,
    private val cacheDirectory: Lazy<File>,
    private val preferencesStore: AiPreferencesStore,
    private val downloadClient: ModelDownloadClient,
    private val isMeteredNetwork: () -> Boolean = { false },
    private val availableSpaceBytes: (File) -> Long = { dir ->
        dir.mkdirs()
        StatFs(dir.path).availableBytes
    },
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val pollIntervalMs: Long = DEFAULT_POLL_INTERVAL_MS
) {
    private val mutex = Mutex()
    private val _state = MutableStateFlow<ModelDownloadState>(ModelDownloadState.Idle)
    val state: StateFlow<ModelDownloadState> = _state.asStateFlow()

    fun modelFileFor(artifact: GemmaModelArtifact): File = File(modelsDirectory.value, artifact.fileName)

    fun partFileFor(artifact: GemmaModelArtifact): File = File(modelsDirectory.value, "${artifact.fileName}.part")

    fun relativePartPathFor(artifact: GemmaModelArtifact): String = "$MODELS_DIR_NAME/${artifact.fileName}.part"

    /** Checks off the main thread whether the target storage volume has enough free space for [artifact]. */
    suspend fun hasSufficientFreeSpace(artifact: GemmaModelArtifact): Boolean = withContext(ioDispatcher) {
        val modelsDir = modelsDirectory.value
        if (!modelsDir.exists()) {
            modelsDir.mkdirs()
        }
        val requiredBytes = artifact.expectedSizeBytes + FREE_SPACE_HEADROOM_BYTES
        availableSpaceBytes(modelsDir) >= requiredBytes
    }

    /**
     * Checks installed state or re-attaches to an in-flight / completed [android.app.DownloadManager]
     * download that survived process death.
     */
    suspend fun refreshInstalledState(artifact: GemmaModelArtifact): ModelDownloadState = mutex.withLock {
        withContext(ioDispatcher) {
            val prefs = preferencesStore.getPreferences()
            val finalFile = modelFileFor(artifact)
            if (prefs.installedArtifactId == artifact.id &&
                finalFile.isFile &&
                finalFile.length() == artifact.expectedSizeBytes
            ) {
                val ready = ModelDownloadState.Ready(artifact.id, finalFile)
                _state.value = ready
                return@withContext ready
            }

            val pendingId = prefs.pendingDownloadId
            if (pendingId != null && prefs.pendingArtifactId == artifact.id) {
                val progress = downloadClient.query(pendingId)
                when (progress.status) {
                    SystemDownloadStatus.SUCCESSFUL -> {
                        preferencesStore.setPendingDownload(null, null)
                        return@withContext verifyAndCommit(artifact, partFileFor(artifact), finalFile)
                    }

                    SystemDownloadStatus.PENDING,
                    SystemDownloadStatus.RUNNING,
                    SystemDownloadStatus.PAUSED_WAITING_FOR_WIFI,
                    SystemDownloadStatus.PAUSED_OTHER -> {
                        val downloading = toDownloadingState(artifact, progress)
                        _state.value = downloading
                        return@withContext downloading
                    }

                    SystemDownloadStatus.FAILED_INSUFFICIENT_SPACE,
                    SystemDownloadStatus.FAILED_NETWORK,
                    SystemDownloadStatus.FAILED_OTHER,
                    SystemDownloadStatus.NOT_FOUND -> {
                        downloadClient.remove(pendingId)
                        preferencesStore.setPendingDownload(null, null)
                        partFileFor(artifact).delete()
                    }
                }
            }

            _state.value = ModelDownloadState.Idle
            ModelDownloadState.Idle
        }
    }

    /**
     * Enqueues (or resumes tracking an already-enqueued) [android.app.DownloadManager] download
     * and suspends while emitting progress until verification completes or the download fails.
     */
    suspend fun download(artifact: GemmaModelArtifact, allowMetered: Boolean = false): ModelDownloadState =
        mutex.withLock {
            withContext(ioDispatcher) {
                val prefs = preferencesStore.getPreferences()
                val finalFile = modelFileFor(artifact)
                if (prefs.installedArtifactId == artifact.id &&
                    finalFile.isFile &&
                    finalFile.length() == artifact.expectedSizeBytes
                ) {
                    val ready = ModelDownloadState.Ready(artifact.id, finalFile)
                    _state.value = ready
                    return@withContext ready
                }

                val partFile = partFileFor(artifact)
                val existingPendingId = prefs.pendingDownloadId?.takeIf { prefs.pendingArtifactId == artifact.id }
                val downloadId = if (
                    existingPendingId != null &&
                    isActiveStatus(downloadClient.query(existingPendingId).status)
                ) {
                    existingPendingId
                } else {
                    if (existingPendingId != null) {
                        downloadClient.remove(existingPendingId)
                        preferencesStore.setPendingDownload(null, null)
                    }
                    if (!allowMetered && prefs.wifiOnlyDownload && isMeteredNetwork()) {
                        return@withContext fail(artifact.id, ModelDownloadError.METERED_NETWORK_BLOCKED)
                    }

                    val modelsDir = modelsDirectory.value
                    if (!modelsDir.exists() && !modelsDir.mkdirs()) {
                        return@withContext fail(artifact.id, ModelDownloadError.IO_ERROR)
                    }

                    // Remove stale partial file before enqueue so DownloadManager does not auto-suffix "-1".
                    if (partFile.exists()) {
                        partFile.delete()
                    }

                    val requiredBytes = artifact.expectedSizeBytes + FREE_SPACE_HEADROOM_BYTES
                    if (availableSpaceBytes(modelsDir) < requiredBytes) {
                        return@withContext fail(artifact.id, ModelDownloadError.INSUFFICIENT_STORAGE)
                    }

                    val allowMeteredRequest = allowMetered || !prefs.wifiOnlyDownload
                    val enqueuedId = try {
                        downloadClient.enqueue(
                            artifact = artifact,
                            destinationRelativePath = relativePartPathFor(artifact),
                            allowMetered = allowMeteredRequest
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        return@withContext fail(artifact.id, ModelDownloadError.IO_ERROR)
                    }
                    preferencesStore.setPendingDownload(enqueuedId, artifact.id)
                    enqueuedId
                }

                pollUntilTerminal(artifact, downloadId, partFile, finalFile)
            }
        }

    /** Explicitly cancels any in-flight [android.app.DownloadManager] download for [artifact] and deletes its partial file. */
    suspend fun cancelDownload(artifact: GemmaModelArtifact) = withContext(ioDispatcher) {
        val prefs = preferencesStore.getPreferences()
        val pendingId = prefs.pendingDownloadId
        if (pendingId != null && (prefs.pendingArtifactId == null || prefs.pendingArtifactId == artifact.id)) {
            downloadClient.remove(pendingId)
            preferencesStore.setPendingDownload(null, null)
        }
        partFileFor(artifact).delete()
        _state.value = ModelDownloadState.Idle
    }

    suspend fun deleteModel(artifact: GemmaModelArtifact) = mutex.withLock {
        withContext(ioDispatcher) {
            val prefs = preferencesStore.getPreferences()
            val pendingId = prefs.pendingDownloadId
            if (pendingId != null && prefs.pendingArtifactId == artifact.id) {
                downloadClient.remove(pendingId)
                preferencesStore.setPendingDownload(null, null)
            }
            modelFileFor(artifact).delete()
            partFileFor(artifact).delete()
            cacheDirectory.value.deleteRecursively()
            if (prefs.installedArtifactId == artifact.id) {
                preferencesStore.setInstalledArtifactId(null)
            }
            _state.value = ModelDownloadState.Idle
        }
    }

    suspend fun clearAll() = mutex.withLock {
        withContext(ioDispatcher) {
            preferencesStore.getPreferences().pendingDownloadId?.let { downloadId ->
                downloadClient.remove(downloadId)
            }
            modelsDirectory.value.deleteRecursively()
            cacheDirectory.value.deleteRecursively()
            preferencesStore.clear()
            _state.value = ModelDownloadState.Idle
        }
    }

    private suspend fun pollUntilTerminal(
        artifact: GemmaModelArtifact,
        downloadId: Long,
        partFile: File,
        finalFile: File
    ): ModelDownloadState {
        while (true) {
            currentCoroutineContext().ensureActive()
            val progress = downloadClient.query(downloadId)
            when (progress.status) {
                SystemDownloadStatus.PENDING,
                SystemDownloadStatus.RUNNING,
                SystemDownloadStatus.PAUSED_WAITING_FOR_WIFI,
                SystemDownloadStatus.PAUSED_OTHER -> {
                    _state.value = toDownloadingState(artifact, progress)
                    if (pollIntervalMs > 0L) delay(pollIntervalMs)
                }

                SystemDownloadStatus.SUCCESSFUL -> {
                    preferencesStore.setPendingDownload(null, null)
                    return verifyAndCommit(artifact, partFile, finalFile)
                }

                SystemDownloadStatus.FAILED_INSUFFICIENT_SPACE -> {
                    downloadClient.remove(downloadId)
                    preferencesStore.setPendingDownload(null, null)
                    partFile.delete()
                    return fail(artifact.id, ModelDownloadError.INSUFFICIENT_STORAGE)
                }

                SystemDownloadStatus.FAILED_NETWORK -> {
                    downloadClient.remove(downloadId)
                    preferencesStore.setPendingDownload(null, null)
                    partFile.delete()
                    return fail(artifact.id, ModelDownloadError.NETWORK_ERROR)
                }

                SystemDownloadStatus.FAILED_OTHER -> {
                    downloadClient.remove(downloadId)
                    preferencesStore.setPendingDownload(null, null)
                    partFile.delete()
                    return fail(artifact.id, ModelDownloadError.IO_ERROR)
                }

                SystemDownloadStatus.NOT_FOUND -> {
                    preferencesStore.setPendingDownload(null, null)
                    partFile.delete()
                    _state.value = ModelDownloadState.Idle
                    return ModelDownloadState.Idle
                }
            }
        }
    }

    private suspend fun verifyAndCommit(
        artifact: GemmaModelArtifact,
        partFile: File,
        finalFile: File
    ): ModelDownloadState {
        _state.value = ModelDownloadState.Verifying(artifact.id)
        var finished = false
        try {
            val result = if (!partFile.isFile || partFile.length() != artifact.expectedSizeBytes) {
                partFile.delete()
                fail(artifact.id, ModelDownloadError.VERIFICATION_FAILED)
            } else {
                val digestBytes = computeSha256(partFile)
                val expectedBytes = hexToBytes(artifact.sha256Hex)
                if (!MessageDigest.isEqual(digestBytes, expectedBytes)) {
                    partFile.delete()
                    fail(artifact.id, ModelDownloadError.VERIFICATION_FAILED)
                } else if (finalFile.exists() && !finalFile.delete()) {
                    fail(artifact.id, ModelDownloadError.IO_ERROR)
                } else if (!partFile.renameTo(finalFile)) {
                    fail(artifact.id, ModelDownloadError.IO_ERROR)
                } else {
                    preferencesStore.setInstalledArtifactId(artifact.id)
                    ModelDownloadState.Ready(artifact.id, finalFile).also { _state.value = it }
                }
            }
            finished = true
            return result
        } catch (_: IOException) {
            finished = true
            return fail(artifact.id, ModelDownloadError.IO_ERROR)
        } finally {
            if (!finished) {
                _state.value = ModelDownloadState.Idle
            }
        }
    }

    private suspend fun computeSha256(file: File): ByteArray {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(STREAM_BUFFER_BYTES)
        FileInputStream(file).use { input ->
            while (true) {
                currentCoroutineContext().ensureActive()
                val read = input.read(buffer)
                if (read < 0) break
                if (read > 0) digest.update(buffer, 0, read)
            }
        }
        return digest.digest()
    }

    private fun toDownloadingState(
        artifact: GemmaModelArtifact,
        progress: SystemDownloadProgress
    ): ModelDownloadState.Downloading {
        val total = if (progress.totalBytes > 0L) progress.totalBytes else artifact.expectedSizeBytes
        val downloaded = progress.downloadedBytes.coerceAtMost(total)
        return ModelDownloadState.Downloading(
            artifactId = artifact.id,
            downloadedBytes = downloaded,
            totalBytes = total,
            waitingForWifi = progress.status == SystemDownloadStatus.PAUSED_WAITING_FOR_WIFI
        )
    }

    private fun isActiveStatus(status: SystemDownloadStatus): Boolean = status in setOf(
        SystemDownloadStatus.PENDING,
        SystemDownloadStatus.RUNNING,
        SystemDownloadStatus.PAUSED_WAITING_FOR_WIFI,
        SystemDownloadStatus.PAUSED_OTHER,
        SystemDownloadStatus.SUCCESSFUL
    )

    private fun fail(artifactId: String, error: ModelDownloadError): ModelDownloadState.Failed =
        ModelDownloadState.Failed(artifactId, error).also { _state.value = it }

    companion object {
        const val MODELS_DIR_NAME = "ai_models"
        const val CACHE_DIR_NAME = "ai_cache"
        const val FREE_SPACE_HEADROOM_BYTES = 512L * 1024L * 1024L
        private const val STREAM_BUFFER_BYTES = 64 * 1024
        private const val DEFAULT_POLL_INTERVAL_MS = 500L

        /**
         * Returns app-private external storage (`getExternalFilesDir(null)/ai_models`) as required
         * by [android.app.DownloadManager], which cannot write to internal storage. Excluded from
         * OS backups via `data_extraction_rules.xml` (`domain="external"`) and `allowBackup="false"`.
         */
        fun modelsDirectory(context: Context): Lazy<File> {
            val appContext = context.applicationContext
            return lazy {
                val baseDir = appContext.getExternalFilesDir(null) ?: appContext.noBackupFilesDir
                File(baseDir, MODELS_DIR_NAME)
            }
        }

        fun cacheDirectory(context: Context): Lazy<File> {
            val appContext = context.applicationContext
            return lazy { File(appContext.noBackupFilesDir, CACHE_DIR_NAME) }
        }

        fun isActiveNetworkMetered(context: Context): Boolean {
            val manager = context.applicationContext.getSystemService(ConnectivityManager::class.java)
            return manager?.isActiveNetworkMetered == true
        }

        private fun hexToBytes(hex: String): ByteArray = ByteArray(hex.length / 2) { index ->
            hex.substring(index * 2, index * 2 + 2).toInt(16).toByte()
        }
    }
}
