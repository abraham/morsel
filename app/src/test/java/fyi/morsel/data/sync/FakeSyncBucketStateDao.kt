package fyi.morsel.data.sync

import fyi.morsel.data.db.SyncBlobQueueDao
import fyi.morsel.data.db.SyncBlobQueueEntity
import fyi.morsel.data.db.SyncBucketStateDao
import fyi.morsel.data.db.SyncBucketStateEntity
import fyi.morsel.data.db.SyncLocalStateDao
import fyi.morsel.data.db.SyncLocalStateEntity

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
