package fyi.morsel.data.sync

import fyi.morsel.data.TransactionRunner
import fyi.morsel.data.db.SyncBucketStateDao
import fyi.morsel.data.db.SyncBucketStateEntity
import fyi.morsel.data.db.SyncLocalStateDao
import fyi.morsel.data.db.SyncLocalStateEntity
import fyi.morsel.data.db.SyncOwnSegmentDao
import fyi.morsel.data.db.SyncOwnSegmentEntity
import fyi.morsel.data.db.SyncOwnSegmentStates
import fyi.morsel.data.db.SyncPeerDao
import fyi.morsel.data.db.SyncRecordDao
import java.security.SecureRandom
import java.time.Clock

data class SyncPublishResult(
    val published: Boolean,
    val manifestSeq: Long? = null,
    val publishedBuckets: Set<String> = emptySet(),
    val clearedUnchangedBuckets: Set<String> = emptySet(),
    val stillDirtyBuckets: Set<String> = emptySet(),
    val manifest: SyncDeviceManifest? = null
)

/**
 * Publishes dirty local buckets as encrypted `.mseg` segments and atomically announces them via a new
 * `.mdev` device manifest (specs/device-sync.md Section 7.5 step 6).
 *
 * Crash safety:
 * - Every new segment is recorded as `PENDING` in `sync_own_segments` before upload and uploaded before the
 *   manifest `PUT`, so a crash before the manifest `PUT` never exposes partial state to readers.
 * - `manifestSeq` is persisted before the manifest `PUT` so retries never reuse or roll back a sequence number.
 * - Post-commit bookkeeping clears `dirty` only for buckets whose current canonical `contentHash` still matches
 *   the sealed snapshot, so local edits made while uploads are in flight stay dirty for the next cycle.
 */
class SyncPublisher(
    private val syncRecordDao: SyncRecordDao,
    private val syncBucketStateDao: SyncBucketStateDao,
    private val syncOwnSegmentDao: SyncOwnSegmentDao,
    private val syncLocalStateDao: SyncLocalStateDao,
    private val syncPeerDao: SyncPeerDao,
    private val transactionRunner: TransactionRunner,
    private val clock: Clock = Clock.systemUTC(),
    private val segmentIdGenerator: () -> String = { generateRandomSegmentId() }
) {
    private data class SealedBucket(
        val bucket: String,
        val contentHash: String,
        val recordCount: Int,
        val segmentId: String,
        val ciphertext: ByteArray,
        val ciphertextSha256: String,
        val ciphertextLength: Long
    )

    private sealed interface DirtyBucketAction {
        data object Unchanged : DirtyBucketAction
        data object Emptied : DirtyBucketAction
        data class ReadyToSeal(
            val bucket: String,
            val contentHash: String,
            val canonicalBytes: ByteArray,
            val recordCount: Int
        ) : DirtyBucketAction
    }

    suspend fun publish(
        storage: SyncStorage,
        keys: SyncVaultKeys,
        deviceId: String,
        displayName: String,
        platform: String = SyncDeviceManifest.PLATFORM_ANDROID,
        status: SyncDeviceStatus = SyncDeviceStatus.ACTIVE,
        removedDevices: List<String> = emptyList(),
        forceManifestPublish: Boolean = false
    ): SyncPublishResult {
        SyncCrypto.requireCanonicalUuid(deviceId, "deviceId")
        val deviceHash = keys.computeDeviceHash(deviceId)
        val dirtyStates = syncBucketStateDao.getDirtyBuckets().sortedBy { it.bucket }

        val sealedBuckets = LinkedHashMap<String, SealedBucket>()
        val emptiedBuckets = LinkedHashSet<String>()
        val clearedUnchanged = LinkedHashSet<String>()

        // Step 1: For each dirty bucket, snapshot & compute canonical contentHash. Clear unchanged ones
        // atomically; seal & upload changed ones as PENDING segments.
        for (dirtyState in dirtyStates) {
            val bucket = dirtyState.bucket
            val action = transactionRunner.runInTransaction {
                val records = syncRecordDao.getRecordsByBucket(bucket).map { it.toDomain() }
                if (records.isEmpty()) {
                    return@runInTransaction DirtyBucketAction.Emptied
                }
                val segment = SyncBucketSegment(bucket = bucket, records = records)
                val canonicalBytes = segment.toCanonicalBytes()
                val contentHash = SyncBuckets.contentHash(canonicalBytes)
                val currentState = syncBucketStateDao.getBucket(bucket)
                if (currentState != null &&
                    currentState.publishedContentHash == contentHash &&
                    currentState.segmentId != null &&
                    currentState.ciphertextSha256 != null &&
                    currentState.ciphertextLength != null
                ) {
                    syncBucketStateDao.upsertBucket(
                        currentState.copy(
                            dirty = false,
                            contentHash = contentHash,
                            recordCount = records.size
                        )
                    )
                    DirtyBucketAction.Unchanged
                } else {
                    DirtyBucketAction.ReadyToSeal(
                        bucket = bucket,
                        contentHash = contentHash,
                        canonicalBytes = canonicalBytes,
                        recordCount = records.size
                    )
                }
            }

            when (action) {
                DirtyBucketAction.Unchanged -> {
                    clearedUnchanged += bucket
                }

                DirtyBucketAction.Emptied -> {
                    emptiedBuckets += bucket
                }

                is DirtyBucketAction.ReadyToSeal -> {
                    val segmentId = segmentIdGenerator()
                    val vaultRelPath = SyncStoragePaths.vaultRelativeSegmentPath(deviceHash, bucket, segmentId)
                    val remotePath = SyncStoragePaths.segmentPath(keys.vaultId, deviceHash, bucket, segmentId)
                    val gzipped = SyncWireCompression.gzip(action.canonicalBytes)
                    val (ciphertext, meta) = MsyncContainerCodec.encryptBytes(
                        keys = keys,
                        fileType = SyncFileType.SEGMENT,
                        relativePath = vaultRelPath,
                        plaintext = gzipped
                    )

                    // Record PENDING before upload so a crash after PUT leaves a GC-collectible record.
                    syncOwnSegmentDao.upsert(
                        SyncOwnSegmentEntity(
                            segmentId = segmentId,
                            bucket = bucket,
                            state = SyncOwnSegmentStates.PENDING,
                            changedAt = clock.millis()
                        )
                    )
                    storage.put(remotePath, ciphertext)

                    sealedBuckets[bucket] = SealedBucket(
                        bucket = bucket,
                        contentHash = action.contentHash,
                        recordCount = action.recordCount,
                        segmentId = segmentId,
                        ciphertext = ciphertext,
                        ciphertextSha256 = meta.ciphertextSha256,
                        ciphertextLength = meta.ciphertextLength
                    )
                }
            }
        }

        val currentLocalState = syncLocalStateDao.getState()
        val neverPublished = (currentLocalState?.nextManifestSeq ?: 1L) == 1L
        val shouldPublishManifest = sealedBuckets.isNotEmpty() ||
            emptiedBuckets.isNotEmpty() ||
            forceManifestPublish ||
            neverPublished ||
            status != SyncDeviceStatus.ACTIVE

        if (!shouldPublishManifest) {
            return SyncPublishResult(
                published = false,
                clearedUnchangedBuckets = clearedUnchanged
            )
        }

        // Step 2: Reserve next manifestSeq (persisted before PUT) and build the full manifest.
        val reservedSeq = transactionRunner.runInTransaction {
            val state = syncLocalStateDao.getState() ?: SyncLocalStateEntity()
            val seq = state.nextManifestSeq
            syncLocalStateDao.upsertState(state.copy(nextManifestSeq = seq + 1L))
            seq
        }

        val manifestBuckets = LinkedHashMap<String, SyncManifestBucketEntry>()
        for (existing in syncBucketStateDao.getAllBuckets().sortedBy { it.bucket }) {
            if (existing.bucket in sealedBuckets || existing.bucket in emptiedBuckets) continue
            val pubHash = existing.publishedContentHash ?: continue
            val segId = existing.segmentId ?: continue
            val sha = existing.ciphertextSha256 ?: continue
            val len = existing.ciphertextLength ?: continue
            if (existing.recordCount <= 0) continue
            manifestBuckets[existing.bucket] = SyncManifestBucketEntry(
                contentHash = pubHash,
                recordCount = existing.recordCount,
                segmentId = segId,
                ciphertextSha256 = sha,
                ciphertextLength = len
            )
        }
        for ((bucket, sealed) in sealedBuckets) {
            manifestBuckets[bucket] = SyncManifestBucketEntry(
                contentHash = sealed.contentHash,
                recordCount = sealed.recordCount,
                segmentId = sealed.segmentId,
                ciphertextSha256 = sealed.ciphertextSha256,
                ciphertextLength = sealed.ciphertextLength
            )
        }

        val coveredManifests = syncPeerDao.getAllPeers()
            .filter { it.deviceId != deviceId && it.mergedManifestSeq > 0L }
            .associate { it.deviceId to it.mergedManifestSeq }

        val manifest = SyncDeviceManifest(
            schemaVersion = SyncDeviceManifest.CURRENT_SCHEMA_VERSION,
            minWriterSchemaVersion = SyncDeviceManifest.CURRENT_SCHEMA_VERSION,
            deviceId = deviceId,
            displayName = displayName,
            platform = platform,
            status = status,
            manifestSeq = reservedSeq,
            publishedAtMs = clock.millis(),
            coveredManifests = coveredManifests,
            removedDevices = removedDevices,
            buckets = manifestBuckets
        )

        val manifestVaultRelPath = SyncStoragePaths.vaultRelativeManifestPath(deviceHash)
        val manifestRemotePath = SyncStoragePaths.deviceManifestPath(keys.vaultId, deviceHash)
        val manifestGzipped = SyncWireCompression.gzip(manifest.toCanonicalBytes())
        val (manifestCiphertext, _) = MsyncContainerCodec.encryptBytes(
            keys = keys,
            fileType = SyncFileType.MANIFEST,
            relativePath = manifestVaultRelPath,
            plaintext = manifestGzipped
        )
        storage.put(manifestRemotePath, manifestCiphertext)

        // Step 3: Post-commit bookkeeping in one Room transaction.
        val stillDirty = LinkedHashSet<String>()
        transactionRunner.runInTransaction {
            val commitTime = clock.millis()

            for ((bucket, sealed) in sealedBuckets) {
                for (oldLive in syncOwnSegmentDao.getByBucketAndState(bucket, SyncOwnSegmentStates.LIVE)) {
                    if (oldLive.segmentId != sealed.segmentId) {
                        syncOwnSegmentDao.updateState(
                            segmentId = oldLive.segmentId,
                            state = SyncOwnSegmentStates.RETIRED,
                            changedAt = commitTime
                        )
                    }
                }
                syncOwnSegmentDao.updateState(
                    segmentId = sealed.segmentId,
                    state = SyncOwnSegmentStates.LIVE,
                    changedAt = commitTime
                )

                // Re-check current records in this bucket so edits made during upload stay dirty.
                val currentRecords = syncRecordDao.getRecordsByBucket(bucket).map { it.toDomain() }
                val currentHash = if (currentRecords.isEmpty()) {
                    null
                } else {
                    SyncBucketSegment(bucket = bucket, records = currentRecords).contentHash()
                }
                val dirtyNow = currentHash != sealed.contentHash
                if (dirtyNow) {
                    stillDirty += bucket
                }
                syncBucketStateDao.upsertBucket(
                    SyncBucketStateEntity(
                        bucket = bucket,
                        dirty = dirtyNow,
                        contentHash = currentHash,
                        publishedContentHash = sealed.contentHash,
                        segmentId = sealed.segmentId,
                        ciphertextSha256 = sealed.ciphertextSha256,
                        ciphertextLength = sealed.ciphertextLength,
                        recordCount = sealed.recordCount
                    )
                )
            }

            for (bucket in emptiedBuckets) {
                for (oldLive in syncOwnSegmentDao.getByBucketAndState(bucket, SyncOwnSegmentStates.LIVE)) {
                    syncOwnSegmentDao.updateState(
                        segmentId = oldLive.segmentId,
                        state = SyncOwnSegmentStates.RETIRED,
                        changedAt = commitTime
                    )
                }
                val currentRecords = syncRecordDao.getRecordsByBucket(bucket).map { it.toDomain() }
                val dirtyNow = currentRecords.isNotEmpty()
                if (dirtyNow) {
                    stillDirty += bucket
                }
                syncBucketStateDao.upsertBucket(
                    SyncBucketStateEntity(
                        bucket = bucket,
                        dirty = dirtyNow,
                        contentHash = if (dirtyNow) {
                            SyncBucketSegment(bucket = bucket, records = currentRecords).contentHash()
                        } else {
                            null
                        },
                        publishedContentHash = null,
                        segmentId = null,
                        ciphertextSha256 = null,
                        ciphertextLength = null,
                        recordCount = 0
                    )
                )
            }
        }

        return SyncPublishResult(
            published = true,
            manifestSeq = reservedSeq,
            publishedBuckets = sealedBuckets.keys.toSet(),
            clearedUnchangedBuckets = clearedUnchanged,
            stillDirtyBuckets = stillDirty,
            manifest = manifest
        )
    }

    companion object {
        private val secureRandom = SecureRandom()

        fun generateRandomSegmentId(): String {
            val bytes = ByteArray(16)
            secureRandom.nextBytes(bytes)
            return SyncCrypto.encodeHex(bytes)
        }
    }
}
