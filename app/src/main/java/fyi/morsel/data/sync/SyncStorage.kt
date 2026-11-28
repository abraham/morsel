package fyi.morsel.data.sync

import java.io.IOException
import java.io.InputStream

/**
 * Metadata for a remote file or collection returned by [SyncStorage.head] or [SyncStorage.list]
 * (specs/device-sync.md Section 6.1).
 */
data class RemoteObjectMeta(
    val name: String,
    val length: Long,
    val etag: String?,
    val lastModifiedEpochMs: Long?,
    val isCollection: Boolean = false
)

enum class SyncProbeFailureReason {
    HTTPS_REQUIRED,
    INVALID_URL,
    CERTIFICATE_ERROR,
    AUTH_FAILED,
    NOT_FOUND,
    READ_ONLY,
    REDIRECT_REJECTED,
    NETWORK_ERROR,
    SERVER_ERROR
}

sealed interface SyncProbeResult {
    data class Success(val serverDateEpochMs: Long?) : SyncProbeResult
    data class Failure(val reason: SyncProbeFailureReason, val detail: String? = null) : SyncProbeResult
}

sealed interface PutResult {
    data class Success(val etag: String? = null) : PutResult
    data object PreconditionFailed : PutResult
}

enum class SyncStorageErrorKind {
    TRANSIENT,
    AUTH_FAILED,
    HTTPS_REQUIRED,
    REDIRECT_REJECTED,
    RESPONSE_TOO_LARGE,
    MALFORMED_RESPONSE,
    READ_ONLY
}

class SyncStorageException(val kind: SyncStorageErrorKind, message: String, cause: Throwable? = null) :
    IOException(message, cause)

/**
 * Remote storage abstraction backed by WebDAV over HTTPS in production and a deterministic in-memory
 * implementation in tests (specs/device-sync.md Section 6.1).
 *
 * All [relativePath] and [relativeCollection] arguments are validated against Section 4.1 path rules.
 */
interface SyncStorage {
    /** Most recent HTTP `Date` header epoch millis observed from the remote server, if available. */
    val lastServerDateEpochMs: Long?
        get() = null

    suspend fun probe(): SyncProbeResult
    suspend fun get(relativePath: String): ByteArray?
    suspend fun openStream(relativePath: String): InputStream?
    suspend fun head(relativePath: String): RemoteObjectMeta?
    suspend fun put(relativePath: String, content: ByteArray, ifNoneMatch: Boolean = false): PutResult
    suspend fun putStream(relativePath: String, contentLength: Long, openSource: () -> InputStream): PutResult
    suspend fun list(relativeCollection: String): List<RemoteObjectMeta>
    suspend fun delete(relativePath: String)
}

/**
 * Path builders and validators for the Morsel Sync v1 remote layout (specs/device-sync.md Section 4.1).
 */
object SyncStoragePaths {
    const val VAULT_POINTER_PATH = "morsel-vault.json"

    private val DEVICE_HASH_REGEX = Regex("^[0-9a-f]{32}$")
    private val BUCKET_REGEX = Regex("^[0-9a-f]{2}$")
    private val SEGMENT_ID_REGEX = Regex("^[0-9a-f]{32}$")
    private val BLOB_ID_REGEX = Regex("^[0-9a-f]{64}$")

    fun validateObjectPath(relativePath: String): String = SyncCrypto.requireValidRelativePath(relativePath)

    fun validateCollectionPath(relativeCollection: String): String = if (relativeCollection.isEmpty()) {
        ""
    } else {
        SyncCrypto.requireValidRelativePath(relativeCollection)
    }

    fun vaultRoot(vaultId: String): String {
        val canonical = SyncCrypto.requireCanonicalUuid(vaultId, "vaultId")
        return validateObjectPath("vaults/$canonical")
    }

    fun devicesCollection(vaultId: String): String = "${vaultRoot(vaultId)}/devices"

    fun deviceManifestPath(vaultId: String, deviceHash: String): String {
        requireDeviceHash(deviceHash)
        return validateObjectPath("${devicesCollection(vaultId)}/$deviceHash.mdev")
    }

    /** Path relative to `vaults/<vaultId>/`, used for `MSYNC001` path binding (Section 4.3). */
    fun vaultRelativeManifestPath(deviceHash: String): String {
        requireDeviceHash(deviceHash)
        return validateObjectPath("devices/$deviceHash.mdev")
    }

    fun segmentsRoot(vaultId: String): String = "${vaultRoot(vaultId)}/segments"

    fun deviceSegmentsCollection(vaultId: String, deviceHash: String): String {
        requireDeviceHash(deviceHash)
        return validateObjectPath("${segmentsRoot(vaultId)}/$deviceHash")
    }

    fun segmentPath(vaultId: String, deviceHash: String, bucket: String, segmentId: String): String {
        requireDeviceHash(deviceHash)
        requireBucket(bucket)
        requireSegmentId(segmentId)
        return validateObjectPath("${segmentsRoot(vaultId)}/$deviceHash/$bucket-$segmentId.mseg")
    }

    /** Path relative to `vaults/<vaultId>/`, used for `MSYNC001` path binding (Section 4.3). */
    fun vaultRelativeSegmentPath(deviceHash: String, bucket: String, segmentId: String): String {
        requireDeviceHash(deviceHash)
        requireBucket(bucket)
        requireSegmentId(segmentId)
        return validateObjectPath("segments/$deviceHash/$bucket-$segmentId.mseg")
    }

    fun blobsRoot(vaultId: String): String = "${vaultRoot(vaultId)}/blobs"

    fun blobShardCollection(vaultId: String, blobId: String): String {
        requireBlobId(blobId)
        return validateObjectPath("${blobsRoot(vaultId)}/${blobId.substring(0, 2)}")
    }

    fun blobPath(vaultId: String, blobId: String): String {
        requireBlobId(blobId)
        return validateObjectPath("${blobsRoot(vaultId)}/${blobId.substring(0, 2)}/$blobId.mblob")
    }

    /** Path relative to `vaults/<vaultId>/`, used for `MSYNC001` path binding (Section 4.3). */
    fun vaultRelativeBlobPath(blobId: String): String {
        requireBlobId(blobId)
        return validateObjectPath("blobs/${blobId.substring(0, 2)}/$blobId.mblob")
    }

    /** Section 4.1: readers ignore hidden files (`.DS_Store`, etc.) and temporary files (`.part`, `.tmp`). */
    fun isHiddenOrTemporaryName(name: String): Boolean =
        name.startsWith(".") || name.endsWith(".part") || name.endsWith(".tmp")

    private fun requireDeviceHash(deviceHash: String) {
        require(DEVICE_HASH_REGEX.matches(deviceHash)) {
            "deviceHash must be 32 lowercase hex chars (got '$deviceHash')"
        }
    }

    private fun requireBucket(bucket: String) {
        require(BUCKET_REGEX.matches(bucket)) {
            "bucket must be 2 lowercase hex chars (got '$bucket')"
        }
    }

    private fun requireSegmentId(segmentId: String) {
        require(SEGMENT_ID_REGEX.matches(segmentId)) {
            "segmentId must be 32 lowercase hex chars (got '$segmentId')"
        }
    }

    private fun requireBlobId(blobId: String) {
        require(BLOB_ID_REGEX.matches(blobId)) {
            "blobId must be 64 lowercase hex chars (got '$blobId')"
        }
    }
}
