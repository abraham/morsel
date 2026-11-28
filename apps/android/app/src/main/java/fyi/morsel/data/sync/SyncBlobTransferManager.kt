package fyi.morsel.data.sync

import fyi.morsel.data.TransactionRunner
import fyi.morsel.data.db.EntryDao
import fyi.morsel.data.db.ItemPhotoEntity
import fyi.morsel.data.db.SyncBlobQueueDao
import fyi.morsel.data.db.SyncBlobQueueEntity
import fyi.morsel.data.photo.PhotoStore
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.FileNotFoundException
import java.io.IOException
import java.time.Clock
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

/**
 * Per-blob exponential backoff schedule: 30 s, 2 min, 10 min, 1 h cap (specs/device-sync.md Section 7.5 step 5).
 */
object SyncBlobBackoff {
    val DELAYS_MS: LongArray = longArrayOf(
        30_000L,
        2L * 60_000L,
        10L * 60_000L,
        60L * 60_000L
    )

    fun delayMsForAttempt(attemptCount: Int): Long {
        val idx = (attemptCount - 1).coerceIn(0, DELAYS_MS.lastIndex)
        return DELAYS_MS[idx]
    }
}

data class SyncBlobBatchResult(
    val uploadedCount: Int = 0,
    val skippedUploadCount: Int = 0,
    val downloadedCount: Int = 0,
    val deferredForWifiCount: Int = 0,
    val transientFailureCount: Int = 0,
    val integrityFailureCount: Int = 0
)

sealed interface SinglePhotoDownloadResult {
    data class Downloaded(val fileName: String) : SinglePhotoDownloadResult
    data class AlreadyPresent(val fileName: String) : SinglePhotoDownloadResult
    data object Unavailable : SinglePhotoDownloadResult
    data object NotFoundLocally : SinglePhotoDownloadResult
    data class TransientError(val message: String) : SinglePhotoDownloadResult
    data class IntegrityError(val message: String) : SinglePhotoDownloadResult
}

/**
 * Executes decoupled photo blob uploads and downloads from `sync_blob_queue` (specs/device-sync.md
 * Sections 4.3 & 7.5 step 5):
 * - Enforces Wi-Fi-only preference (with single-photo on-demand override) and `<= 2` concurrent transfers.
 * - Uses `HEAD` before upload to skip blobs that already exist remotely with the expected ciphertext length.
 * - Streams decrypted photos into `MSYNC001` without ever writing plaintext to disk.
 * - Verifies `HMAC-SHA256(photoIdKey, SHA-256(bytes)) == blobId`, re-validates & regenerates thumbnails via
 *   [PhotoStore.importJpeg] (`PhotoProcessor` + local `PhotoCipher`), zeroes plaintext buffers in `finally`,
 *   and tracks exponential backoff + torn-read escalation.
 */
class SyncBlobTransferManager(
    private val syncBlobQueueDao: SyncBlobQueueDao,
    private val entryDao: EntryDao,
    private val photoStore: PhotoStore,
    private val preferencesStore: SyncPreferencesStore,
    private val transactionRunner: TransactionRunner,
    private val isNetworkMetered: () -> Boolean = { false },
    private val tornReadTracker: SyncTornReadTracker = SyncTornReadTracker(),
    private val clock: Clock = Clock.systemUTC(),
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) {
    private enum class ItemOutcome {
        UPLOADED,
        SKIPPED_UPLOAD,
        DOWNLOADED,
        NO_OP,
        TRANSIENT_FAILURE,
        INTEGRITY_FAILURE
    }

    /** Computes `HMAC-SHA256(photoIdKey, SHA-256(jpegBytes))` by streaming directly from [PhotoStore]. */
    suspend fun computeBlobId(fileName: String, keys: SyncVaultKeys): String? = withContext(ioDispatcher) {
        try {
            photoStore.openDecryptedStream(fileName, thumbnail = false).use { stream ->
                keys.computeBlobId(stream)
            }
        } catch (_: FileNotFoundException) {
            null
        }
    }

    /**
     * Processes all due `UPLOAD` and `DOWNLOAD` items in `sync_blob_queue` with at most [MAX_CONCURRENT_TRANSFERS]
     * concurrent transfers. Respects `wifiOnlyPhotos` unless [ignoreWifiOnly] is `true`.
     */
    suspend fun processQueue(
        storage: SyncStorage,
        keys: SyncVaultKeys,
        ignoreWifiOnly: Boolean = false
    ): SyncBlobBatchResult {
        val now = clock.millis()
        val dueUploads = syncBlobQueueDao.getDue(SyncBlobDirections.UPLOAD, SyncBlobStates.PENDING, now)
        val dueDownloads = syncBlobQueueDao.getDue(SyncBlobDirections.DOWNLOAD, SyncBlobStates.PENDING, now)
        val totalDue = dueUploads.size + dueDownloads.size
        if (totalDue == 0) return SyncBlobBatchResult()

        val wifiOnly = !ignoreWifiOnly && preferencesStore.getPreferences().wifiOnlyPhotos
        if (wifiOnly && isNetworkMetered()) {
            return SyncBlobBatchResult(deferredForWifiCount = totalDue)
        }

        val semaphore = Semaphore(MAX_CONCURRENT_TRANSFERS)
        val outcomes = coroutineScope {
            val uploadJobs = dueUploads.map { item ->
                async { semaphore.withPermit { executeUpload(storage, keys, item) } }
            }
            val downloadJobs = dueDownloads.map { item ->
                async { semaphore.withPermit { executeDownload(storage, keys, item) } }
            }
            (uploadJobs + downloadJobs).awaitAll()
        }

        var uploaded = 0
        var skippedUpload = 0
        var downloaded = 0
        var transientFailures = 0
        var integrityFailures = 0
        for (outcome in outcomes) {
            when (outcome) {
                ItemOutcome.UPLOADED -> uploaded += 1
                ItemOutcome.SKIPPED_UPLOAD -> skippedUpload += 1
                ItemOutcome.DOWNLOADED -> downloaded += 1
                ItemOutcome.NO_OP -> Unit
                ItemOutcome.TRANSIENT_FAILURE -> transientFailures += 1
                ItemOutcome.INTEGRITY_FAILURE -> integrityFailures += 1
            }
        }
        return SyncBlobBatchResult(
            uploadedCount = uploaded,
            skippedUploadCount = skippedUpload,
            downloadedCount = downloaded,
            transientFailureCount = transientFailures,
            integrityFailureCount = integrityFailures
        )
    }

    /**
     * Immediately downloads one pending photo identified by [photoUuid], overriding Wi-Fi-only and backoff
     * (Section 7.5 step 5 "Download photo" placeholder action).
     */
    suspend fun downloadPhotoNow(
        storage: SyncStorage,
        keys: SyncVaultKeys,
        photoUuid: String
    ): SinglePhotoDownloadResult {
        val photo = entryDao.getPhotoByUuid(photoUuid) ?: return SinglePhotoDownloadResult.NotFoundLocally
        photo.fileName?.let { return SinglePhotoDownloadResult.AlreadyPresent(it) }
        val blobId = photo.blobId ?: return SinglePhotoDownloadResult.NotFoundLocally

        val queueItem = syncBlobQueueDao.getByBlobId(blobId) ?: SyncBlobQueueEntity(
            blobId = blobId,
            photoUuid = photoUuid,
            direction = SyncBlobDirections.DOWNLOAD,
            state = SyncBlobStates.PENDING
        )
        return downloadPhotoInternal(storage, keys, queueItem)
    }

    /**
     * Uploads every provided local photo into `vaults/<newVaultId>/blobs/` during vault re-keying
     * (Section 2.3 step 3), throwing [IOException] if any upload fails so re-key aborts before switching pointers.
     */
    suspend fun uploadPhotosForRekey(storage: SyncStorage, keys: SyncVaultKeys, photos: List<ItemPhotoEntity>) {
        val semaphore = Semaphore(MAX_CONCURRENT_TRANSFERS)
        coroutineScope {
            photos.map { photo ->
                async {
                    semaphore.withPermit {
                        val fileName = photo.fileName ?: return@withPermit
                        val blobId = photo.blobId
                            ?: throw IOException("Photo ${photo.uuid} missing blobId during re-key")
                        uploadFileBytes(storage, keys, fileName, blobId)
                    }
                }
            }.awaitAll()
        }
    }

    private suspend fun executeUpload(
        storage: SyncStorage,
        keys: SyncVaultKeys,
        item: SyncBlobQueueEntity
    ): ItemOutcome {
        val photo = entryDao.getPhotoByUuid(item.photoUuid)
        val fileName = photo?.fileName
        if (photo == null || fileName == null) {
            syncBlobQueueDao.deleteByBlobId(item.blobId)
            return ItemOutcome.NO_OP
        }

        return try {
            val result = uploadFileBytes(storage, keys, fileName, item.blobId, existingQueueItem = item)
            syncBlobQueueDao.upsert(
                item.copy(
                    state = SyncBlobStates.DONE,
                    byteSize = result.ciphertextLength
                )
            )
            if (result.skippedByHead) ItemOutcome.SKIPPED_UPLOAD else ItemOutcome.UPLOADED
        } catch (_: FileNotFoundException) {
            syncBlobQueueDao.upsert(item.copy(state = SyncBlobStates.FAILED))
            ItemOutcome.INTEGRITY_FAILURE
        } catch (_: IllegalArgumentException) {
            syncBlobQueueDao.upsert(item.copy(state = SyncBlobStates.FAILED))
            ItemOutcome.INTEGRITY_FAILURE
        } catch (_: SyncStorageException) {
            scheduleBackoff(item)
            ItemOutcome.TRANSIENT_FAILURE
        } catch (_: IOException) {
            scheduleBackoff(item)
            ItemOutcome.TRANSIENT_FAILURE
        }
    }

    private data class UploadAttemptResult(val ciphertextLength: Long, val skippedByHead: Boolean)

    private suspend fun uploadFileBytes(
        storage: SyncStorage,
        keys: SyncVaultKeys,
        fileName: String,
        blobId: String,
        existingQueueItem: SyncBlobQueueEntity? = null
    ): UploadAttemptResult {
        val plaintextLength = measurePlaintextLength(fileName)
        require(plaintextLength <= SyncFileType.BLOB.maxPlaintextBytes) {
            "Photo '$fileName' exceeds ${SyncFileType.BLOB.maxPlaintextBytes} bytes (got $plaintextLength)"
        }
        val expectedCiphertextLength = MsyncContainerCodec.expectedFileLength(plaintextLength)
        if (existingQueueItem != null) {
            syncBlobQueueDao.upsert(
                existingQueueItem.copy(
                    state = SyncBlobStates.IN_PROGRESS,
                    byteSize = expectedCiphertextLength
                )
            )
        }

        val remotePath = SyncStoragePaths.blobPath(keys.vaultId, blobId)
        val vaultRelPath = SyncStoragePaths.vaultRelativeBlobPath(blobId)

        // Section 7.5 step 5: HEAD first; if remote already has the expected ciphertext length, skip upload.
        val existingMeta = storage.head(remotePath)
        if (existingMeta != null && !existingMeta.isCollection && existingMeta.length == expectedCiphertextLength) {
            return UploadAttemptResult(ciphertextLength = expectedCiphertextLength, skippedByHead = true)
        }

        val ciphertext = withContext(ioDispatcher) {
            val out = ByteArrayOutputStream(expectedCiphertextLength.toInt())
            photoStore.openDecryptedStream(fileName, thumbnail = false).use { plainStream ->
                MsyncContainerCodec.encryptStream(
                    keys = keys,
                    fileType = SyncFileType.BLOB,
                    relativePath = vaultRelPath,
                    totalPlaintextBytes = plaintextLength,
                    plaintextInput = plainStream,
                    ciphertextOutput = out
                )
            }
            out.toByteArray()
        }

        storage.putStream(
            relativePath = remotePath,
            contentLength = ciphertext.size.toLong(),
            openSource = { ByteArrayInputStream(ciphertext) }
        )
        return UploadAttemptResult(ciphertextLength = ciphertext.size.toLong(), skippedByHead = false)
    }

    private suspend fun executeDownload(
        storage: SyncStorage,
        keys: SyncVaultKeys,
        item: SyncBlobQueueEntity
    ): ItemOutcome = when (downloadPhotoInternal(storage, keys, item)) {
        is SinglePhotoDownloadResult.Downloaded -> ItemOutcome.DOWNLOADED

        is SinglePhotoDownloadResult.AlreadyPresent,
        SinglePhotoDownloadResult.NotFoundLocally -> ItemOutcome.NO_OP

        SinglePhotoDownloadResult.Unavailable,
        is SinglePhotoDownloadResult.TransientError -> ItemOutcome.TRANSIENT_FAILURE

        is SinglePhotoDownloadResult.IntegrityError -> ItemOutcome.INTEGRITY_FAILURE
    }

    private suspend fun downloadPhotoInternal(
        storage: SyncStorage,
        keys: SyncVaultKeys,
        item: SyncBlobQueueEntity
    ): SinglePhotoDownloadResult {
        val currentPhoto = entryDao.getPhotoByUuid(item.photoUuid)
        if (currentPhoto == null) {
            syncBlobQueueDao.deleteByBlobId(item.blobId)
            return SinglePhotoDownloadResult.NotFoundLocally
        }
        currentPhoto.fileName?.let { existingFile ->
            syncBlobQueueDao.upsert(item.copy(state = SyncBlobStates.DONE))
            return SinglePhotoDownloadResult.AlreadyPresent(existingFile)
        }

        syncBlobQueueDao.upsert(item.copy(state = SyncBlobStates.IN_PROGRESS))
        val remotePath = SyncStoragePaths.blobPath(keys.vaultId, item.blobId)
        val vaultRelPath = SyncStoragePaths.vaultRelativeBlobPath(item.blobId)

        val remoteStream = try {
            storage.openStream(remotePath)
        } catch (e: SyncStorageException) {
            scheduleBackoff(item)
            return SinglePhotoDownloadResult.TransientError(e.message ?: "Storage error")
        } catch (e: IOException) {
            scheduleBackoff(item)
            return SinglePhotoDownloadResult.TransientError(e.message ?: "I/O error")
        } ?: run {
            scheduleBackoff(item)
            return SinglePhotoDownloadResult.Unavailable
        }

        var plaintextBytes: ByteArray? = null
        try {
            val decryptedOut = ByteArrayOutputStream()
            val decryptedMeta = try {
                withContext(ioDispatcher) {
                    remoteStream.use { stream ->
                        MsyncContainerCodec.decryptStream(
                            keys = keys,
                            fileType = SyncFileType.BLOB,
                            relativePath = vaultRelPath,
                            ciphertextInput = stream,
                            plaintextOutput = decryptedOut
                        )
                    }
                }
            } catch (e: SyncContainerException) {
                return handleContainerException(item, remotePath, e)
            } catch (e: IOException) {
                scheduleBackoff(item)
                return SinglePhotoDownloadResult.TransientError(e.message ?: "Download stream interrupted")
            }

            plaintextBytes = decryptedOut.toByteArray()

            // Section 4.3: Verify HMAC-SHA256(photoIdKey, SHA-256(bytes)) == blobId BEFORE touching PhotoStore.
            val actualBlobId = keys.computeBlobId(plaintextBytes)
            if (!SyncCrypto.constantTimeEquals(
                    actualBlobId.toByteArray(Charsets.UTF_8),
                    item.blobId.toByteArray(Charsets.UTF_8)
                )
            ) {
                syncBlobQueueDao.upsert(item.copy(state = SyncBlobStates.FAILED))
                return SinglePhotoDownloadResult.IntegrityError(
                    "Downloaded photo blobId mismatch (expected ${item.blobId}, got $actualBlobId)"
                )
            }

            // Re-validate JPEG via PhotoProcessor, strip EXIF, regenerate thumbnail, encrypt under local PhotoCipher.
            // PhotoStore.importJpeg zeroes plaintextBytes in its own finally block as well.
            val importedFileName = try {
                photoStore.importJpeg(plaintextBytes)
            } catch (e: IOException) {
                syncBlobQueueDao.upsert(item.copy(state = SyncBlobStates.FAILED))
                return SinglePhotoDownloadResult.IntegrityError("Invalid photo JPEG payload: ${e.message}")
            } catch (e: IllegalArgumentException) {
                syncBlobQueueDao.upsert(item.copy(state = SyncBlobStates.FAILED))
                return SinglePhotoDownloadResult.IntegrityError("Invalid photo JPEG payload: ${e.message}")
            }

            tornReadTracker.clear(remotePath)

            val attached = transactionRunner.runInTransaction {
                val latest = entryDao.getPhotoByUuid(item.photoUuid)
                if (latest != null && latest.fileName == null && latest.blobId == item.blobId) {
                    entryDao.updatePhoto(latest.copy(fileName = importedFileName))
                    syncBlobQueueDao.upsert(
                        item.copy(
                            state = SyncBlobStates.DONE,
                            byteSize = decryptedMeta.ciphertextLength
                        )
                    )
                    true
                } else {
                    if (latest == null) {
                        syncBlobQueueDao.deleteByBlobId(item.blobId)
                    } else {
                        syncBlobQueueDao.upsert(item.copy(state = SyncBlobStates.DONE))
                    }
                    false
                }
            }

            return if (attached) {
                SinglePhotoDownloadResult.Downloaded(importedFileName)
            } else {
                photoStore.deletePhotos(listOf(importedFileName))
                val latestFile = entryDao.getPhotoByUuid(item.photoUuid)?.fileName
                if (latestFile != null) {
                    SinglePhotoDownloadResult.AlreadyPresent(latestFile)
                } else {
                    SinglePhotoDownloadResult.NotFoundLocally
                }
            }
        } finally {
            plaintextBytes?.fill(0)
        }
    }

    private suspend fun handleContainerException(
        item: SyncBlobQueueEntity,
        remotePath: String,
        e: SyncContainerException
    ): SinglePhotoDownloadResult = when (e.kind) {
        SyncContainerFailureKind.TRANSIENT -> {
            scheduleBackoff(item)
            SinglePhotoDownloadResult.TransientError(e.message ?: "Truncated blob download")
        }

        SyncContainerFailureKind.TORN_OR_INTEGRITY -> {
            val escalate = tornReadTracker.recordFailure(remotePath, clock.millis())
            if (escalate) {
                syncBlobQueueDao.upsert(item.copy(state = SyncBlobStates.FAILED))
                SinglePhotoDownloadResult.IntegrityError(e.message ?: "Persistent blob authentication failure")
            } else {
                scheduleBackoff(item)
                SinglePhotoDownloadResult.TransientError(e.message ?: "Possible torn read on blob")
            }
        }

        SyncContainerFailureKind.INTEGRITY -> {
            syncBlobQueueDao.upsert(item.copy(state = SyncBlobStates.FAILED))
            SinglePhotoDownloadResult.IntegrityError(e.message ?: "Blob container integrity failure")
        }
    }

    private suspend fun scheduleBackoff(item: SyncBlobQueueEntity) {
        val nextAttempts = item.attemptCount + 1
        val nextRetryAt = clock.millis() + SyncBlobBackoff.delayMsForAttempt(nextAttempts)
        syncBlobQueueDao.upsert(
            item.copy(
                state = SyncBlobStates.PENDING,
                attemptCount = nextAttempts,
                nextRetryAt = nextRetryAt
            )
        )
    }

    private suspend fun measurePlaintextLength(fileName: String): Long = withContext(ioDispatcher) {
        val buf = ByteArray(MsyncContainerCodec.CHUNK_PLAINTEXT_SIZE)
        var total = 0L
        try {
            photoStore.openDecryptedStream(fileName, thumbnail = false).use { stream ->
                while (true) {
                    val read = stream.read(buf)
                    if (read == -1) break
                    total += read
                    if (total > SyncFileType.BLOB.maxPlaintextBytes) {
                        throw IllegalArgumentException(
                            "Photo exceeds max size ${SyncFileType.BLOB.maxPlaintextBytes} bytes"
                        )
                    }
                }
            }
            total
        } finally {
            buf.fill(0)
        }
    }

    companion object {
        const val MAX_CONCURRENT_TRANSFERS: Int = 2
    }
}
