package fyi.morsel.data.sync

import fyi.morsel.data.EntrySlot
import fyi.morsel.data.RecordingTransactionRunner
import fyi.morsel.data.db.EntryEntity
import fyi.morsel.data.db.ItemEntity
import fyi.morsel.data.db.ItemPhotoEntity
import fyi.morsel.data.db.SavedPlaceEntity
import fyi.morsel.data.db.SyncOwnSegmentEntity
import fyi.morsel.data.db.SyncOwnSegmentStates
import fyi.morsel.data.db.SyncPeerEntity
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SyncGarbageCollectorTest {

    private val vaultId = "550e8400-e29b-41d4-a716-446655440000"
    private val vaultKey = ByteArray(32) { (it + 11).toByte() }
    private val deviceA = "11111111-1111-4111-8111-111111111111"
    private val deviceB = "22222222-2222-4222-8222-222222222222"
    private val deviceC = "33333333-3333-4333-8333-333333333333"

    private class GcHarness(initialWallMs: Long = 1_750_000_000_000L) {
        var nowMs: Long = initialWallMs
        val clock: Clock = object : Clock() {
            override fun getZone() = ZoneOffset.UTC
            override fun withZone(zone: java.time.ZoneId?) = this
            override fun instant(): Instant = Instant.ofEpochMilli(nowMs)
        }
        val storage = InMemorySyncStorage(clock)
        val syncOwnSegmentDao = FakeSyncOwnSegmentDao()
        val syncPeerDao = FakeSyncPeerDao()
        val syncRecordDao = FakeSyncRecordDao()
        val syncBucketStateDao = FakeSyncBucketStateDao()
        val syncLocalStateDao = FakeSyncLocalStateDao()
        val syncBlobQueueDao = FakeSyncBlobQueueDao()
        val prefsStore = InMemorySyncPreferencesStore(SyncPreferences(enabled = true))
        val hlcClock = PersistentHlcClock(syncLocalStateDao, clock)
        val publisher = SyncPublisher(
            syncRecordDao = syncRecordDao,
            syncBucketStateDao = syncBucketStateDao,
            syncOwnSegmentDao = syncOwnSegmentDao,
            syncLocalStateDao = syncLocalStateDao,
            syncPeerDao = syncPeerDao,
            transactionRunner = RecordingTransactionRunner(),
            clock = clock
        )
        val gc = SyncGarbageCollector(
            syncOwnSegmentDao = syncOwnSegmentDao,
            syncPeerDao = syncPeerDao,
            syncRecordDao = syncRecordDao,
            syncBlobQueueDao = syncBlobQueueDao,
            preferencesStore = prefsStore,
            clock = clock
        )
    }

    private suspend fun putManifest(storage: SyncStorage, keys: SyncVaultKeys, manifest: SyncDeviceManifest) {
        val hash = keys.computeDeviceHash(manifest.deviceId)
        val (cipher, _) = MsyncContainerCodec.encryptBytes(
            keys = keys,
            fileType = SyncFileType.MANIFEST,
            relativePath = SyncStoragePaths.vaultRelativeManifestPath(hash),
            plaintext = SyncWireCompression.gzip(manifest.toCanonicalBytes())
        )
        storage.put(SyncStoragePaths.deviceManifestPath(keys.vaultId, hash), cipher)
    }

    @Test
    fun ownSegments_respects24HourGraceForRetiredPendingAndWeeklyStraySweep() = runTest {
        val h = GcHarness()
        val t0 = h.nowMs

        SyncVaultKeys.derive(vaultId, vaultKey).use { keys ->
            val hashA = keys.computeDeviceHash(deviceA)
            val liveId = "1".repeat(32)
            val retiredId = "2".repeat(32)
            val pendingId = "3".repeat(32)
            val strayOldId = "4".repeat(32)
            val strayFreshId = "5".repeat(32)

            val livePath = SyncStoragePaths.segmentPath(vaultId, hashA, "0a", liveId)
            val retiredPath = SyncStoragePaths.segmentPath(vaultId, hashA, "0a", retiredId)
            val pendingPath = SyncStoragePaths.segmentPath(vaultId, hashA, "0b", pendingId)
            val strayOldPath = SyncStoragePaths.segmentPath(vaultId, hashA, "0c", strayOldId)
            val strayFreshPath = SyncStoragePaths.segmentPath(vaultId, hashA, "0d", strayFreshId)

            h.storage.putRaw(livePath, byteArrayOf(1), lastModifiedEpochMs = t0)
            h.storage.putRaw(retiredPath, byteArrayOf(2), lastModifiedEpochMs = t0)
            h.storage.putRaw(pendingPath, byteArrayOf(3), lastModifiedEpochMs = t0)
            h.storage.putRaw(strayOldPath, byteArrayOf(4), lastModifiedEpochMs = t0)
            h.storage.putRaw(strayFreshPath, byteArrayOf(5), lastModifiedEpochMs = t0 + 10_000L)

            h.syncOwnSegmentDao.upsert(SyncOwnSegmentEntity(liveId, "0a", SyncOwnSegmentStates.LIVE, t0))
            h.syncOwnSegmentDao.upsert(SyncOwnSegmentEntity(retiredId, "0a", SyncOwnSegmentStates.RETIRED, t0))
            h.syncOwnSegmentDao.upsert(SyncOwnSegmentEntity(pendingId, "0b", SyncOwnSegmentStates.PENDING, t0))

            // Exactly 24 hours later -> STILL within grace window; nothing deleted!
            h.nowMs = t0 + SyncGarbageCollector.OWN_SEGMENT_GRACE_MS
            h.prefsStore.setLastWeeklyStraySweepAtMs(t0) // defer weekly sweep for this first check
            val atBoundary = h.gc.collect(h.storage, keys, deviceA)
            assertEquals(0, atBoundary.deletedOwnSegmentsCount)
            assertNotNull(h.storage.rawBytes(retiredPath))
            assertNotNull(h.storage.rawBytes(pendingPath))

            // 24 hours + 1 ms -> RETIRED and orphaned PENDING deleted, LIVE preserved!
            h.nowMs = t0 + SyncGarbageCollector.OWN_SEGMENT_GRACE_MS + 1L
            val afterGrace = h.gc.collect(h.storage, keys, deviceA)
            assertEquals(2, afterGrace.deletedOwnSegmentsCount)
            assertFalse(afterGrace.ranWeeklyStraySweep)
            assertNotNull(h.storage.rawBytes(livePath))
            assertNull(h.storage.rawBytes(retiredPath))
            assertNull(h.storage.rawBytes(pendingPath))
            assertNull(h.syncOwnSegmentDao.getBySegmentId(retiredId))
            assertNull(h.syncOwnSegmentDao.getBySegmentId(pendingId))
            assertNotNull(h.syncOwnSegmentDao.getBySegmentId(liveId))
            // Unrecorded strays untouched until weekly sweep runs.
            assertNotNull(h.storage.rawBytes(strayOldPath))

            // Advance 7 days -> weekly stray sweep runs: deletes strayOld (> 24h), keeps live & fresh stray!
            h.nowMs = t0 + SyncGarbageCollector.WEEKLY_STRAY_SWEEP_INTERVAL_MS
            h.storage.setLastModified(strayFreshPath, h.nowMs - 60_000L)
            val weekly = h.gc.collect(h.storage, keys, deviceA)
            assertTrue(weekly.ranWeeklyStraySweep)
            assertEquals(1, weekly.deletedStrayOwnSegmentsCount)
            assertNull(h.storage.rawBytes(strayOldPath))
            assertNotNull(h.storage.rawBytes(strayFreshPath))
            assertNotNull(h.storage.rawBytes(livePath))
        }
    }

    @Test
    fun departedDevices_waitsForAllActiveCoverageAndRetainsRemovedPeerStatus() = runTest {
        val h = GcHarness()
        val t0 = h.nowMs

        SyncVaultKeys.derive(vaultId, vaultKey).use { keys ->
            val hashC = keys.computeDeviceHash(deviceC)
            val segC = SyncStoragePaths.segmentPath(vaultId, hashC, "01", "a".repeat(32))
            val manifestCPath = SyncStoragePaths.deviceManifestPath(vaultId, hashC)
            h.storage.putRaw(segC, byteArrayOf(9), lastModifiedEpochMs = t0)

            // Peer C departed with status = LEFT at seq = 4.
            putManifest(
                h.storage,
                keys,
                SyncDeviceManifest(
                    deviceId = deviceC,
                    displayName = "Old Phone",
                    status = SyncDeviceStatus.LEFT,
                    manifestSeq = 4L,
                    publishedAtMs = t0
                )
            )
            // Device A (self) covers C at seq 4, but active Device B only covers C at seq 3!
            putManifest(
                h.storage,
                keys,
                SyncDeviceManifest(
                    deviceId = deviceA,
                    displayName = "Pixel 10",
                    status = SyncDeviceStatus.ACTIVE,
                    manifestSeq = 5L,
                    publishedAtMs = t0,
                    coveredManifests = mapOf(deviceC to 4L, deviceB to 2L)
                )
            )
            putManifest(
                h.storage,
                keys,
                SyncDeviceManifest(
                    deviceId = deviceB,
                    displayName = "Tablet",
                    status = SyncDeviceStatus.ACTIVE,
                    manifestSeq = 2L,
                    publishedAtMs = t0,
                    coveredManifests = mapOf(deviceC to 3L, deviceA to 5L)
                )
            )
            h.syncPeerDao.upsertPeer(
                SyncPeerEntity(
                    deviceId = deviceC,
                    deviceHash = hashC,
                    displayName = "Old Phone",
                    platform = SyncDeviceManifest.PLATFORM_ANDROID,
                    status = SyncPeerStatuses.LEFT,
                    maxManifestSeq = 4L,
                    mergedManifestSeq = 4L,
                    lastSeenAt = t0
                )
            )

            // Not yet covered by B -> MUST NOT delete C!
            val first = h.gc.collect(h.storage, keys, deviceA)
            assertTrue(first.ranDailyGc)
            assertTrue(first.deletedDepartedDevices.isEmpty())
            assertNotNull(h.storage.rawBytes(manifestCPath))
            assertNotNull(h.storage.rawBytes(segC))

            // 12 hours later -> daily cadence prevents running again so soon.
            h.nowMs = t0 + 12L * 60L * 60L * 1000L
            assertFalse(h.gc.collect(h.storage, keys, deviceA).ranDailyGc)

            // B now covers C at seq 4, and 24h elapsed -> GC deletes C's segments, manifest, AND sync_peers row!
            putManifest(
                h.storage,
                keys,
                SyncDeviceManifest(
                    deviceId = deviceB,
                    displayName = "Tablet",
                    status = SyncDeviceStatus.ACTIVE,
                    manifestSeq = 3L,
                    publishedAtMs = h.nowMs,
                    coveredManifests = mapOf(deviceC to 4L, deviceA to 5L)
                )
            )
            h.nowMs = t0 + SyncGarbageCollector.DAILY_GC_INTERVAL_MS
            val second = h.gc.collect(h.storage, keys, deviceA)
            assertEquals(setOf(deviceC), second.deletedDepartedDevices)
            assertNull(h.storage.rawBytes(manifestCPath))
            assertNull(h.storage.rawBytes(segC))
            assertNull(h.syncPeerDao.getPeer(deviceC))

            // Now test a REMOVED peer: remote files ARE deleted once covered, AND REMOVED status stays in sync_peers!
            val removedPeer = "44444444-4444-4444-8444-444444444444"
            val hashR = keys.computeDeviceHash(removedPeer)
            val segR = SyncStoragePaths.segmentPath(vaultId, hashR, "02", "b".repeat(32))
            val manifestRPath = SyncStoragePaths.deviceManifestPath(vaultId, hashR)
            h.storage.putRaw(segR, byteArrayOf(7), lastModifiedEpochMs = h.nowMs)
            putManifest(
                h.storage,
                keys,
                SyncDeviceManifest(
                    deviceId = removedPeer,
                    displayName = "Lost Phone",
                    status = SyncDeviceStatus.ACTIVE,
                    manifestSeq = 1L,
                    publishedAtMs = h.nowMs
                )
            )
            putManifest(
                h.storage,
                keys,
                SyncDeviceManifest(
                    deviceId = deviceA,
                    displayName = "Pixel 10",
                    status = SyncDeviceStatus.ACTIVE,
                    manifestSeq = 6L,
                    publishedAtMs = h.nowMs,
                    coveredManifests = mapOf(removedPeer to 1L, deviceB to 3L),
                    removedDevices = listOf(removedPeer)
                )
            )
            putManifest(
                h.storage,
                keys,
                SyncDeviceManifest(
                    deviceId = deviceB,
                    displayName = "Tablet",
                    status = SyncDeviceStatus.ACTIVE,
                    manifestSeq = 4L,
                    publishedAtMs = h.nowMs,
                    coveredManifests = mapOf(removedPeer to 1L, deviceA to 6L)
                )
            )
            h.syncPeerDao.upsertPeer(
                SyncPeerEntity(
                    deviceId = removedPeer,
                    deviceHash = hashR,
                    displayName = "Lost Phone",
                    platform = SyncDeviceManifest.PLATFORM_ANDROID,
                    status = SyncPeerStatuses.REMOVED,
                    maxManifestSeq = 1L,
                    mergedManifestSeq = 1L,
                    lastSeenAt = h.nowMs
                )
            )
            h.nowMs += SyncGarbageCollector.DAILY_GC_INTERVAL_MS
            val third = h.gc.collect(h.storage, keys, deviceA)
            assertEquals(setOf(removedPeer), third.deletedDepartedDevices)
            assertNull(h.storage.rawBytes(manifestRPath))
            assertNull(h.storage.rawBytes(segR))
            assertEquals(SyncPeerStatuses.REMOVED, h.syncPeerDao.getPeer(removedPeer)?.status)
        }
    }

    @Test
    fun blobs_respects30DayDeletionAnd7DayUploadWindowsAndSharedAndParentDeletions() = runTest {
        val t0 = 1_750_000_000_000L
        val dayMs = 24L * 60L * 60L * 1000L
        val h = GcHarness(initialWallMs = t0)

        SyncVaultKeys.derive(vaultId, vaultKey).use { keys ->
            // Self manifest exists so loadAllVerifiedManifests succeeds.
            putManifest(
                h.storage,
                keys,
                SyncDeviceManifest(
                    deviceId = deviceA,
                    displayName = "Pixel 10",
                    status = SyncDeviceStatus.ACTIVE,
                    manifestSeq = 1L,
                    publishedAtMs = t0
                )
            )

            val entryAliveUuid = "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaa1"
            val entryDeletedUuid = "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaa2"
            val itemAliveUuid = "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbb1"
            val itemUnderDeletedEntryUuid = "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbb2"
            val missingItemUuid = "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbb9"

            fun hlcAt(wallMs: Long): String = Hlc(wallMs, 0L, deviceA).encode()

            // Seed alive entry + item, and a deleted entry (deleted at t0) + its item.
            h.syncRecordDao.upsertRecord(
                SyncRecord(
                    entityType = SyncEntityType.ENTRY.name,
                    entityKey = entryAliveUuid,
                    groups = mapOf(
                        SyncGroupNames.LIFECYCLE to SyncGroupRegister(
                            hlcAt(t0),
                            SyncRecordMappers.encodeLifecycle(false)
                        ),
                        SyncGroupNames.HEADER to SyncGroupRegister(
                            hlcAt(t0),
                            SyncRecordMappers.encodeEntryHeader(
                                EntryEntity(
                                    uuid = entryAliveUuid,
                                    slot = EntrySlot.LUNCH.name,
                                    consumedAt = t0,
                                    localDate = "2026-07-01",
                                    createdAt = t0,
                                    updatedAt = t0
                                )
                            )
                        )
                    )
                ).toEntity()
            )
            h.syncRecordDao.upsertRecord(
                SyncRecord(
                    entityType = SyncEntityType.ITEM.name,
                    entityKey = itemAliveUuid,
                    groups = mapOf(
                        SyncGroupNames.LIFECYCLE to SyncGroupRegister(
                            hlcAt(t0),
                            SyncRecordMappers.encodeLifecycle(false)
                        ),
                        SyncGroupNames.FIELDS to SyncGroupRegister(
                            hlcAt(t0),
                            SyncRecordMappers.encodeItemFields(
                                ItemEntity(
                                    uuid = itemAliveUuid,
                                    entryId = 1L,
                                    description = "Alive",
                                    position = 0,
                                    createdAt = t0,
                                    updatedAt = t0
                                ),
                                entryUuid = entryAliveUuid
                            )
                        )
                    )
                ).toEntity()
            )
            h.syncRecordDao.upsertRecord(
                SyncRecord(
                    entityType = SyncEntityType.ENTRY.name,
                    entityKey = entryDeletedUuid,
                    groups = mapOf(
                        SyncGroupNames.LIFECYCLE to SyncGroupRegister(
                            hlcAt(t0 + 1_000L),
                            SyncRecordMappers.encodeLifecycle(true)
                        ),
                        SyncGroupNames.HEADER to SyncGroupRegister(
                            hlcAt(t0),
                            SyncRecordMappers.encodeEntryHeader(
                                EntryEntity(
                                    uuid = entryDeletedUuid,
                                    slot = EntrySlot.DINNER.name,
                                    consumedAt = t0,
                                    localDate = "2026-07-01",
                                    createdAt = t0,
                                    updatedAt = t0
                                )
                            )
                        )
                    )
                ).toEntity()
            )
            h.syncRecordDao.upsertRecord(
                SyncRecord(
                    entityType = SyncEntityType.ITEM.name,
                    entityKey = itemUnderDeletedEntryUuid,
                    groups = mapOf(
                        SyncGroupNames.LIFECYCLE to SyncGroupRegister(
                            hlcAt(t0),
                            SyncRecordMappers.encodeLifecycle(false)
                        ),
                        SyncGroupNames.FIELDS to SyncGroupRegister(
                            hlcAt(t0),
                            SyncRecordMappers.encodeItemFields(
                                ItemEntity(
                                    uuid = itemUnderDeletedEntryUuid,
                                    entryId = 2L,
                                    description = "Hidden by entry delete",
                                    position = 0,
                                    createdAt = t0,
                                    updatedAt = t0
                                ),
                                entryUuid = entryDeletedUuid
                            )
                        )
                    )
                ).toEntity()
            )

            suspend fun addPhotoRecord(photoUuid: String, itemUuid: String, blobId: String, deletedAtMs: Long?) {
                val lifecycle = if (deletedAtMs != null) {
                    SyncGroupRegister(hlcAt(deletedAtMs), SyncRecordMappers.encodeLifecycle(true))
                } else {
                    SyncGroupRegister(hlcAt(t0), SyncRecordMappers.encodeLifecycle(false))
                }
                h.syncRecordDao.upsertRecord(
                    SyncRecord(
                        entityType = SyncEntityType.ITEM_PHOTO.name,
                        entityKey = photoUuid,
                        groups = mapOf(
                            SyncGroupNames.LIFECYCLE to lifecycle,
                            SyncGroupNames.FIELDS to SyncGroupRegister(
                                hlcAt(t0),
                                SyncRecordMappers.encodeItemPhotoFields(
                                    ItemPhotoEntity(
                                        uuid = photoUuid,
                                        itemId = 1L,
                                        fileName = null,
                                        blobId = blobId,
                                        position = 0,
                                        createdAt = t0
                                    ),
                                    itemUuid = itemUuid,
                                    blobId = blobId
                                )
                            )
                        )
                    ).toEntity()
                )
            }

            val nowGc = t0 + 35L * dayMs
            val blobVisible = "01" + "a".repeat(62)
            val blobDeletedOld = "02" + "b".repeat(62)
            val blobDeletedRecent = "03" + "c".repeat(62)
            val blobDeletedOldUploadFresh = "04" + "d".repeat(62)
            val blobHiddenByEntryDelete = "05" + "e".repeat(62)
            val blobOrphanParentMissing = "06" + "f".repeat(62)
            val blobSharedAliveAndDead = "07" + "1".repeat(62)
            val blobUnreferencedOld = "08" + "2".repeat(62)
            val blobUnreferencedFresh = "09" + "3".repeat(62)

            // Populate records.
            addPhotoRecord("cccccccc-cccc-4ccc-8ccc-ccccccccccc1", itemAliveUuid, blobVisible, deletedAtMs = null)
            addPhotoRecord(
                "cccccccc-cccc-4ccc-8ccc-ccccccccccc2",
                itemAliveUuid,
                blobDeletedOld,
                deletedAtMs = nowGc - 31L * dayMs
            )
            addPhotoRecord(
                "cccccccc-cccc-4ccc-8ccc-ccccccccccc3",
                itemAliveUuid,
                blobDeletedRecent,
                deletedAtMs = nowGc - 20L * dayMs
            )
            addPhotoRecord(
                "cccccccc-cccc-4ccc-8ccc-ccccccccccc4",
                itemAliveUuid,
                blobDeletedOldUploadFresh,
                deletedAtMs = nowGc - 31L * dayMs
            )
            addPhotoRecord(
                "cccccccc-cccc-4ccc-8ccc-ccccccccccc5",
                itemUnderDeletedEntryUuid,
                blobHiddenByEntryDelete,
                deletedAtMs = null
            )
            addPhotoRecord(
                "cccccccc-cccc-4ccc-8ccc-ccccccccccc6",
                missingItemUuid,
                blobOrphanParentMissing,
                deletedAtMs = null
            )
            addPhotoRecord(
                "cccccccc-cccc-4ccc-8ccc-ccccccccccc7",
                itemAliveUuid,
                blobSharedAliveAndDead,
                deletedAtMs = nowGc - 32L * dayMs
            )
            addPhotoRecord(
                "cccccccc-cccc-4ccc-8ccc-ccccccccccc8",
                itemAliveUuid,
                blobSharedAliveAndDead,
                deletedAtMs = null
            )

            // Seed all 9 blobs on remote storage with controlled lastModified timestamps.
            h.storage.putRaw(SyncStoragePaths.blobPath(vaultId, blobVisible), byteArrayOf(1), t0)
            h.storage.putRaw(SyncStoragePaths.blobPath(vaultId, blobDeletedOld), byteArrayOf(2), t0)
            h.storage.putRaw(SyncStoragePaths.blobPath(vaultId, blobDeletedRecent), byteArrayOf(3), t0)
            h.storage.putRaw(
                SyncStoragePaths.blobPath(vaultId, blobDeletedOldUploadFresh),
                byteArrayOf(4),
                nowGc - 3L * dayMs // <= 7 days old -> MUST survive!
            )
            h.storage.putRaw(SyncStoragePaths.blobPath(vaultId, blobHiddenByEntryDelete), byteArrayOf(5), t0)
            h.storage.putRaw(SyncStoragePaths.blobPath(vaultId, blobOrphanParentMissing), byteArrayOf(6), t0)
            h.storage.putRaw(SyncStoragePaths.blobPath(vaultId, blobSharedAliveAndDead), byteArrayOf(7), t0)
            h.storage.putRaw(SyncStoragePaths.blobPath(vaultId, blobUnreferencedOld), byteArrayOf(8), t0)
            h.storage.putRaw(
                SyncStoragePaths.blobPath(vaultId, blobUnreferencedFresh),
                byteArrayOf(9),
                nowGc - 7L * dayMs // exactly 7 days -> MUST survive!
            )

            // First check: if pullSucceededForAllPeers == false, ZERO blobs are deleted!
            h.nowMs = nowGc
            val skippedRes = h.gc.collect(h.storage, keys, deviceA, pullSucceededForAllPeers = false)
            assertTrue(skippedRes.deletedBlobs.isEmpty())

            // Reset daily timestamp and run with all active peers merged!
            h.prefsStore.setLastDailyGcAtMs(null)
            val result = h.gc.collect(h.storage, keys, deviceA, pullSucceededForAllPeers = true)

            // ONLY the 3 provably expired blobs should be deleted!
            assertEquals(
                setOf(blobDeletedOld, blobHiddenByEntryDelete, blobUnreferencedOld),
                result.deletedBlobs
            )
            // All protected blobs MUST still exist remotely!
            for (kept in listOf(
                blobVisible,
                blobDeletedRecent,
                blobDeletedOldUploadFresh,
                blobOrphanParentMissing,
                blobSharedAliveAndDead,
                blobUnreferencedFresh
            )) {
                assertNotNull(
                    "Expected blob $kept to be preserved",
                    h.storage.rawBytes(SyncStoragePaths.blobPath(vaultId, kept))
                )
            }
        }
    }
}
