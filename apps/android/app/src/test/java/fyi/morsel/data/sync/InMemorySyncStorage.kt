package fyi.morsel.data.sync

import java.io.ByteArrayInputStream
import java.io.InputStream
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

/**
 * Deterministic in-memory [SyncStorage] implementation with fault injection (truncated reads, `404`s,
 * failed `PUT`s, corruption, read-only mode) and operation recording for JVM sync engine & GC tests
 * (specs/device-sync.md Phase 3.1).
 */
class InMemorySyncStorage(
    private val clock: Clock = Clock.fixed(Instant.ofEpochMilli(DEFAULT_EPOCH_MS), ZoneOffset.UTC)
) : SyncStorage {

    enum class Operation {
        PROBE,
        GET,
        OPEN_STREAM,
        HEAD,
        PUT,
        PUT_STREAM,
        LIST,
        DELETE
    }

    data class RecordedOperation(val operation: Operation, val path: String)

    sealed interface Fault {
        /** Delivers at most [maxBytes] bytes on `GET` / `OPEN_STREAM`. */
        data class TruncatedRead(val maxBytes: Int, val throwOnEof: Boolean = false) : Fault {
            init {
                require(maxBytes >= 0) { "maxBytes must be >= 0 (got $maxBytes)" }
            }
        }

        /** Simulates a `404 Not Found` response even if the path exists. */
        data object NotFound : Fault

        /** Fails `PUT` or `PUT_STREAM` without mutating stored state. */
        data class FailPut(
            val kind: SyncStorageErrorKind = SyncStorageErrorKind.TRANSIENT,
            val message: String = "Injected PUT failure"
        ) : Fault

        /** Fails any matched operation with [SyncStorageException]. */
        data class FailOperation(
            val kind: SyncStorageErrorKind = SyncStorageErrorKind.TRANSIENT,
            val message: String = "Injected storage error"
        ) : Fault

        /** Forces `PUT` to return [PutResult.PreconditionFailed]. */
        data object PreconditionFailed : Fault

        /** Transforms bytes returned by `GET` or `OPEN_STREAM` (e.g., bit flip or torn read). */
        data class CorruptBytes(val transform: (ByteArray) -> ByteArray) : Fault
    }

    private data class StoredObject(val bytes: ByteArray, val etag: String, val lastModifiedEpochMs: Long)

    private data class FaultRule(
        val operation: Operation?,
        val pathMatcher: (String) -> Boolean,
        val fault: Fault,
        var skipCalls: Int,
        var remainingCount: Int
    )

    private val lock = Any()
    private val objects = LinkedHashMap<String, StoredObject>()
    private val collections = LinkedHashSet<String>()
    private val faultRules = ArrayList<FaultRule>()
    private val recordedOps = ArrayList<RecordedOperation>()
    private var nextEtagSeq = 1L

    @Volatile
    var probeFailure: SyncProbeResult.Failure? = null

    @Volatile
    var readOnly: Boolean = false

    @Volatile
    var honorIfNoneMatch: Boolean = true

    /** Optional fixed override for server `Date` header; when null, [clock.millis] is used. */
    @Volatile
    var serverDateOverrideEpochMs: Long? = null

    @Volatile
    private var observedServerDateMs: Long? = null

    override val lastServerDateEpochMs: Long?
        get() = observedServerDateMs

    /** Injects a [fault] matching [operation] (null = any) and [pathMatcher] (default = any). */
    fun injectFault(
        operation: Operation? = null,
        pathMatcher: (String) -> Boolean = { true },
        fault: Fault,
        afterCalls: Int = 0,
        times: Int = 1
    ) {
        require(afterCalls >= 0) { "afterCalls must be >= 0" }
        require(times >= 1) { "times must be >= 1" }
        synchronized(lock) {
            faultRules += FaultRule(
                operation = operation,
                pathMatcher = pathMatcher,
                fault = fault,
                skipCalls = afterCalls,
                remainingCount = times
            )
        }
    }

    fun injectFaultForPath(
        operation: Operation,
        relativePath: String,
        fault: Fault,
        afterCalls: Int = 0,
        times: Int = 1
    ) {
        injectFault(
            operation = operation,
            pathMatcher = { it == relativePath },
            fault = fault,
            afterCalls = afterCalls,
            times = times
        )
    }

    fun clearFaults() {
        synchronized(lock) {
            faultRules.clear()
        }
    }

    fun recordedOperations(): List<RecordedOperation> = synchronized(lock) { recordedOps.toList() }

    fun operationCount(operation: Operation, path: String? = null): Int = synchronized(lock) {
        recordedOps.count { it.operation == operation && (path == null || it.path == path) }
    }

    fun clearRecordedOperations() {
        synchronized(lock) {
            recordedOps.clear()
        }
    }

    fun snapshotFilePaths(): Set<String> = synchronized(lock) { objects.keys.toSortedSet() }

    fun rawBytes(relativePath: String): ByteArray? = synchronized(lock) {
        objects[relativePath]?.bytes?.copyOf()
    }

    /** Seeds raw server bytes directly (bypassing client path validation so tests can plant `.DS_Store` etc.). */
    fun putRaw(relativePath: String, content: ByteArray, lastModifiedEpochMs: Long? = null): String {
        val normalized = relativePath.trim('/')
        require(normalized.isNotEmpty()) { "relativePath must not be empty" }
        synchronized(lock) {
            ensureParentCollectionsLocked(normalized)
            val etag = nextEtagLocked()
            val timestamp = lastModifiedEpochMs ?: clock.millis()
            objects[normalized] = StoredObject(
                bytes = content.copyOf(),
                etag = etag,
                lastModifiedEpochMs = timestamp
            )
            return etag
        }
    }

    fun setLastModified(relativePath: String, lastModifiedEpochMs: Long) {
        val valid = SyncStoragePaths.validateObjectPath(relativePath)
        synchronized(lock) {
            val current = requireNotNull(objects[valid]) { "No object at '$valid'" }
            objects[valid] = current.copy(lastModifiedEpochMs = lastModifiedEpochMs)
        }
    }

    override suspend fun probe(): SyncProbeResult {
        val fault = recordAndMatchFault(Operation.PROBE, "")
        val now = currentServerDate()
        observedServerDateMs = now
        if (fault != null) {
            return when (fault) {
                is Fault.FailOperation -> SyncProbeResult.Failure(
                    reason = fault.kind.toProbeFailureReason(),
                    detail = fault.message
                )

                is Fault.FailPut -> SyncProbeResult.Failure(
                    reason = SyncProbeFailureReason.READ_ONLY,
                    detail = fault.message
                )

                Fault.NotFound -> SyncProbeResult.Failure(
                    reason = SyncProbeFailureReason.NOT_FOUND,
                    detail = "Injected 404"
                )

                else -> SyncProbeResult.Failure(
                    reason = SyncProbeFailureReason.NETWORK_ERROR,
                    detail = "Injected probe fault: $fault"
                )
            }
        }
        probeFailure?.let { return it }
        if (readOnly) {
            return SyncProbeResult.Failure(SyncProbeFailureReason.READ_ONLY, "Storage is read-only")
        }
        return SyncProbeResult.Success(serverDateEpochMs = now)
    }

    override suspend fun get(relativePath: String): ByteArray? {
        val valid = SyncStoragePaths.validateObjectPath(relativePath)
        val fault = recordAndMatchFault(Operation.GET, valid)
        observedServerDateMs = currentServerDate()
        if (fault != null) {
            when (fault) {
                Fault.NotFound -> return null

                is Fault.FailOperation -> throw SyncStorageException(fault.kind, fault.message)

                is Fault.TruncatedRead -> {
                    val data = synchronized(lock) { objects[valid]?.bytes?.copyOf() } ?: return null
                    if (fault.throwOnEof) {
                        throw SyncStorageException(
                            SyncStorageErrorKind.TRANSIENT,
                            "Injected truncated read error on '$valid' after ${fault.maxBytes} bytes"
                        )
                    }
                    return data.copyOf(minOf(fault.maxBytes, data.size))
                }

                is Fault.CorruptBytes -> {
                    val data = synchronized(lock) { objects[valid]?.bytes?.copyOf() } ?: return null
                    return fault.transform(data)
                }

                else -> throw SyncStorageException(
                    SyncStorageErrorKind.TRANSIENT,
                    "Injected GET fault on '$valid': $fault"
                )
            }
        }
        return synchronized(lock) { objects[valid]?.bytes?.copyOf() }
    }

    override suspend fun openStream(relativePath: String): InputStream? {
        val valid = SyncStoragePaths.validateObjectPath(relativePath)
        val fault = recordAndMatchFault(Operation.OPEN_STREAM, valid)
        observedServerDateMs = currentServerDate()
        if (fault != null) {
            when (fault) {
                Fault.NotFound -> return null

                is Fault.FailOperation -> throw SyncStorageException(fault.kind, fault.message)

                is Fault.TruncatedRead -> {
                    val data = synchronized(lock) { objects[valid]?.bytes?.copyOf() } ?: return null
                    val truncated = data.copyOf(minOf(fault.maxBytes, data.size))
                    return if (fault.throwOnEof) {
                        FailingAfterLimitInputStream(truncated, valid)
                    } else {
                        ByteArrayInputStream(truncated)
                    }
                }

                is Fault.CorruptBytes -> {
                    val data = synchronized(lock) { objects[valid]?.bytes?.copyOf() } ?: return null
                    return ByteArrayInputStream(fault.transform(data))
                }

                else -> throw SyncStorageException(
                    SyncStorageErrorKind.TRANSIENT,
                    "Injected openStream fault on '$valid': $fault"
                )
            }
        }
        val bytes = synchronized(lock) { objects[valid]?.bytes?.copyOf() } ?: return null
        return ByteArrayInputStream(bytes)
    }

    override suspend fun head(relativePath: String): RemoteObjectMeta? {
        val valid = SyncStoragePaths.validateObjectPath(relativePath)
        val fault = recordAndMatchFault(Operation.HEAD, valid)
        observedServerDateMs = currentServerDate()
        if (fault != null) {
            when (fault) {
                Fault.NotFound -> return null

                is Fault.FailOperation -> throw SyncStorageException(fault.kind, fault.message)

                else -> throw SyncStorageException(
                    SyncStorageErrorKind.TRANSIENT,
                    "Injected HEAD fault on '$valid': $fault"
                )
            }
        }
        return synchronized(lock) {
            val file = objects[valid]
            if (file != null) {
                RemoteObjectMeta(
                    name = valid.substringAfterLast('/'),
                    length = file.bytes.size.toLong(),
                    etag = file.etag,
                    lastModifiedEpochMs = file.lastModifiedEpochMs,
                    isCollection = false
                )
            } else if (valid in collections) {
                RemoteObjectMeta(
                    name = valid.substringAfterLast('/'),
                    length = 0L,
                    etag = null,
                    lastModifiedEpochMs = null,
                    isCollection = true
                )
            } else {
                null
            }
        }
    }

    override suspend fun put(relativePath: String, content: ByteArray, ifNoneMatch: Boolean): PutResult {
        val valid = SyncStoragePaths.validateObjectPath(relativePath)
        val fault = recordAndMatchFault(Operation.PUT, valid)
        observedServerDateMs = currentServerDate()
        if (fault != null) {
            when (fault) {
                is Fault.FailPut -> throw SyncStorageException(fault.kind, fault.message)

                is Fault.FailOperation -> throw SyncStorageException(fault.kind, fault.message)

                Fault.PreconditionFailed -> return PutResult.PreconditionFailed

                else -> throw SyncStorageException(
                    SyncStorageErrorKind.TRANSIENT,
                    "Injected PUT fault on '$valid': $fault"
                )
            }
        }
        if (readOnly) {
            throw SyncStorageException(SyncStorageErrorKind.READ_ONLY, "Storage is read-only")
        }
        return synchronized(lock) {
            if (ifNoneMatch && honorIfNoneMatch && valid in objects) {
                return@synchronized PutResult.PreconditionFailed
            }
            ensureParentCollectionsLocked(valid)
            val etag = nextEtagLocked()
            objects[valid] = StoredObject(
                bytes = content.copyOf(),
                etag = etag,
                lastModifiedEpochMs = clock.millis()
            )
            PutResult.Success(etag = etag)
        }
    }

    override suspend fun putStream(
        relativePath: String,
        contentLength: Long,
        openSource: () -> InputStream
    ): PutResult {
        val valid = SyncStoragePaths.validateObjectPath(relativePath)
        require(contentLength >= 0L) { "contentLength must be >= 0 (got $contentLength)" }
        val fault = recordAndMatchFault(Operation.PUT_STREAM, valid)
        observedServerDateMs = currentServerDate()
        if (fault != null) {
            when (fault) {
                is Fault.FailPut -> throw SyncStorageException(fault.kind, fault.message)

                is Fault.FailOperation -> throw SyncStorageException(fault.kind, fault.message)

                Fault.PreconditionFailed -> return PutResult.PreconditionFailed

                else -> throw SyncStorageException(
                    SyncStorageErrorKind.TRANSIENT,
                    "Injected PUT_STREAM fault on '$valid': $fault"
                )
            }
        }
        if (readOnly) {
            throw SyncStorageException(SyncStorageErrorKind.READ_ONLY, "Storage is read-only")
        }
        val bytes = openSource().use { it.readBytes() }
        require(bytes.size.toLong() == contentLength) {
            "Stream produced ${bytes.size} bytes, expected contentLength=$contentLength for '$valid'"
        }
        return synchronized(lock) {
            ensureParentCollectionsLocked(valid)
            val etag = nextEtagLocked()
            objects[valid] = StoredObject(
                bytes = bytes,
                etag = etag,
                lastModifiedEpochMs = clock.millis()
            )
            PutResult.Success(etag = etag)
        }
    }

    override suspend fun list(relativeCollection: String): List<RemoteObjectMeta> {
        val valid = SyncStoragePaths.validateCollectionPath(relativeCollection)
        val fault = recordAndMatchFault(Operation.LIST, valid)
        observedServerDateMs = currentServerDate()
        if (fault != null) {
            when (fault) {
                Fault.NotFound -> return emptyList()

                is Fault.FailOperation -> throw SyncStorageException(fault.kind, fault.message)

                else -> throw SyncStorageException(
                    SyncStorageErrorKind.TRANSIENT,
                    "Injected LIST fault on '$valid': $fault"
                )
            }
        }
        return synchronized(lock) {
            if (valid.isNotEmpty() && valid !in collections) {
                return@synchronized emptyList()
            }
            val prefix = if (valid.isEmpty()) "" else "$valid/"
            val children = LinkedHashMap<String, RemoteObjectMeta>()

            for (col in collections) {
                if (prefix.isNotEmpty() && !col.startsWith(prefix)) continue
                val remainder = col.removePrefix(prefix)
                if (remainder.isNotEmpty() && '/' !in remainder) {
                    children[remainder] = RemoteObjectMeta(
                        name = remainder,
                        length = 0L,
                        etag = null,
                        lastModifiedEpochMs = null,
                        isCollection = true
                    )
                }
            }
            for ((path, obj) in objects) {
                if (prefix.isNotEmpty() && !path.startsWith(prefix)) continue
                val remainder = path.removePrefix(prefix)
                if (remainder.isNotEmpty() && '/' !in remainder) {
                    children[remainder] = RemoteObjectMeta(
                        name = remainder,
                        length = obj.bytes.size.toLong(),
                        etag = obj.etag,
                        lastModifiedEpochMs = obj.lastModifiedEpochMs,
                        isCollection = false
                    )
                }
            }

            children.values.sortedBy { it.name }
        }
    }

    override suspend fun delete(relativePath: String) {
        val valid = SyncStoragePaths.validateObjectPath(relativePath)
        val fault = recordAndMatchFault(Operation.DELETE, valid)
        observedServerDateMs = currentServerDate()
        if (fault != null) {
            when (fault) {
                is Fault.FailOperation -> throw SyncStorageException(fault.kind, fault.message)

                else -> throw SyncStorageException(
                    SyncStorageErrorKind.TRANSIENT,
                    "Injected DELETE fault on '$valid': $fault"
                )
            }
        }
        if (readOnly) {
            throw SyncStorageException(SyncStorageErrorKind.READ_ONLY, "Storage is read-only")
        }
        synchronized(lock) {
            objects.remove(valid)
            val prefix = "$valid/"
            objects.keys.removeAll { it.startsWith(prefix) }
            collections.remove(valid)
            collections.removeAll { it.startsWith(prefix) }
        }
    }

    private fun recordAndMatchFault(operation: Operation, path: String): Fault? = synchronized(lock) {
        recordedOps += RecordedOperation(operation, path)
        val iterator = faultRules.iterator()
        while (iterator.hasNext()) {
            val rule = iterator.next()
            if (rule.operation != null && rule.operation != operation) continue
            if (!rule.pathMatcher(path)) continue
            if (rule.skipCalls > 0) {
                rule.skipCalls -= 1
                continue
            }
            rule.remainingCount -= 1
            if (rule.remainingCount <= 0) {
                iterator.remove()
            }
            return@synchronized rule.fault
        }
        null
    }

    private fun ensureParentCollectionsLocked(path: String) {
        var slash = path.indexOf('/')
        while (slash != -1) {
            collections += path.substring(0, slash)
            slash = path.indexOf('/', startIndex = slash + 1)
        }
    }

    private fun nextEtagLocked(): String = "\"etag-${nextEtagSeq++}\""

    private fun currentServerDate(): Long = serverDateOverrideEpochMs ?: clock.millis()

    private fun SyncStorageErrorKind.toProbeFailureReason(): SyncProbeFailureReason = when (this) {
        SyncStorageErrorKind.TRANSIENT -> SyncProbeFailureReason.NETWORK_ERROR
        SyncStorageErrorKind.AUTH_FAILED -> SyncProbeFailureReason.AUTH_FAILED
        SyncStorageErrorKind.HTTPS_REQUIRED -> SyncProbeFailureReason.HTTPS_REQUIRED
        SyncStorageErrorKind.REDIRECT_REJECTED -> SyncProbeFailureReason.REDIRECT_REJECTED
        SyncStorageErrorKind.RESPONSE_TOO_LARGE -> SyncProbeFailureReason.SERVER_ERROR
        SyncStorageErrorKind.MALFORMED_RESPONSE -> SyncProbeFailureReason.SERVER_ERROR
        SyncStorageErrorKind.READ_ONLY -> SyncProbeFailureReason.READ_ONLY
    }

    private class FailingAfterLimitInputStream(private val prefix: ByteArray, private val path: String) :
        InputStream() {
        private var offset = 0

        override fun read(): Int {
            if (offset >= prefix.size) {
                throw SyncStorageException(
                    SyncStorageErrorKind.TRANSIENT,
                    "Injected truncated stream failure on '$path' after ${prefix.size} bytes"
                )
            }
            return prefix[offset++].toInt() and 0xFF
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            if (offset >= prefix.size) {
                throw SyncStorageException(
                    SyncStorageErrorKind.TRANSIENT,
                    "Injected truncated stream failure on '$path' after ${prefix.size} bytes"
                )
            }
            val count = minOf(len, prefix.size - offset)
            System.arraycopy(prefix, offset, b, off, count)
            offset += count
            return count
        }
    }

    companion object {
        const val DEFAULT_EPOCH_MS = 1_700_000_000_000L
    }
}
