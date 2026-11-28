package fyi.morsel.data.sync

import fyi.morsel.data.db.SyncRecordDao
import fyi.morsel.data.db.SyncRecordEntity

class FakeSyncRecordDao : SyncRecordDao {
    internal val rows = LinkedHashMap<Pair<String, String>, SyncRecordEntity>()

    override suspend fun getRecord(entityType: String, entityKey: String): SyncRecordEntity? =
        rows[entityType to entityKey]

    override suspend fun getRecordsByType(entityType: String): List<SyncRecordEntity> =
        rows.values.filter { it.entityType == entityType }

    override suspend fun getRecordsByBucket(bucket: String): List<SyncRecordEntity> =
        rows.values.filter { it.bucket == bucket }

    override suspend fun getRecordsByParentKey(parentKey: String): List<SyncRecordEntity> =
        rows.values.filter { it.parentKey == parentKey }

    override suspend fun getRecordsByGroupKey(groupKey: String): List<SyncRecordEntity> =
        rows.values.filter { it.groupKey == groupKey }

    override suspend fun getAllRecords(): List<SyncRecordEntity> = rows.values.toList()

    override suspend fun upsertRecord(record: SyncRecordEntity) {
        rows[record.entityType to record.entityKey] = record
    }

    override suspend fun upsertRecords(records: List<SyncRecordEntity>) {
        for (record in records) {
            upsertRecord(record)
        }
    }

    override suspend fun clearAll() {
        rows.clear()
    }
}
