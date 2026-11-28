package fyi.morsel.data.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "sync_records",
    primaryKeys = ["entity_type", "entity_key"],
    indices = [
        Index(value = ["bucket"], name = "idx_sync_records_bucket"),
        Index(value = ["parent_key"], name = "idx_sync_records_parent_key"),
        Index(value = ["group_key"], name = "idx_sync_records_group_key")
    ]
)
data class SyncRecordEntity(
    @ColumnInfo(name = "entity_type")
    val entityType: String,
    @ColumnInfo(name = "entity_key")
    val entityKey: String,
    @ColumnInfo(name = "bucket")
    val bucket: String,
    @ColumnInfo(name = "record_json")
    val recordJson: String,
    @ColumnInfo(name = "max_hlc")
    val maxHlc: String,
    @ColumnInfo(name = "parent_key")
    val parentKey: String? = null,
    @ColumnInfo(name = "group_key")
    val groupKey: String? = null
)

@Entity(tableName = "sync_bucket_state")
data class SyncBucketStateEntity(
    @PrimaryKey
    @ColumnInfo(name = "bucket")
    val bucket: String,
    @ColumnInfo(name = "dirty", defaultValue = "0")
    val dirty: Boolean = false,
    @ColumnInfo(name = "content_hash")
    val contentHash: String? = null,
    @ColumnInfo(name = "published_content_hash")
    val publishedContentHash: String? = null,
    @ColumnInfo(name = "segment_id")
    val segmentId: String? = null,
    @ColumnInfo(name = "ciphertext_sha256")
    val ciphertextSha256: String? = null,
    @ColumnInfo(name = "ciphertext_length")
    val ciphertextLength: Long? = null,
    @ColumnInfo(name = "record_count", defaultValue = "0")
    val recordCount: Int = 0
)

@Entity(
    tableName = "sync_own_segments",
    indices = [
        Index(value = ["state", "changed_at"], name = "idx_sync_own_segments_state_changed_at"),
        Index(value = ["bucket", "state"], name = "idx_sync_own_segments_bucket_state")
    ]
)
data class SyncOwnSegmentEntity(
    @PrimaryKey
    @ColumnInfo(name = "segment_id")
    val segmentId: String,
    @ColumnInfo(name = "bucket")
    val bucket: String,
    @ColumnInfo(name = "state")
    val state: String,
    @ColumnInfo(name = "changed_at")
    val changedAt: Long
)

@Entity(tableName = "sync_peers")
data class SyncPeerEntity(
    @PrimaryKey
    @ColumnInfo(name = "device_id")
    val deviceId: String,
    @ColumnInfo(name = "device_hash")
    val deviceHash: String,
    @ColumnInfo(name = "display_name")
    val displayName: String,
    @ColumnInfo(name = "platform")
    val platform: String,
    @ColumnInfo(name = "status")
    val status: String,
    @ColumnInfo(name = "max_manifest_seq")
    val maxManifestSeq: Long,
    @ColumnInfo(name = "merged_manifest_seq", defaultValue = "0")
    val mergedManifestSeq: Long = 0L,
    @ColumnInfo(name = "manifest_etag")
    val manifestEtag: String? = null,
    @ColumnInfo(name = "min_writer_schema_version", defaultValue = "1")
    val minWriterSchemaVersion: Int = 1,
    @ColumnInfo(name = "last_seen_at")
    val lastSeenAt: Long
)

@Entity(
    tableName = "sync_peer_buckets",
    primaryKeys = ["device_id", "bucket"]
)
data class SyncPeerBucketEntity(
    @ColumnInfo(name = "device_id")
    val deviceId: String,
    @ColumnInfo(name = "bucket")
    val bucket: String,
    @ColumnInfo(name = "content_hash")
    val contentHash: String
)

/**
 * Singleton row (`id = 1`) persisting the local HLC clock, manifest sequence, and last sync timestamp.
 */
@Entity(tableName = "sync_local_state")
data class SyncLocalStateEntity(
    @PrimaryKey
    @ColumnInfo(name = "id")
    val id: Int = SINGLETON_ID,
    @ColumnInfo(name = "hlc_wall_ms", defaultValue = "0")
    val hlcWallMs: Long = 0L,
    @ColumnInfo(name = "hlc_counter", defaultValue = "0")
    val hlcCounter: Long = 0L,
    @ColumnInfo(name = "next_manifest_seq", defaultValue = "1")
    val nextManifestSeq: Long = 1L,
    @ColumnInfo(name = "last_synced_at")
    val lastSyncedAt: Long? = null
) {
    companion object {
        const val SINGLETON_ID: Int = 1
    }
}

@Entity(
    tableName = "sync_blob_queue",
    indices = [
        Index(value = ["direction", "state", "next_retry_at"], name = "idx_sync_blob_queue_direction_state_retry"),
        Index(value = ["photo_uuid"], name = "idx_sync_blob_queue_photo_uuid")
    ]
)
data class SyncBlobQueueEntity(
    @PrimaryKey
    @ColumnInfo(name = "blob_id")
    val blobId: String,
    @ColumnInfo(name = "photo_uuid")
    val photoUuid: String,
    @ColumnInfo(name = "direction")
    val direction: String,
    @ColumnInfo(name = "state")
    val state: String,
    @ColumnInfo(name = "byte_size")
    val byteSize: Long? = null,
    @ColumnInfo(name = "attempt_count", defaultValue = "0")
    val attemptCount: Int = 0,
    @ColumnInfo(name = "next_retry_at", defaultValue = "0")
    val nextRetryAt: Long = 0L
)
