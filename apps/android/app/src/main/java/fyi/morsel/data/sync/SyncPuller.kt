package fyi.morsel.data.sync

import fyi.morsel.data.TransactionRunner
import fyi.morsel.data.db.SyncBlobQueueDao
import fyi.morsel.data.db.SyncBlobQueueEntity
import fyi.morsel.data.db.SyncBucketStateDao
import fyi.morsel.data.db.SyncBucketStateEntity
import fyi.morsel.data.db.SyncPeerBucketEntity
import fyi.morsel.data.db.SyncPeerDao
import fyi.morsel.data.db.SyncPeerEntity
import fyi.morsel.data.db.SyncRecordDao
import java.io.IOException
import java.time.Clock

object SyncPeerStatuses {
    const val ACTIVE = "ACTIVE"
    const val LEFT = "LEFT"
    const val REMOVED = "REMOVED"
}

/**
 * Tracks repeated complete-length authentication failures on mutable paths (`.mdev`, `.mblob`) so a
 * torn read on a non-atomic WebDAV server is retried and only escalated to an integrity error after
 * persisting across 3 attempts spanning at least 1 hour (specs/device-sync.md Section 4.3).
 */
class SyncTornReadTracker {
    private data class FailureRecord(val firstFailureEpochMs: Long, val attemptCount: Int)

    private val lock = Any()
    private val failures = LinkedHashMap<String, FailureRecord>()

    /** Records a complete-length auth failure at [nowEpochMs] and returns `true` if it should escalate. */
    fun recordFailure(path: String, nowEpochMs: Long): Boolean = synchronized(lock) {
        val current = failures[path]
        val updated = if (current == null) {
            FailureRecord(firstFailureEpochMs = nowEpochMs, attemptCount = 1)
        } else {
            FailureRecord(
                firstFailureEpochMs = minOf(current.firstFailureEpochMs, nowEpochMs),
                attemptCount = current.attemptCount + 1
            )
        }
        failures[path] = updated
        SyncContainerFailureKind.TORN_OR_INTEGRITY.shouldSurfaceIntegrityError(
            attemptCount = updated.attemptCount,
            elapsedMs = (nowEpochMs - updated.firstFailureEpochMs).coerceAtLeast(0L)
        )
    }

    fun clear(path: String) {
        synchronized(lock) {
            failures.remove(path)
        }
    }

    fun clearAll() {
        synchronized(lock) {
            failures.clear()
        }
    }
}

data class SyncPullIssue(val path: String, val message: String)

data class SyncPullResult(
    val discoveredPeerDeviceIds: Set<String> = emptySet(),
    val activePeerManifests: Map<String, SyncDeviceManifest> = emptyMap(),
    val downloadedManifestCount: Int = 0,
    val skippedManifestCount: Int = 0,
    val downloadedSegmentCount: Int = 0,
    val skippedBucketCount: Int = 0,
    val mergedRecordCount: Int = 0,
    val dirtyBucketsFromMerge: Set<String> = emptySet(),
    val coveredManifestsChanged: Boolean = false,
    val removedByPeer: Boolean = false,
    val readOnlyRequired: Boolean = false,
    val hasUnsupportedRecords: Boolean = false,
    val remoteClockAheadWarning: Boolean = false,
    val removedPhotoFileNames: Set<String> = emptySet(),
    val rollbackWarnings: List<SyncPullIssue> = emptyList(),
    val integrityErrors: List<SyncPullIssue> = emptyList(),
    val transientErrors: List<SyncPullIssue> = emptyList()
) {
    val allActivePeersFullyMerged: Boolean
        get() = integrityErrors.isEmpty() && transientErrors.isEmpty() && rollbackWarnings.isEmpty()
}

/**
 * Discovers peer manifests, verifies authorship and `manifestSeq` monotonicity, enforces `removedDevices`
 * and `minWriterSchemaVersion`, downloads only changed buckets, verifies segment integrity, and atomically
 * merges + projects each segment in one Room transaction (specs/device-sync.md Section 7.5 steps 3–4).
 */
class SyncPuller(
    private val syncRecordDao: SyncRecordDao,
    private val syncBucketStateDao: SyncBucketStateDao,
    private val syncPeerDao: SyncPeerDao,
    private val syncBlobQueueDao: SyncBlobQueueDao,
    private val hlcClock: PersistentHlcClock,
    private val projector: SyncProjector,
    private val transactionRunner: TransactionRunner,
    private val clock: Clock = Clock.systemUTC(),
    private val tornReadTracker: SyncTornReadTracker = SyncTornReadTracker(),
    private val onPhotoFilesRemoved: (Set<String>) -> Unit = {},
    private val onDataProjected: () -> Unit = {}
) {
    private sealed interface ManifestFetchOutcome {
        data class Loaded(val manifest: SyncDeviceManifest, val cacheTag: String?) : ManifestFetchOutcome
        data object SkippedUnchanged : ManifestFetchOutcome
        data class Transient(val issue: SyncPullIssue) : ManifestFetchOutcome
        data class Integrity(val issue: SyncPullIssue) : ManifestFetchOutcome
    }

    private sealed interface SegmentFetchOutcome {
        data class Loaded(val segment: SyncBucketSegment) : SegmentFetchOutcome
        data class Transient(val issue: SyncPullIssue) : SegmentFetchOutcome
        data class Integrity(val issue: SyncPullIssue) : SegmentFetchOutcome
    }

    suspend fun pull(
        storage: SyncStorage,
        keys: SyncVaultKeys,
        selfDeviceId: String,
        maxSupportedSchemaVersion: Int = SyncDeviceManifest.CURRENT_SCHEMA_VERSION,
        alwaysLoadActiveManifests: Boolean = false,
        skipProjection: Boolean = false
    ): SyncPullResult {
        SyncCrypto.requireCanonicalUuid(selfDeviceId, "selfDeviceId")
        val selfDeviceHash = keys.computeDeviceHash(selfDeviceId)
        val devicesCollection = SyncStoragePaths.devicesCollection(keys.vaultId)
        val entries = storage.list(devicesCollection)

        val existingPeersByHash = syncPeerDao.getAllPeers().associateBy { it.deviceHash }

        val discoveredPeerIds = LinkedHashSet<String>()
        val activePeerManifests = LinkedHashMap<String, SyncDeviceManifest>()
        val manifestsToMerge = ArrayList<Pair<SyncDeviceManifest, String?>>()
        var downloadedManifests = 0
        var skippedManifests = 0
        var downloadedSegments = 0
        var skippedBuckets = 0
        var mergedRecords = 0
        val dirtyBuckets = LinkedHashSet<String>()
        var coveredManifestsChanged = false
        var removedByPeer = false
        var hasUnsupportedRecords = false
        var remoteClockAhead = false
        val removedPhotoFileNames = LinkedHashSet<String>()
        val rollbackWarnings = ArrayList<SyncPullIssue>()
        val integrityErrors = ArrayList<SyncPullIssue>()
        val transientErrors = ArrayList<SyncPullIssue>()

        // Step 3: Discover peer manifests.
        for (entry in entries.sortedBy { it.name }) {
            if (entry.isCollection) continue
            if (SyncStoragePaths.isHiddenOrTemporaryName(entry.name)) continue
            val match = MANIFEST_FILENAME_REGEX.matchEntire(entry.name) ?: continue
            val fileDeviceHash = match.groupValues[1]
            if (fileDeviceHash == selfDeviceHash) continue

            val existingPeer = existingPeersByHash[fileDeviceHash]
            val cacheTag = computeManifestCacheTag(entry)
            val canSkip = !alwaysLoadActiveManifests &&
                existingPeer != null &&
                cacheTag != null &&
                existingPeer.manifestEtag == cacheTag &&
                existingPeer.mergedManifestSeq >= existingPeer.maxManifestSeq

            if (canSkip) {
                skippedManifests += 1
                discoveredPeerIds += existingPeer.deviceId
                continue
            }

            val remotePath = SyncStoragePaths.deviceManifestPath(keys.vaultId, fileDeviceHash)
            val vaultRelPath = SyncStoragePaths.vaultRelativeManifestPath(fileDeviceHash)
            when (
                val fetched = fetchAndVerifyManifest(
                    storage,
                    keys,
                    remotePath,
                    vaultRelPath,
                    fileDeviceHash,
                    cacheTag
                )
            ) {
                ManifestFetchOutcome.SkippedUnchanged -> {
                    skippedManifests += 1
                }

                is ManifestFetchOutcome.Transient -> {
                    transientErrors += fetched.issue
                }

                is ManifestFetchOutcome.Integrity -> {
                    integrityErrors += fetched.issue
                }

                is ManifestFetchOutcome.Loaded -> {
                    downloadedManifests += 1
                    val manifest = fetched.manifest
                    if (manifest.deviceId == selfDeviceId) {
                        integrityErrors += SyncPullIssue(
                            path = remotePath,
                            message = "Peer manifest at '$remotePath' claims self deviceId"
                        )
                        continue
                    }

                    val priorPeer = syncPeerDao.getPeer(manifest.deviceId)
                    if (priorPeer != null && manifest.manifestSeq < priorPeer.maxManifestSeq) {
                        rollbackWarnings += SyncPullIssue(
                            path = remotePath,
                            message = "Manifest rollback detected for peer ${manifest.deviceId}: " +
                                "saw seq ${manifest.manifestSeq} < max ${priorPeer.maxManifestSeq}"
                        )
                        continue
                    }

                    discoveredPeerIds += manifest.deviceId
                    if (manifest.status == SyncDeviceStatus.ACTIVE) {
                        activePeerManifests[manifest.deviceId] = manifest
                        if (selfDeviceId in manifest.removedDevices) {
                            removedByPeer = true
                        }
                    }

                    val now = clock.millis()
                    val effectiveStatus = if (priorPeer?.status == SyncPeerStatuses.REMOVED) {
                        SyncPeerStatuses.REMOVED
                    } else {
                        manifest.status.name
                    }
                    syncPeerDao.upsertPeer(
                        SyncPeerEntity(
                            deviceId = manifest.deviceId,
                            deviceHash = fileDeviceHash,
                            displayName = manifest.displayName,
                            platform = manifest.platform,
                            status = effectiveStatus,
                            maxManifestSeq = manifest.manifestSeq,
                            mergedManifestSeq = priorPeer?.mergedManifestSeq ?: 0L,
                            // Keep previous manifestEtag until all buckets of this manifest finish merging,
                            // so an interrupted pull retries cleanly on the next cycle.
                            manifestEtag = priorPeer?.manifestEtag,
                            minWriterSchemaVersion = manifest.minWriterSchemaVersion,
                            lastSeenAt = now
                        )
                    )

                    val alreadyFullyMerged = priorPeer != null &&
                        priorPeer.mergedManifestSeq >= manifest.manifestSeq &&
                        priorPeer.manifestEtag == fetched.cacheTag
                    if (!alreadyFullyMerged) {
                        manifestsToMerge += manifest to fetched.cacheTag
                    }
                }
            }
        }

        // Enforce minWriterSchemaVersion across all known ACTIVE peers (Section 4.4) and collect
        // all deviceIds marked removed by any ACTIVE peer (for departed-peer coveredManifests tracking).
        val removedByAnyActivePeer = activePeerManifests.values
            .flatMap { it.removedDevices }
            .toSet()
        val maxActiveMinWriterVersion = syncPeerDao.getAllPeers()
            .filter { it.status == SyncDeviceStatus.ACTIVE.name }
            .maxOfOrNull { it.minWriterSchemaVersion }
            ?: SyncDeviceManifest.CURRENT_SCHEMA_VERSION
        val readOnlyRequired = maxActiveMinWriterVersion > maxSupportedSchemaVersion

        // Step 4: Pull & merge changed buckets (one Room transaction per segment).
        for ((manifest, cacheTag) in manifestsToMerge.sortedBy { it.first.deviceId }) {
            val peerId = manifest.deviceId
            val peerDeviceHash = keys.computeDeviceHash(peerId)
            var allBucketsSucceeded = true

            for ((bucket, bucketEntry) in manifest.buckets.entries.sortedBy { it.key }) {
                val localState = syncBucketStateDao.getBucket(bucket)
                val peerBucket = syncPeerDao.getPeerBucket(peerId, bucket)

                if (peerBucket != null && peerBucket.contentHash == bucketEntry.contentHash) {
                    skippedBuckets += 1
                    continue
                }
                if (localState != null && localState.contentHash == bucketEntry.contentHash) {
                    syncPeerDao.upsertPeerBucket(
                        SyncPeerBucketEntity(
                            deviceId = peerId,
                            bucket = bucket,
                            contentHash = bucketEntry.contentHash
                        )
                    )
                    skippedBuckets += 1
                    continue
                }

                val remotePath = SyncStoragePaths.segmentPath(
                    vaultId = keys.vaultId,
                    deviceHash = peerDeviceHash,
                    bucket = bucket,
                    segmentId = bucketEntry.segmentId
                )
                val vaultRelPath = SyncStoragePaths.vaultRelativeSegmentPath(
                    deviceHash = peerDeviceHash,
                    bucket = bucket,
                    segmentId = bucketEntry.segmentId
                )

                when (
                    val fetched = fetchAndVerifySegment(
                        storage,
                        keys,
                        remotePath,
                        vaultRelPath,
                        bucket,
                        bucketEntry
                    )
                ) {
                    is SegmentFetchOutcome.Transient -> {
                        allBucketsSucceeded = false
                        transientErrors += fetched.issue
                    }

                    is SegmentFetchOutcome.Integrity -> {
                        allBucketsSucceeded = false
                        integrityErrors += fetched.issue
                    }

                    is SegmentFetchOutcome.Loaded -> {
                        downloadedSegments += 1
                        val outcome = applySegmentInTransaction(
                            peerId = peerId,
                            bucket = bucket,
                            bucketEntry = bucketEntry,
                            segment = fetched.segment,
                            serverAdjustedNowMs = storage.lastServerDateEpochMs ?: clock.millis(),
                            skipProjection = skipProjection
                        )
                        mergedRecords += outcome.changedRecordCount
                        if (outcome.bucketMarkedDirty) {
                            dirtyBuckets += bucket
                        }
                        if (outcome.hasUnsupportedRecords) {
                            hasUnsupportedRecords = true
                        }
                        if (outcome.remoteClockAhead) {
                            remoteClockAhead = true
                        }
                        removedPhotoFileNames += outcome.removedPhotoFileNames
                    }
                }
            }

            if (allBucketsSucceeded) {
                val latestPeer = syncPeerDao.getPeer(peerId)
                if (latestPeer != null) {
                    val prevMerged = latestPeer.mergedManifestSeq
                    val newMerged = maxOf(prevMerged, manifest.manifestSeq)
                    // Only force a manifest-only republish for departed peers (LEFT or removed) whose
                    // coveredManifests coverage gates GC; active-peer acks ride along with normal publishes
                    // so two active devices never ping-pong empty manifests forever.
                    val isDepartedPeer = manifest.status == SyncDeviceStatus.LEFT ||
                        latestPeer.status == SyncPeerStatuses.REMOVED ||
                        peerId in removedByAnyActivePeer
                    if (newMerged > prevMerged && isDepartedPeer) {
                        coveredManifestsChanged = true
                    }
                    syncPeerDao.upsertPeer(
                        latestPeer.copy(
                            mergedManifestSeq = newMerged,
                            manifestEtag = cacheTag
                        )
                    )
                }
            }
        }

        // Post-commit side effects (outside Room transactions).
        if (!skipProjection) {
            if (removedPhotoFileNames.isNotEmpty()) {
                onPhotoFilesRemoved(removedPhotoFileNames)
            }
            if (mergedRecords > 0) {
                onDataProjected()
            }
        }

        return SyncPullResult(
            discoveredPeerDeviceIds = discoveredPeerIds,
            activePeerManifests = activePeerManifests,
            downloadedManifestCount = downloadedManifests,
            skippedManifestCount = skippedManifests,
            downloadedSegmentCount = downloadedSegments,
            skippedBucketCount = skippedBuckets,
            mergedRecordCount = mergedRecords,
            dirtyBucketsFromMerge = dirtyBuckets,
            coveredManifestsChanged = coveredManifestsChanged,
            removedByPeer = removedByPeer,
            readOnlyRequired = readOnlyRequired,
            hasUnsupportedRecords = hasUnsupportedRecords,
            remoteClockAheadWarning = remoteClockAhead,
            removedPhotoFileNames = removedPhotoFileNames,
            rollbackWarnings = rollbackWarnings,
            integrityErrors = integrityErrors,
            transientErrors = transientErrors
        )
    }

    private data class SegmentApplyOutcome(
        val changedRecordCount: Int,
        val bucketMarkedDirty: Boolean,
        val hasUnsupportedRecords: Boolean,
        val remoteClockAhead: Boolean,
        val removedPhotoFileNames: Set<String>
    )

    private suspend fun applySegmentInTransaction(
        peerId: String,
        bucket: String,
        bucketEntry: SyncManifestBucketEntry,
        segment: SyncBucketSegment,
        serverAdjustedNowMs: Long,
        skipProjection: Boolean
    ): SegmentApplyOutcome = transactionRunner.runInTransaction {
        val observedHlcs = ArrayList<Hlc>()
        val changedKeys = LinkedHashSet<Pair<String, String>>()

        for (remoteRecord in segment.canonicalRecords) {
            for (register in remoteRecord.groups.values) {
                observedHlcs += Hlc.parse(register.hlc)
            }
            val existing = syncRecordDao.getRecord(remoteRecord.entityType, remoteRecord.entityKey)?.toDomain()
            val (merged, changed) = SyncRecordMerger.mergeInto(existing, remoteRecord)
            if (changed) {
                syncRecordDao.upsertRecord(merged.toEntity())
                changedKeys += merged.entityType to merged.entityKey
            }
        }

        var projectionResult = SyncProjectionResult()
        if (!skipProjection && changedKeys.isNotEmpty()) {
            val orderedKeys = changedKeys.sortedBy { (type, _) -> projectionOrder(type) }
            projectionResult = projector.projectKeys(orderedKeys)

            for (pending in projectionResult.pendingPhotoDownloads) {
                syncBlobQueueDao.insertIfAbsent(
                    SyncBlobQueueEntity(
                        blobId = pending.blobId,
                        photoUuid = pending.photoUuid,
                        direction = SyncBlobDirections.DOWNLOAD,
                        state = SyncBlobStates.PENDING
                    )
                )
            }
        }

        if (observedHlcs.isNotEmpty()) {
            hlcClock.observeRemote(observedHlcs)
        }
        val maxRemoteWallMs = observedHlcs.maxOfOrNull { it.wallMs }
        val remoteClockAhead = HlcClockWarnings.evaluate(
            localNowMs = clock.millis(),
            serverNowMs = serverAdjustedNowMs,
            maxObservedRemoteWallMs = maxRemoteWallMs
        ).peerClockAhead

        syncPeerDao.upsertPeerBucket(
            SyncPeerBucketEntity(
                deviceId = peerId,
                bucket = bucket,
                contentHash = bucketEntry.contentHash
            )
        )

        var bucketMarkedDirty = false
        if (changedKeys.isNotEmpty()) {
            val allBucketRecords = syncRecordDao.getRecordsByBucket(bucket).map { it.toDomain() }
            val newLocalHash = if (allBucketRecords.isEmpty()) {
                null
            } else {
                SyncBucketSegment(bucket = bucket, records = allBucketRecords).contentHash()
            }
            val existingState = syncBucketStateDao.getBucket(bucket)
            val dirtyNow = newLocalHash != existingState?.publishedContentHash
            bucketMarkedDirty = dirtyNow
            syncBucketStateDao.upsertBucket(
                existingState?.copy(
                    dirty = dirtyNow,
                    contentHash = newLocalHash,
                    recordCount = allBucketRecords.size
                ) ?: SyncBucketStateEntity(
                    bucket = bucket,
                    dirty = dirtyNow,
                    contentHash = newLocalHash,
                    recordCount = allBucketRecords.size
                )
            )
        }

        SegmentApplyOutcome(
            changedRecordCount = changedKeys.size,
            bucketMarkedDirty = bucketMarkedDirty,
            hasUnsupportedRecords = projectionResult.hasUnsupportedRecords,
            remoteClockAhead = remoteClockAhead,
            removedPhotoFileNames = projectionResult.removedPhotoFileNames
        )
    }

    private suspend fun fetchAndVerifyManifest(
        storage: SyncStorage,
        keys: SyncVaultKeys,
        remotePath: String,
        vaultRelPath: String,
        expectedDeviceHash: String,
        cacheTag: String?
    ): ManifestFetchOutcome {
        val ciphertext = try {
            storage.get(remotePath)
        } catch (e: SyncStorageException) {
            return ManifestFetchOutcome.Transient(SyncPullIssue(remotePath, e.message ?: "Storage error"))
        } catch (e: IOException) {
            return ManifestFetchOutcome.Transient(SyncPullIssue(remotePath, e.message ?: "I/O error"))
        } ?: return ManifestFetchOutcome.Transient(
            SyncPullIssue(remotePath, "Manifest disappeared (404) during discovery")
        )

        val gzipped = try {
            MsyncContainerCodec.decryptBytes(
                keys = keys,
                fileType = SyncFileType.MANIFEST,
                relativePath = vaultRelPath,
                ciphertext = ciphertext
            ).first
        } catch (e: SyncContainerException) {
            return when (e.kind) {
                SyncContainerFailureKind.TRANSIENT ->
                    ManifestFetchOutcome.Transient(SyncPullIssue(remotePath, e.message ?: "Short read"))

                SyncContainerFailureKind.TORN_OR_INTEGRITY -> {
                    val escalate = tornReadTracker.recordFailure(remotePath, clock.millis())
                    val issue = SyncPullIssue(remotePath, e.message ?: "Manifest authentication failed")
                    if (escalate) ManifestFetchOutcome.Integrity(issue) else ManifestFetchOutcome.Transient(issue)
                }

                SyncContainerFailureKind.INTEGRITY ->
                    ManifestFetchOutcome.Integrity(SyncPullIssue(remotePath, e.message ?: "Manifest integrity error"))
            }
        }

        val manifest = try {
            val canonical = SyncWireCompression.gunzip(gzipped, SyncWireCompression.MAX_MANIFEST_UNCOMPRESSED_BYTES)
            SyncDeviceManifest.fromCanonicalBytes(canonical)
        } catch (e: IOException) {
            return ManifestFetchOutcome.Integrity(SyncPullIssue(remotePath, "Corrupt manifest GZIP: ${e.message}"))
        } catch (e: IllegalArgumentException) {
            return ManifestFetchOutcome.Integrity(SyncPullIssue(remotePath, "Malformed manifest JSON: ${e.message}"))
        }

        // Section 4.4 Authorship check: deviceHash(deviceId) MUST equal filename.
        val actualDeviceHash = keys.computeDeviceHash(manifest.deviceId)
        if (actualDeviceHash != expectedDeviceHash) {
            return ManifestFetchOutcome.Integrity(
                SyncPullIssue(
                    path = remotePath,
                    message = "Manifest authorship mismatch: expected hash $expectedDeviceHash, " +
                        "deviceId ${manifest.deviceId} hashed to $actualDeviceHash"
                )
            )
        }

        tornReadTracker.clear(remotePath)
        return ManifestFetchOutcome.Loaded(manifest = manifest, cacheTag = cacheTag)
    }

    private suspend fun fetchAndVerifySegment(
        storage: SyncStorage,
        keys: SyncVaultKeys,
        remotePath: String,
        vaultRelPath: String,
        expectedBucket: String,
        bucketEntry: SyncManifestBucketEntry
    ): SegmentFetchOutcome {
        val ciphertext = try {
            storage.get(remotePath)
        } catch (e: SyncStorageException) {
            return SegmentFetchOutcome.Transient(SyncPullIssue(remotePath, e.message ?: "Storage error"))
        } catch (e: IOException) {
            return SegmentFetchOutcome.Transient(SyncPullIssue(remotePath, e.message ?: "I/O error"))
        } ?: return SegmentFetchOutcome.Transient(
            SyncPullIssue(remotePath, "Segment not found (404); owner may have republished")
        )

        val gzipped = try {
            MsyncContainerCodec.decryptBytes(
                keys = keys,
                fileType = SyncFileType.SEGMENT,
                relativePath = vaultRelPath,
                ciphertext = ciphertext,
                expectedCiphertextLength = bucketEntry.ciphertextLength,
                expectedCiphertextSha256 = bucketEntry.ciphertextSha256
            ).first
        } catch (e: SyncContainerException) {
            return when (e.kind) {
                SyncContainerFailureKind.TRANSIENT ->
                    SegmentFetchOutcome.Transient(SyncPullIssue(remotePath, e.message ?: "Truncated segment download"))

                SyncContainerFailureKind.TORN_OR_INTEGRITY,
                SyncContainerFailureKind.INTEGRITY ->
                    SegmentFetchOutcome.Integrity(SyncPullIssue(remotePath, e.message ?: "Segment integrity error"))
            }
        }

        val canonical = try {
            SyncWireCompression.gunzip(gzipped, SyncWireCompression.MAX_SEGMENT_UNCOMPRESSED_BYTES)
        } catch (e: IOException) {
            return SegmentFetchOutcome.Integrity(SyncPullIssue(remotePath, "Corrupt segment GZIP: ${e.message}"))
        }

        val actualContentHash = SyncBuckets.contentHash(canonical)
        if (actualContentHash != bucketEntry.contentHash) {
            return SegmentFetchOutcome.Integrity(
                SyncPullIssue(
                    path = remotePath,
                    message = "Segment contentHash mismatch: expected ${bucketEntry.contentHash}, " +
                        "got $actualContentHash"
                )
            )
        }

        val segment = try {
            SyncBucketSegment.fromCanonicalBytes(canonical)
        } catch (e: IllegalArgumentException) {
            return SegmentFetchOutcome.Integrity(SyncPullIssue(remotePath, "Invalid segment payload: ${e.message}"))
        }

        if (segment.bucket != expectedBucket) {
            return SegmentFetchOutcome.Integrity(
                SyncPullIssue(
                    path = remotePath,
                    message = "Segment bucket '${segment.bucket}' does not match manifest bucket '$expectedBucket'"
                )
            )
        }
        if (segment.canonicalRecords.size != bucketEntry.recordCount) {
            return SegmentFetchOutcome.Integrity(
                SyncPullIssue(
                    path = remotePath,
                    message = "Segment recordCount ${segment.canonicalRecords.size} != " +
                        "manifest ${bucketEntry.recordCount}"
                )
            )
        }

        return SegmentFetchOutcome.Loaded(segment)
    }

    private fun computeManifestCacheTag(meta: RemoteObjectMeta): String? = when {
        meta.etag != null -> "etag:${meta.etag}"
        meta.lastModifiedEpochMs != null -> "lm:${meta.lastModifiedEpochMs}:len:${meta.length}"
        else -> null
    }

    private fun projectionOrder(entityType: String): Int = when (SyncEntityType.fromWireName(entityType)) {
        SyncEntityType.SAVED_PLACE,
        SyncEntityType.SAVED_MEAL,
        SyncEntityType.GOAL,
        SyncEntityType.PHRASE_PLATE_OVERRIDE -> 0

        SyncEntityType.ENTRY -> 1

        SyncEntityType.ITEM -> 2

        SyncEntityType.ITEM_PHOTO -> 3

        SyncEntityType.PLANNED_ENTRY -> 4

        SyncEntityType.ITEM_PLATE_OVERRIDE -> 5

        null -> 6
    }

    companion object {
        private val MANIFEST_FILENAME_REGEX = Regex("^([0-9a-f]{32})\\.mdev$")
    }
}
