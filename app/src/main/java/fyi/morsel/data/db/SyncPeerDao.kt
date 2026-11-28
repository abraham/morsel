package fyi.morsel.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface SyncPeerDao {
    @Query("SELECT * FROM sync_peers WHERE device_id = :deviceId")
    suspend fun getPeer(deviceId: String): SyncPeerEntity?

    @Query("SELECT * FROM sync_peers ORDER BY device_id ASC")
    suspend fun getAllPeers(): List<SyncPeerEntity>

    @Query("SELECT * FROM sync_peers ORDER BY last_seen_at DESC, device_id ASC")
    fun observeAllPeers(): Flow<List<SyncPeerEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertPeer(peer: SyncPeerEntity)

    @Query("DELETE FROM sync_peers WHERE device_id = :deviceId")
    suspend fun deletePeer(deviceId: String)

    @Query("DELETE FROM sync_peers")
    suspend fun clearAllPeers()

    @Query("SELECT * FROM sync_peer_buckets WHERE device_id = :deviceId AND bucket = :bucket")
    suspend fun getPeerBucket(deviceId: String, bucket: String): SyncPeerBucketEntity?

    @Query("SELECT * FROM sync_peer_buckets WHERE device_id = :deviceId")
    suspend fun getPeerBuckets(deviceId: String): List<SyncPeerBucketEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertPeerBucket(bucket: SyncPeerBucketEntity)

    @Query("DELETE FROM sync_peer_buckets WHERE device_id = :deviceId")
    suspend fun deletePeerBuckets(deviceId: String)

    @Query("DELETE FROM sync_peer_buckets")
    suspend fun clearAllPeerBuckets()
}
