package fyi.morsel.data.sync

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
