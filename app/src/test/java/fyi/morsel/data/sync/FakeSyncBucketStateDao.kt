package fyi.morsel.data.sync

import fyi.morsel.data.db.SyncBlobQueueDao
import fyi.morsel.data.db.SyncBlobQueueEntity
import fyi.morsel.data.db.SyncBucketStateDao
import fyi.morsel.data.db.SyncBucketStateEntity
import fyi.morsel.data.db.SyncLocalStateDao
import fyi.morsel.data.db.SyncLocalStateEntity
import fyi.morsel.data.db.SyncOwnSegmentDao
import fyi.morsel.data.db.SyncOwnSegmentEntity
import fyi.morsel.data.db.SyncPeerBucketEntity
import fyi.morsel.data.db.SyncPeerDao
import fyi.morsel.data.db.SyncPeerEntity

class FakeSyncBucketStateDao : SyncBucketStateDao {
    internal val rows = LinkedHashMap<String, SyncBucketStateEntity>()

    override suspend fun getBucket(bucket: String): SyncBucketStateEntity? = rows[bucket]

    override suspend fun getDirtyBuckets(): List<SyncBucketStateEntity> = rows.values.filter { it.dirty }

    override suspend fun getAllBuckets(): List<SyncBucketStateEntity> = rows.values.toList()

    override suspend fun upsertBucket(state: SyncBucketStateEntity) {
        rows[state.bucket] = state
    }

    override suspend fun clearAll() {
        rows.clear()
    }
}

class FakeSyncLocalStateDao : SyncLocalStateDao {
    var row: SyncLocalStateEntity? = null

    override suspend fun getState(): SyncLocalStateEntity? = row

    override suspend fun upsertState(state: SyncLocalStateEntity) {
        row = state
    }

    override suspend fun clear() {
        row = null
    }
}

class FakeSyncBlobQueueDao : SyncBlobQueueDao {
    internal val rows = LinkedHashMap<String, SyncBlobQueueEntity>()

    override suspend fun getByBlobId(blobId: String): SyncBlobQueueEntity? = rows[blobId]

    override suspend fun getByPhotoUuid(photoUuid: String): SyncBlobQueueEntity? =
        rows.values.firstOrNull { it.photoUuid == photoUuid }

    override suspend fun getDue(direction: String, state: String, nowMillis: Long): List<SyncBlobQueueEntity> =
        rows.values
            .filter { it.direction == direction && it.state == state && it.nextRetryAt <= nowMillis }
            .sortedWith(compareBy<SyncBlobQueueEntity> { it.nextRetryAt }.thenBy { it.blobId })

    override suspend fun getAll(): List<SyncBlobQueueEntity> = rows.values.toList()

    override suspend fun upsert(item: SyncBlobQueueEntity) {
        rows[item.blobId] = item
    }

    override suspend fun insertIfAbsent(item: SyncBlobQueueEntity) {
        rows.putIfAbsent(item.blobId, item)
    }

    override suspend fun deleteByBlobId(blobId: String) {
        rows.remove(blobId)
    }

    override suspend fun clearAll() {
        rows.clear()
    }
}

class FakeSyncOwnSegmentDao : SyncOwnSegmentDao {
    internal val rows = LinkedHashMap<String, SyncOwnSegmentEntity>()

    override suspend fun getBySegmentId(segmentId: String): SyncOwnSegmentEntity? = rows[segmentId]

    override suspend fun getByBucketAndState(bucket: String, state: String): List<SyncOwnSegmentEntity> =
        rows.values.filter { it.bucket == bucket && it.state == state }

    override suspend fun getByStateOlderThan(state: String, cutoffEpochMs: Long): List<SyncOwnSegmentEntity> =
        rows.values.filter { it.state == state && it.changedAt <= cutoffEpochMs }

    override suspend fun getAll(): List<SyncOwnSegmentEntity> = rows.values.toList()

    override suspend fun upsert(segment: SyncOwnSegmentEntity) {
        rows[segment.segmentId] = segment
    }

    override suspend fun updateState(segmentId: String, state: String, changedAt: Long) {
        val current = rows[segmentId] ?: return
        rows[segmentId] = current.copy(state = state, changedAt = changedAt)
    }

    override suspend fun deleteBySegmentId(segmentId: String) {
        rows.remove(segmentId)
    }

    override suspend fun clearAll() {
        rows.clear()
    }
}

class FakeSyncPeerDao : SyncPeerDao {
    internal val peers = LinkedHashMap<String, SyncPeerEntity>()
    internal val peerBuckets = LinkedHashMap<Pair<String, String>, SyncPeerBucketEntity>()

    override suspend fun getPeer(deviceId: String): SyncPeerEntity? = peers[deviceId]

    override suspend fun getAllPeers(): List<SyncPeerEntity> = peers.values.sortedBy { it.deviceId }

    override suspend fun upsertPeer(peer: SyncPeerEntity) {
        peers[peer.deviceId] = peer
    }

    override suspend fun deletePeer(deviceId: String) {
        peers.remove(deviceId)
    }

    override suspend fun clearAllPeers() {
        peers.clear()
    }

    override suspend fun getPeerBucket(deviceId: String, bucket: String): SyncPeerBucketEntity? =
        peerBuckets[deviceId to bucket]

    override suspend fun getPeerBuckets(deviceId: String): List<SyncPeerBucketEntity> =
        peerBuckets.values.filter { it.deviceId == deviceId }

    override suspend fun upsertPeerBucket(bucket: SyncPeerBucketEntity) {
        peerBuckets[bucket.deviceId to bucket.bucket] = bucket
    }

    override suspend fun deletePeerBuckets(deviceId: String) {
        peerBuckets.keys.removeAll { it.first == deviceId }
    }

    override suspend fun clearAllPeerBuckets() {
        peerBuckets.clear()
    }
}
