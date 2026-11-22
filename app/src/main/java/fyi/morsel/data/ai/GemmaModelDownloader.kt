package fyi.morsel.data.ai

import android.content.Context
import android.net.ConnectivityManager
import android.os.StatFs
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.security.MessageDigest
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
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

    data class Downloading(val artifactId: String, val downloadedBytes: Long, val totalBytes: Long) :
        ModelDownloadState {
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
 * Manages resumable HTTPS download, free-space preflight, SHA-256 verification, atomic commit,
 * and deletion of pinned Gemma `.litertlm` artifacts inside `noBackupFilesDir`.
 */
class GemmaModelDownloader(
    private val modelsDirectory: Lazy<File>,
    private val cacheDirectory: Lazy<File>,
    private val preferencesStore: AiPreferencesStore,
    private val transport: ModelDownloadTransport,
    private val isMeteredNetwork: () -> Boolean = { false },
    private val availableSpaceBytes: (File) -> Long = { dir ->
        dir.mkdirs()
        StatFs(dir.path).availableBytes
    },
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val nowMillisProvider: () -> Long = { System.currentTimeMillis() }
) {
    private val mutex = Mutex()
    private val _state = MutableStateFlow<ModelDownloadState>(ModelDownloadState.Idle)
    val state: StateFlow<ModelDownloadState> = _state.asStateFlow()

    fun modelFileFor(artifact: GemmaModelArtifact): File = File(modelsDirectory.value, artifact.fileName)

    fun partFileFor(artifact: GemmaModelArtifact): File = File(modelsDirectory.value, "${artifact.fileName}.part")

    suspend fun refreshInstalledState(artifact: GemmaModelArtifact): ModelDownloadState = mutex.withLock {
        withContext(ioDispatcher) {
            val prefs = preferencesStore.getPreferences()
            val file = modelFileFor(artifact)
            val isInstalled = prefs.installedArtifactId == artifact.id &&
                file.isFile &&
                file.length() == artifact.expectedSizeBytes
            val next = if (isInstalled) {
                ModelDownloadState.Ready(artifact.id, file)
            } else {
                ModelDownloadState.Idle
            }
            _state.value = next
            next
        }
    }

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

                if (!allowMetered && prefs.wifiOnlyDownload && isMeteredNetwork()) {
                    return@withContext fail(artifact.id, ModelDownloadError.METERED_NETWORK_BLOCKED)
                }

                val modelsDir = modelsDirectory.value
                if (!modelsDir.exists() && !modelsDir.mkdirs()) {
                    return@withContext fail(artifact.id, ModelDownloadError.IO_ERROR)
                }

                val partFile = partFileFor(artifact)
                var existingBytes = if (partFile.isFile) partFile.length() else 0L
                if (existingBytes > artifact.expectedSizeBytes) {
                    partFile.delete()
                    existingBytes = 0L
                }

                val remainingBytes = (artifact.expectedSizeBytes - existingBytes).coerceAtLeast(0L)
                val requiredBytes = remainingBytes + FREE_SPACE_HEADROOM_BYTES
                if (availableSpaceBytes(modelsDir) < requiredBytes) {
                    return@withContext fail(artifact.id, ModelDownloadError.INSUFFICIENT_STORAGE)
                }

                if (existingBytes < artifact.expectedSizeBytes) {
                    val transferResult = transferBytes(artifact, partFile, existingBytes)
                    if (transferResult != null) return@withContext transferResult
                }

                verifyAndCommit(artifact, partFile, finalFile)
            }
        }

    suspend fun deleteModel(artifact: GemmaModelArtifact) = mutex.withLock {
        withContext(ioDispatcher) {
            modelFileFor(artifact).delete()
            partFileFor(artifact).delete()
            cacheDirectory.value.deleteRecursively()
            if (preferencesStore.getPreferences().installedArtifactId == artifact.id) {
                preferencesStore.setInstalledArtifactId(null)
            }
            _state.value = ModelDownloadState.Idle
        }
    }

    suspend fun clearAll() = mutex.withLock {
        withContext(ioDispatcher) {
            modelsDirectory.value.deleteRecursively()
            cacheDirectory.value.deleteRecursively()
            preferencesStore.clear()
            _state.value = ModelDownloadState.Idle
        }
    }

    private suspend fun transferBytes(
        artifact: GemmaModelArtifact,
        partFile: File,
        initialExistingBytes: Long
    ): ModelDownloadState.Failed? {
        var existingBytes = initialExistingBytes
        _state.value = ModelDownloadState.Downloading(artifact.id, existingBytes, artifact.expectedSizeBytes)

        var finished = false
        try {
            transport.openStream(artifact.downloadUrl, rangeStartByte = existingBytes).use { response ->
                val failure = when (response.statusCode) {
                    HTTP_RANGE_NOT_SATISFIABLE -> {
                        if (existingBytes == artifact.expectedSizeBytes) {
                            null
                        } else {
                            partFile.delete()
                            fail(artifact.id, ModelDownloadError.NETWORK_ERROR)
                        }
                    }

                    HttpURLConnection.HTTP_OK -> {
                        // Server ignored Range or this is a fresh download: restart from byte 0.
                        existingBytes = 0L
                        val body = response.body
                        if (body == null) {
                            fail(artifact.id, ModelDownloadError.NETWORK_ERROR)
                        } else {
                            streamToPartFile(artifact, partFile, body, startOffset = 0L, append = false)
                        }
                    }

                    HttpURLConnection.HTTP_PARTIAL -> {
                        val body = response.body
                        if (body == null) {
                            fail(artifact.id, ModelDownloadError.NETWORK_ERROR)
                        } else {
                            streamToPartFile(
                                artifact,
                                partFile,
                                body,
                                startOffset = existingBytes,
                                append = existingBytes > 0L
                            )
                        }
                    }

                    else -> fail(artifact.id, ModelDownloadError.NETWORK_ERROR)
                }
                finished = true
                return failure
            }
        } catch (_: IOException) {
            finished = true
            return fail(artifact.id, ModelDownloadError.NETWORK_ERROR)
        } finally {
            if (!finished) {
                // Preserve the partial file so the user can resume cleanly later.
                _state.value = ModelDownloadState.Idle
            }
        }
    }

    private suspend fun streamToPartFile(
        artifact: GemmaModelArtifact,
        partFile: File,
        body: java.io.InputStream,
        startOffset: Long,
        append: Boolean
    ): ModelDownloadState.Failed? {
        var downloaded = startOffset
        var lastEmitTimeMs = nowMillisProvider()
        var lastEmitPercent = ((downloaded * 100L) / artifact.expectedSizeBytes).toInt()
        val buffer = ByteArray(STREAM_BUFFER_BYTES)

        FileOutputStream(partFile, append).use { output ->
            while (true) {
                currentCoroutineContext().ensureActive()
                val read = body.read(buffer)
                if (read < 0) break
                if (read == 0) continue

                downloaded += read
                if (downloaded > artifact.expectedSizeBytes) {
                    output.close()
                    partFile.delete()
                    return fail(artifact.id, ModelDownloadError.VERIFICATION_FAILED)
                }

                output.write(buffer, 0, read)

                val nowMs = nowMillisProvider()
                val percent = ((downloaded * 100L) / artifact.expectedSizeBytes).toInt()
                if (percent > lastEmitPercent || nowMs - lastEmitTimeMs >= PROGRESS_THROTTLE_MS) {
                    lastEmitPercent = percent
                    lastEmitTimeMs = nowMs
                    _state.value = ModelDownloadState.Downloading(artifact.id, downloaded, artifact.expectedSizeBytes)
                }
            }
            output.fd.sync()
        }

        _state.value = ModelDownloadState.Downloading(artifact.id, downloaded, artifact.expectedSizeBytes)
        return null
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

    private fun fail(artifactId: String, error: ModelDownloadError): ModelDownloadState.Failed =
        ModelDownloadState.Failed(artifactId, error).also { _state.value = it }

    companion object {
        const val MODELS_DIR_NAME = "ai_models"
        const val CACHE_DIR_NAME = "ai_cache"
        const val FREE_SPACE_HEADROOM_BYTES = 512L * 1024L * 1024L
        private const val STREAM_BUFFER_BYTES = 64 * 1024
        private const val PROGRESS_THROTTLE_MS = 100L
        private const val HTTP_RANGE_NOT_SATISFIABLE = 416

        fun modelsDirectory(context: Context): Lazy<File> {
            val appContext = context.applicationContext
            return lazy { File(appContext.noBackupFilesDir, MODELS_DIR_NAME) }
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
