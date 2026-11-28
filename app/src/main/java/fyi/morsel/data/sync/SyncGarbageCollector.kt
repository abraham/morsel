package fyi.morsel.data.sync

import fyi.morsel.data.db.SyncBlobQueueDao
import fyi.morsel.data.db.SyncOwnSegmentDao
import fyi.morsel.data.db.SyncOwnSegmentStates
import fyi.morsel.data.db.SyncPeerDao
import fyi.morsel.data.db.SyncRecordDao
import java.io.IOException
import java.time.Clock

data class SyncGcResult(
    val deletedOwnSegmentsCount: Int = 0,
    val deletedStrayOwnSegmentsCount: Int = 0,
    val deletedDepartedDevices: Set<String> = emptySet(),
    val deletedBlobs: Set<String> = emptySet(),
    val ranWeeklyStraySweep: Boolean = false,
    val ranDailyGc: Boolean = false
)

/**
 * Implements the three conservative, idempotent remote garbage-collection rules from
 * specs/device-sync.md Section 7.7:
 * 1. **Own segments (every cycle + weekly stray sweep):** deletes own `RETIRED` or orphaned `PENDING`
 *    segments older than `24 hours`, plus unrecorded remote strays older than `24 hours` once per week.
 * 2. **Departed devices (at most daily):** deletes a `LEFT` or removed peer's segment collection and `.mdev`
 *    once EVERY `ACTIVE` manifest's `coveredManifests[peer]` is at least that peer's latest `manifestSeq`.
 * 3. **Photo blobs (at most daily):** after merging every `ACTIVE` peer's latest manifest in this cycle,
 *    deletes `blobs/<xx>/<blobId>.mblob` only if its `getlastmodified` is `> 7 days` old AND either no
 *    `ITEM_PHOTO` record references it, or every referencing `ITEM_PHOTO` is hidden by a deletion whose
 *    HLC wall time is `> 30 days` old.
 */
class SyncGarbageCollector(
    private val syncOwnSegmentDao: SyncOwnSegmentDao,
    private val syncPeerDao: SyncPeerDao,
    private val syncRecordDao: SyncRecordDao,
    private val syncBlobQueueDao: SyncBlobQueueDao,
    private val preferencesStore: SyncPreferencesStore,
    private val clock: Clock = Clock.systemUTC()
) {
    suspend fun collect(
        storage: SyncStorage,
        keys: SyncVaultKeys,
        selfDeviceId: String,
        pullSucceededForAllPeers: Boolean = true,
        readOnlyMode: Boolean = false
    ): SyncGcResult {
        SyncCrypto.requireCanonicalUuid(selfDeviceId, "selfDeviceId")
        val selfDeviceHash = keys.computeDeviceHash(selfDeviceId)
        val localNowMs = clock.millis()
        val prefs = preferencesStore.getPreferences()

        // Rule 1a: Own recorded RETIRED and orphaned PENDING segments older than 24 hours (every cycle).
        val deletedOwn = collectRecordedOwnSegments(storage, keys, selfDeviceHash, localNowMs)

        // Rule 1b: Weekly PROPFIND stray sweep of own segment collection (> 24 hours old).
        val shouldRunWeeklySweep = prefs.lastWeeklyStraySweepAtMs == null ||
            (localNowMs - prefs.lastWeeklyStraySweepAtMs) >= WEEKLY_STRAY_SWEEP_INTERVAL_MS
        var deletedStrays = 0
        var ranWeekly = false
        if (shouldRunWeeklySweep) {
            deletedStrays = collectStrayOwnSegments(storage, keys, selfDeviceHash, localNowMs)
            preferencesStore.setLastWeeklyStraySweepAtMs(localNowMs)
            ranWeekly = true
        }

        // Rules 2 & 3 run at most daily and never in read-only mode.
        val shouldRunDaily = !readOnlyMode &&
            (prefs.lastDailyGcAtMs == null || (localNowMs - prefs.lastDailyGcAtMs) >= DAILY_GC_INTERVAL_MS)
        if (!shouldRunDaily) {
            return SyncGcResult(
                deletedOwnSegmentsCount = deletedOwn,
                deletedStrayOwnSegmentsCount = deletedStrays,
                ranWeeklyStraySweep = ranWeekly,
                ranDailyGc = false
            )
        }

        val allManifests = loadAllVerifiedManifests(storage, keys)
        if (allManifests == null) {
            // Fail safe: if any manifest could not be read/verified, do not run departed-device or blob GC.
            return SyncGcResult(
                deletedOwnSegmentsCount = deletedOwn,
                deletedStrayOwnSegmentsCount = deletedStrays,
                ranWeeklyStraySweep = ranWeekly,
                ranDailyGc = false
            )
        }

        // Rule 2: Departed devices.
        val deletedDeparted = collectDepartedDevices(storage, keys, selfDeviceId, allManifests)

        // Rule 3: Photo blobs (only if every ACTIVE peer's latest manifest has been merged into our state).
        val deletedBlobs = if (pullSucceededForAllPeers && allActivePeersMerged(selfDeviceId, allManifests)) {
            collectPhotoBlobs(storage, keys, localNowMs)
        } else {
            emptySet()
        }

        preferencesStore.setLastDailyGcAtMs(localNowMs)
        return SyncGcResult(
            deletedOwnSegmentsCount = deletedOwn,
            deletedStrayOwnSegmentsCount = deletedStrays,
            deletedDepartedDevices = deletedDeparted,
            deletedBlobs = deletedBlobs,
            ranWeeklyStraySweep = ranWeekly,
            ranDailyGc = true
        )
    }

    private suspend fun collectRecordedOwnSegments(
        storage: SyncStorage,
        keys: SyncVaultKeys,
        selfDeviceHash: String,
        localNowMs: Long
    ): Int {
        // Strictly older than 24 hours: localNowMs - changedAt > 24h => changedAt <= localNowMs - 24h - 1.
        val cutoffMs = localNowMs - OWN_SEGMENT_GRACE_MS - 1L
        val retired = syncOwnSegmentDao.getByStateOlderThan(SyncOwnSegmentStates.RETIRED, cutoffMs)
        val orphanedPending = syncOwnSegmentDao.getByStateOlderThan(SyncOwnSegmentStates.PENDING, cutoffMs)
        val candidates = (retired + orphanedPending).sortedBy { it.segmentId }

        var deleted = 0
        for (segment in candidates) {
            val remotePath = SyncStoragePaths.segmentPath(
                vaultId = keys.vaultId,
                deviceHash = selfDeviceHash,
                bucket = segment.bucket,
                segmentId = segment.segmentId
            )
            storage.delete(remotePath)
            syncOwnSegmentDao.deleteBySegmentId(segment.segmentId)
            deleted += 1
        }
        return deleted
    }

    private suspend fun collectStrayOwnSegments(
        storage: SyncStorage,
        keys: SyncVaultKeys,
        selfDeviceHash: String,
        localNowMs: Long
    ): Int {
        val collection = SyncStoragePaths.deviceSegmentsCollection(keys.vaultId, selfDeviceHash)
        val entries = storage.list(collection)
        val serverNowMs = storage.lastServerDateEpochMs ?: localNowMs
        val knownIds = syncOwnSegmentDao.getAll().mapTo(HashSet()) { it.segmentId }

        var deleted = 0
        for (entry in entries) {
            if (entry.isCollection || SyncStoragePaths.isHiddenOrTemporaryName(entry.name)) continue
            val match = SEGMENT_FILENAME_REGEX.matchEntire(entry.name) ?: continue
            val bucket = match.groupValues[1]
            val segmentId = match.groupValues[2]
            if (segmentId in knownIds) continue
            val lastMod = entry.lastModifiedEpochMs ?: continue
            if ((serverNowMs - lastMod) <= OWN_SEGMENT_GRACE_MS) continue

            storage.delete(SyncStoragePaths.segmentPath(keys.vaultId, selfDeviceHash, bucket, segmentId))
            deleted += 1
        }
        return deleted
    }

    private suspend fun collectDepartedDevices(
        storage: SyncStorage,
        keys: SyncVaultKeys,
        selfDeviceId: String,
        allManifests: Map<String, SyncDeviceManifest>
    ): Set<String> {
        val localRemovedIds = syncPeerDao.getAllPeers()
            .filter { it.status == SyncPeerStatuses.REMOVED }
            .mapTo(HashSet()) { it.deviceId }
        val remoteRemovedIds = allManifests.values
            .filter { it.status == SyncDeviceStatus.ACTIVE }
            .flatMapTo(HashSet()) { it.removedDevices }
        val allRemovedIds = localRemovedIds + remoteRemovedIds

        // Active manifests whose coveredManifests must cover every departed peer before deletion.
        val activeManifests = allManifests.values.filter { manifest ->
            manifest.status == SyncDeviceStatus.ACTIVE && manifest.deviceId !in allRemovedIds
        }
        // Only an ACTIVE device may delete departed devices.
        if (activeManifests.none { it.deviceId == selfDeviceId }) {
            return emptySet()
        }

        val departedPeers = allManifests.values.filter { manifest ->
            manifest.deviceId != selfDeviceId &&
                (manifest.status == SyncDeviceStatus.LEFT || manifest.deviceId in allRemovedIds)
        }

        val deleted = LinkedHashSet<String>()
        for (peer in departedPeers.sortedBy { it.deviceId }) {
            val coveredByAllActive = activeManifests.all { active ->
                (active.coveredManifests[peer.deviceId] ?: 0L) >= peer.manifestSeq
            }
            if (!coveredByAllActive) continue

            val peerHash = keys.computeDeviceHash(peer.deviceId)
            storage.delete(SyncStoragePaths.deviceSegmentsCollection(keys.vaultId, peerHash))
            storage.delete(SyncStoragePaths.deviceManifestPath(keys.vaultId, peerHash))
            syncPeerDao.deletePeerBuckets(peer.deviceId)
            // Keep REMOVED peers in sync_peers so our manifest keeps advertising removedDevices if they return;
            // voluntarily LEFT peers can be dropped from sync_peers completely.
            val localPeer = syncPeerDao.getPeer(peer.deviceId)
            if (localPeer != null && localPeer.status != SyncPeerStatuses.REMOVED && peer.deviceId !in allRemovedIds) {
                syncPeerDao.deletePeer(peer.deviceId)
            }
            deleted += peer.deviceId
        }
        return deleted
    }

    private suspend fun allActivePeersMerged(
        selfDeviceId: String,
        allManifests: Map<String, SyncDeviceManifest>
    ): Boolean {
        val removedIds = allManifests.values
            .filter { it.status == SyncDeviceStatus.ACTIVE }
            .flatMapTo(HashSet()) { it.removedDevices }
        for (manifest in allManifests.values) {
            if (manifest.deviceId == selfDeviceId) continue
            if (manifest.status != SyncDeviceStatus.ACTIVE || manifest.deviceId in removedIds) continue
            val peer = syncPeerDao.getPeer(manifest.deviceId) ?: return false
            if (peer.mergedManifestSeq < manifest.manifestSeq) return false
        }
        return true
    }

    private suspend fun collectPhotoBlobs(storage: SyncStorage, keys: SyncVaultKeys, localNowMs: Long): Set<String> {
        val blobsRoot = SyncStoragePaths.blobsRoot(keys.vaultId)
        val shardEntries = storage.list(blobsRoot)
        if (shardEntries.isEmpty()) return emptySet()

        val serverNowMs = storage.lastServerDateEpochMs ?: localNowMs
        val photoRefIndex = buildBlobReferenceIndex()
        val deleted = LinkedHashSet<String>()

        for (shardEntry in shardEntries.sortedBy { it.name }) {
            if (!shardEntry.isCollection) continue
            if (!SHARD_NAME_REGEX.matches(shardEntry.name)) continue
            val shard = shardEntry.name
            val shardCollection = "$blobsRoot/$shard"
            for (blobEntry in storage.list(shardCollection).sortedBy { it.name }) {
                if (blobEntry.isCollection || SyncStoragePaths.isHiddenOrTemporaryName(blobEntry.name)) continue
                val match = BLOB_FILENAME_REGEX.matchEntire(blobEntry.name) ?: continue
                val blobId = match.groupValues[1]
                if (!blobId.startsWith(shard)) continue

                // 7-day upload grace window protects in-flight uploads and unreferenced blobs.
                val lastMod = blobEntry.lastModifiedEpochMs ?: continue
                if ((serverNowMs - lastMod) <= BLOB_UPLOAD_GRACE_MS) continue

                val refs = photoRefIndex[blobId]
                val eligible = if (refs.isNullOrEmpty()) {
                    // Unreferenced blob already passed the 7-day age check.
                    true
                } else {
                    refs.all { ref ->
                        !ref.visible &&
                            ref.hidingDeletionWallMs != null &&
                            (serverNowMs - ref.hidingDeletionWallMs) > BLOB_DELETION_GRACE_MS
                    }
                }
                if (!eligible) continue

                storage.delete(SyncStoragePaths.blobPath(keys.vaultId, blobId))
                syncBlobQueueDao.deleteByBlobId(blobId)
                deleted += blobId
            }
        }
        return deleted
    }

    private data class PhotoBlobRefStatus(val visible: Boolean, val hidingDeletionWallMs: Long?)

    private suspend fun buildBlobReferenceIndex(): Map<String, List<PhotoBlobRefStatus>> {
        val photoRecords = syncRecordDao.getRecordsByType(SyncEntityType.ITEM_PHOTO.name).map { it.toDomain() }
        if (photoRecords.isEmpty()) return emptyMap()

        val itemsByUuid = syncRecordDao.getRecordsByType(SyncEntityType.ITEM.name)
            .map { it.toDomain() }
            .associateBy { it.entityKey }
        val entriesByUuid = syncRecordDao.getRecordsByType(SyncEntityType.ENTRY.name)
            .map { it.toDomain() }
            .associateBy { it.entityKey }
        val itemsByEntryUuid = HashMap<String, MutableList<SyncRecord>>()
        for (itemRecord in itemsByUuid.values) {
            val fields = itemRecord.groups[SyncGroupNames.FIELDS]?.value ?: continue
            val decoded = (SyncRecordMappers.decodeItemFields(fields) as? SyncDecodeResult.Ok)?.value ?: continue
            itemsByEntryUuid.getOrPut(decoded.entryUuid) { ArrayList() }.add(itemRecord)
        }

        val index = HashMap<String, MutableList<PhotoBlobRefStatus>>()
        for (photoRecord in photoRecords) {
            val fields = photoRecord.groups[SyncGroupNames.FIELDS]?.value ?: continue
            val decoded = (SyncRecordMappers.decodeItemPhotoFields(fields) as? SyncDecodeResult.Ok)?.value ?: continue

            val photoAlive = SyncVisibility.isAlive(photoRecord)
            val parentItem = itemsByUuid[decoded.itemUuid]
            val itemAlive = parentItem != null && SyncVisibility.isAlive(parentItem)
            val parentEntryUuid = parentItem?.groups?.get(SyncGroupNames.FIELDS)?.value
                ?.let { (SyncRecordMappers.decodeItemFields(it) as? SyncDecodeResult.Ok)?.value?.entryUuid }
            val parentEntry = parentEntryUuid?.let { entriesByUuid[it] }
            val entryVisible = parentEntry != null && SyncVisibility.isEntryVisible(
                entry = parentEntry,
                childItems = itemsByEntryUuid[parentEntry.entityKey].orEmpty()
            )

            val visible = photoAlive && itemAlive && entryVisible
            val hidingDeletionWallMs = if (visible) {
                null
            } else {
                val deletionWalls = ArrayList<Long>(3)
                if (!photoAlive) {
                    photoRecord.groups[SyncGroupNames.LIFECYCLE]?.hlc?.let { deletionWalls += Hlc.parse(it).wallMs }
                }
                if (parentItem != null && !itemAlive) {
                    parentItem.groups[SyncGroupNames.LIFECYCLE]?.hlc?.let { deletionWalls += Hlc.parse(it).wallMs }
                }
                if (parentEntry != null && !entryVisible) {
                    parentEntry.groups[SyncGroupNames.LIFECYCLE]?.hlc?.let { deletionWalls += Hlc.parse(it).wallMs }
                }
                // If hidden ONLY because parent/entry hasn't arrived yet, deletionWalls is empty -> do NOT GC!
                deletionWalls.maxOrNull()
            }

            index.getOrPut(decoded.blobId) { ArrayList() }.add(
                PhotoBlobRefStatus(visible = visible, hidingDeletionWallMs = hidingDeletionWallMs)
            )
        }
        return index
    }

    private suspend fun loadAllVerifiedManifests(
        storage: SyncStorage,
        keys: SyncVaultKeys
    ): Map<String, SyncDeviceManifest>? {
        val entries = try {
            storage.list(SyncStoragePaths.devicesCollection(keys.vaultId))
        } catch (_: IOException) {
            return null
        }

        val manifests = LinkedHashMap<String, SyncDeviceManifest>()
        for (entry in entries.sortedBy { it.name }) {
            if (entry.isCollection || SyncStoragePaths.isHiddenOrTemporaryName(entry.name)) continue
            val match = MANIFEST_FILENAME_REGEX.matchEntire(entry.name) ?: continue
            val fileHash = match.groupValues[1]
            val remotePath = SyncStoragePaths.deviceManifestPath(keys.vaultId, fileHash)
            val vaultRelPath = SyncStoragePaths.vaultRelativeManifestPath(fileHash)

            val ciphertext = try {
                storage.get(remotePath) ?: return null
            } catch (_: IOException) {
                return null
            }
            val manifest = try {
                val (gzipped, _) = MsyncContainerCodec.decryptBytes(
                    keys = keys,
                    fileType = SyncFileType.MANIFEST,
                    relativePath = vaultRelPath,
                    ciphertext = ciphertext
                )
                val canonical = SyncWireCompression.gunzip(
                    gzipped,
                    SyncWireCompression.MAX_MANIFEST_UNCOMPRESSED_BYTES
                )
                SyncDeviceManifest.fromCanonicalBytes(canonical)
            } catch (_: IOException) {
                return null
            } catch (_: IllegalArgumentException) {
                return null
            }

            if (keys.computeDeviceHash(manifest.deviceId) != fileHash) {
                return null
            }
            manifests[manifest.deviceId] = manifest
        }
        return manifests
    }

    companion object {
        const val OWN_SEGMENT_GRACE_MS: Long = 24L * 60L * 60L * 1000L
        const val DAILY_GC_INTERVAL_MS: Long = 24L * 60L * 60L * 1000L
        const val WEEKLY_STRAY_SWEEP_INTERVAL_MS: Long = 7L * 24L * 60L * 60L * 1000L
        const val BLOB_UPLOAD_GRACE_MS: Long = 7L * 24L * 60L * 60L * 1000L
        const val BLOB_DELETION_GRACE_MS: Long = 30L * 24L * 60L * 60L * 1000L

        private val MANIFEST_FILENAME_REGEX = Regex("^([0-9a-f]{32})\\.mdev$")
        private val SEGMENT_FILENAME_REGEX = Regex("^([0-9a-f]{2})-([0-9a-f]{32})\\.mseg$")
        private val SHARD_NAME_REGEX = Regex("^[0-9a-f]{2}$")
        private val BLOB_FILENAME_REGEX = Regex("^([0-9a-f]{64})\\.mblob$")
    }
}
