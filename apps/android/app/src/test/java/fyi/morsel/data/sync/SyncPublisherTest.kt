package fyi.morsel.data.sync

import fyi.morsel.data.RecordingTransactionRunner
import fyi.morsel.data.db.SavedPlaceEntity
import fyi.morsel.data.db.SyncOwnSegmentStates
import fyi.morsel.data.db.SyncPeerEntity
import java.io.IOException
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SyncPublisherTest {

    private val vaultId = "550e8400-e29b-41d4-a716-446655440000"
    private val vaultKey = ByteArray(32) { (it + 1).toByte() }
    private val deviceId = "11111111-1111-4111-8111-111111111111"
    private val peerDeviceId = "22222222-2222-4222-8222-222222222222"
    private val removedDeviceId = "33333333-3333-4333-8333-333333333333"

    private class Harness {
        var nowMs = 1_750_000_000_000L
        val clock: Clock = object : Clock() {
            override fun getZone() = ZoneOffset.UTC
            override fun withZone(zone: java.time.ZoneId?) = this
            override fun instant(): Instant = Instant.ofEpochMilli(nowMs)
        }
        val syncRecordDao = FakeSyncRecordDao()
        val syncBucketStateDao = FakeSyncBucketStateDao()
        val syncOwnSegmentDao = FakeSyncOwnSegmentDao()
        val syncLocalStateDao = FakeSyncLocalStateDao()
        val syncPeerDao = FakeSyncPeerDao()
        val hlcClock = PersistentHlcClock(syncLocalStateDao, clock)
        val storage = InMemorySyncStorage(clock)

        private var segSeq = 1
        val publisher = SyncPublisher(
            syncRecordDao = syncRecordDao,
            syncBucketStateDao = syncBucketStateDao,
            syncOwnSegmentDao = syncOwnSegmentDao,
            syncLocalStateDao = syncLocalStateDao,
            syncPeerDao = syncPeerDao,
            transactionRunner = RecordingTransactionRunner(),
            clock = clock,
            segmentIdGenerator = { "%032x".format(segSeq++) }
        )

        fun writer(selfDeviceId: String): SyncRecordWriter = SyncRecordWriter(
            syncRecordDao = syncRecordDao,
            syncBucketStateDao = syncBucketStateDao,
            hlcClock = hlcClock,
            isSyncEnabled = { true },
            selfDeviceIdProvider = { selfDeviceId }
        )
    }

    private fun twoDistinctBucketUuids(): Pair<String, String> {
        val first = "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaa1"
        val firstBucket = SyncBuckets.bucketFor(SyncEntityType.SAVED_PLACE.name, first)
        for (i in 2..200) {
            val candidate = "aaaaaaaa-aaaa-4aaa-8aaa-%012x".format(i)
            if (SyncBuckets.bucketFor(SyncEntityType.SAVED_PLACE.name, candidate) != firstBucket) {
                return first to candidate
            }
        }
        error("Could not find two distinct buckets")
    }

    private suspend fun readManifest(
        storage: SyncStorage,
        keys: SyncVaultKeys,
        deviceHash: String
    ): SyncDeviceManifest? {
        val remotePath = SyncStoragePaths.deviceManifestPath(keys.vaultId, deviceHash)
        val ciphertext = storage.get(remotePath) ?: return null
        val (gzipped, _) = MsyncContainerCodec.decryptBytes(
            keys = keys,
            fileType = SyncFileType.MANIFEST,
            relativePath = SyncStoragePaths.vaultRelativeManifestPath(deviceHash),
            ciphertext = ciphertext
        )
        val canonical = SyncWireCompression.gunzip(gzipped, SyncWireCompression.MAX_MANIFEST_UNCOMPRESSED_BYTES)
        return SyncDeviceManifest.fromCanonicalBytes(canonical)
    }

    private suspend fun readSegment(
        storage: SyncStorage,
        keys: SyncVaultKeys,
        deviceHash: String,
        bucket: String,
        entry: SyncManifestBucketEntry
    ): SyncBucketSegment {
        val remotePath = SyncStoragePaths.segmentPath(keys.vaultId, deviceHash, bucket, entry.segmentId)
        val ciphertext = requireNotNull(storage.get(remotePath)) { "Missing segment at $remotePath" }
        val (gzipped, _) = MsyncContainerCodec.decryptBytes(
            keys = keys,
            fileType = SyncFileType.SEGMENT,
            relativePath = SyncStoragePaths.vaultRelativeSegmentPath(deviceHash, bucket, entry.segmentId),
            ciphertext = ciphertext,
            expectedCiphertextLength = entry.ciphertextLength,
            expectedCiphertextSha256 = entry.ciphertextSha256
        )
        val canonical = SyncWireCompression.gunzip(gzipped, SyncWireCompression.MAX_SEGMENT_UNCOMPRESSED_BYTES)
        assertEquals(entry.contentHash, SyncBuckets.contentHash(canonical))
        return SyncBucketSegment.fromCanonicalBytes(canonical)
    }

    @Test
    fun publish_sealsDirtyBucketsUploadsEncryptedSegmentsAndManifestAndClearsDirty() = runTest {
        val harness = Harness()
        val writer = harness.writer(deviceId)
        val (uuid1, uuid2) = twoDistinctBucketUuids()
        val bucket1 = SyncBuckets.bucketFor(SyncEntityType.SAVED_PLACE.name, uuid1)
        val bucket2 = SyncBuckets.bucketFor(SyncEntityType.SAVED_PLACE.name, uuid2)

        writer.captureSavedPlace(
            SavedPlaceEntity(
                uuid = uuid1,
                label = "Home",
                createdAt = harness.nowMs,
                updatedAt = harness.nowMs
            )
        )
        writer.captureSavedPlace(
            SavedPlaceEntity(
                uuid = uuid2,
                label = "Work",
                createdAt = harness.nowMs,
                updatedAt = harness.nowMs
            )
        )
        harness.syncPeerDao.upsertPeer(
            SyncPeerEntity(
                deviceId = peerDeviceId,
                deviceHash = "0".repeat(32),
                displayName = "Pixel 9",
                platform = SyncDeviceManifest.PLATFORM_ANDROID,
                status = SyncDeviceStatus.ACTIVE.name,
                maxManifestSeq = 12L,
                mergedManifestSeq = 10L,
                lastSeenAt = harness.nowMs
            )
        )

        SyncVaultKeys.derive(vaultId, vaultKey).use { keys ->
            val deviceHash = keys.computeDeviceHash(deviceId)
            val result = harness.publisher.publish(
                storage = harness.storage,
                keys = keys,
                deviceId = deviceId,
                displayName = "Pixel 10",
                removedDevices = listOf(removedDeviceId)
            )

            assertTrue(result.published)
            assertEquals(1L, result.manifestSeq)
            assertEquals(setOf(bucket1, bucket2), result.publishedBuckets)
            assertTrue(result.stillDirtyBuckets.isEmpty())

            // Verify persisted manifestSeq advanced to 2, buckets are clean, segments are LIVE.
            assertEquals(2L, harness.syncLocalStateDao.getState()?.nextManifestSeq)
            assertTrue(harness.syncBucketStateDao.getDirtyBuckets().isEmpty())
            val liveSeg1 = harness.syncOwnSegmentDao.getByBucketAndState(bucket1, SyncOwnSegmentStates.LIVE)
            val liveSeg2 = harness.syncOwnSegmentDao.getByBucketAndState(bucket2, SyncOwnSegmentStates.LIVE)
            assertEquals(1, liveSeg1.size)
            assertEquals(1, liveSeg2.size)

            // Decrypt and verify remote manifest and both segments end-to-end.
            val remoteManifest = readManifest(harness.storage, keys, deviceHash)
            assertNotNull(remoteManifest)
            assertEquals(1L, remoteManifest!!.manifestSeq)
            assertEquals("Pixel 10", remoteManifest.displayName)
            assertEquals(SyncDeviceStatus.ACTIVE, remoteManifest.status)
            assertEquals(mapOf(peerDeviceId to 10L), remoteManifest.coveredManifests)
            assertEquals(listOf(removedDeviceId), remoteManifest.removedDevices)
            assertEquals(setOf(bucket1, bucket2), remoteManifest.buckets.keys)

            val seg1 = readSegment(harness.storage, keys, deviceHash, bucket1, remoteManifest.buckets.getValue(bucket1))
            assertEquals(listOf(uuid1), seg1.canonicalRecords.map { it.entityKey })
            val seg2 = readSegment(harness.storage, keys, deviceHash, bucket2, remoteManifest.buckets.getValue(bucket2))
            assertEquals(listOf(uuid2), seg2.canonicalRecords.map { it.entityKey })

            // Second publish with no dirty buckets does zero PUTs and doesn't bump manifestSeq.
            harness.storage.clearRecordedOperations()
            val noop = harness.publisher.publish(
                storage = harness.storage,
                keys = keys,
                deviceId = deviceId,
                displayName = "Pixel 10"
            )
            assertFalse(noop.published)
            assertEquals(0, harness.storage.operationCount(InMemorySyncStorage.Operation.PUT))
            assertEquals(2L, harness.syncLocalStateDao.getState()?.nextManifestSeq)
        }
    }

    @Test
    fun publish_dirtyBucketWithUnchangedContentHashClearsDirtyWithoutUploading() = runTest {
        val harness = Harness()
        val writer = harness.writer(deviceId)
        val uuid1 = "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaa1"
        val bucket1 = SyncBuckets.bucketFor(SyncEntityType.SAVED_PLACE.name, uuid1)

        writer.captureSavedPlace(
            SavedPlaceEntity(uuid = uuid1, label = "Cafe", createdAt = harness.nowMs, updatedAt = harness.nowMs)
        )

        SyncVaultKeys.derive(vaultId, vaultKey).use { keys ->
            harness.publisher.publish(harness.storage, keys, deviceId, "Pixel 10")
            harness.storage.clearRecordedOperations()

            // Mark bucket dirty even though its records haven't changed.
            val state = harness.syncBucketStateDao.getBucket(bucket1)!!
            harness.syncBucketStateDao.upsertBucket(state.copy(dirty = true, contentHash = null))

            val result = harness.publisher.publish(harness.storage, keys, deviceId, "Pixel 10")
            assertFalse(result.published)
            assertEquals(setOf(bucket1), result.clearedUnchangedBuckets)
            assertEquals(0, harness.storage.operationCount(InMemorySyncStorage.Operation.PUT))
            assertEquals(false, harness.syncBucketStateDao.getBucket(bucket1)?.dirty)
            assertEquals(2L, harness.syncLocalStateDao.getState()?.nextManifestSeq)
        }
    }

    @Test
    fun publish_incrementalUpdateOnlyUploadsChangedBucketAndRetiresOldSegment() = runTest {
        val harness = Harness()
        val writer = harness.writer(deviceId)
        val (uuid1, uuid2) = twoDistinctBucketUuids()
        val bucket1 = SyncBuckets.bucketFor(SyncEntityType.SAVED_PLACE.name, uuid1)
        val bucket2 = SyncBuckets.bucketFor(SyncEntityType.SAVED_PLACE.name, uuid2)

        writer.captureSavedPlace(
            SavedPlaceEntity(uuid = uuid1, label = "Home", createdAt = harness.nowMs, updatedAt = harness.nowMs)
        )
        writer.captureSavedPlace(
            SavedPlaceEntity(uuid = uuid2, label = "Work", createdAt = harness.nowMs, updatedAt = harness.nowMs)
        )

        SyncVaultKeys.derive(vaultId, vaultKey).use { keys ->
            val deviceHash = keys.computeDeviceHash(deviceId)
            val first = harness.publisher.publish(harness.storage, keys, deviceId, "Pixel 10")
            val seg1First = first.manifest!!.buckets.getValue(bucket1).segmentId
            val seg2First = first.manifest.buckets.getValue(bucket2).segmentId

            // Edit only uuid1 (bucket1).
            harness.nowMs += 5_000L
            writer.captureSavedPlace(
                SavedPlaceEntity(uuid = uuid1, label = "Home Updated", createdAt = 1L, updatedAt = harness.nowMs)
            )
            harness.storage.clearRecordedOperations()

            val second = harness.publisher.publish(harness.storage, keys, deviceId, "Pixel 10")
            assertTrue(second.published)
            assertEquals(2L, second.manifestSeq)
            assertEquals(setOf(bucket1), second.publishedBuckets)
            // Only 2 PUTs: 1 new segment for bucket1 + 1 manifest.
            assertEquals(2, harness.storage.operationCount(InMemorySyncStorage.Operation.PUT))

            val remoteManifest = readManifest(harness.storage, keys, deviceHash)!!
            assertEquals(2L, remoteManifest.manifestSeq)
            assertNotEquals(seg1First, remoteManifest.buckets.getValue(bucket1).segmentId)
            assertEquals(seg2First, remoteManifest.buckets.getValue(bucket2).segmentId)

            // Old bucket1 segment is now RETIRED, new one is LIVE; bucket2 segment stays LIVE.
            assertEquals(SyncOwnSegmentStates.RETIRED, harness.syncOwnSegmentDao.getBySegmentId(seg1First)?.state)
            assertEquals(
                SyncOwnSegmentStates.LIVE,
                harness.syncOwnSegmentDao.getBySegmentId(remoteManifest.buckets.getValue(bucket1).segmentId)?.state
            )
            assertEquals(SyncOwnSegmentStates.LIVE, harness.syncOwnSegmentDao.getBySegmentId(seg2First)?.state)
        }
    }

    @Test
    fun publish_crashBeforeManifestPutExposesNoPartialStateAndRecoversCleanly() = runTest {
        val harness = Harness()
        val writer = harness.writer(deviceId)
        val (uuid1, uuid2) = twoDistinctBucketUuids()
        val bucket1 = SyncBuckets.bucketFor(SyncEntityType.SAVED_PLACE.name, uuid1)
        val bucket2 = SyncBuckets.bucketFor(SyncEntityType.SAVED_PLACE.name, uuid2)

        // Initial published state with uuid1 only (manifestSeq = 1).
        writer.captureSavedPlace(
            SavedPlaceEntity(uuid = uuid1, label = "Home v1", createdAt = harness.nowMs, updatedAt = harness.nowMs)
        )
        SyncVaultKeys.derive(vaultId, vaultKey).use { keys ->
            val deviceHash = keys.computeDeviceHash(deviceId)
            val initial = harness.publisher.publish(harness.storage, keys, deviceId, "Pixel 10")
            val initialManifest = initial.manifest!!

            // Now dirty BOTH bucket1 and bucket2, and crash on the 2nd segment PUT.
            harness.nowMs += 1_000L
            writer.captureSavedPlace(
                SavedPlaceEntity(uuid = uuid1, label = "Home v2", createdAt = 1L, updatedAt = harness.nowMs)
            )
            writer.captureSavedPlace(
                SavedPlaceEntity(uuid = uuid2, label = "Work v1", createdAt = harness.nowMs, updatedAt = harness.nowMs)
            )

            harness.storage.injectFault(
                operation = InMemorySyncStorage.Operation.PUT,
                fault = InMemorySyncStorage.Fault.FailPut(message = "crash on 2nd segment PUT"),
                afterCalls = 1,
                times = 1
            )

            val segCrashCaught = try {
                harness.publisher.publish(harness.storage, keys, deviceId, "Pixel 10")
                false
            } catch (_: SyncStorageException) {
                true
            }
            assertTrue("Expected SyncStorageException on 2nd segment PUT", segCrashCaught)

            // Readers still see the complete, untouched manifestSeq = 1 with NO partial bucket2!
            val manifestAfterSegCrash = readManifest(harness.storage, keys, deviceHash)!!
            assertEquals(initialManifest, manifestAfterSegCrash)
            // Both buckets stay dirty, and the uploaded 1st segment is PENDING for GC.
            assertEquals(
                setOf(bucket1, bucket2),
                harness.syncBucketStateDao.getDirtyBuckets().map {
                    it.bucket
                }.toSet()
            )
            val pendingAfterSegCrash = harness.syncOwnSegmentDao.getAll()
                .filter { it.state == SyncOwnSegmentStates.PENDING }
            assertTrue("Expected orphaned PENDING segment(s)", pendingAfterSegCrash.isNotEmpty())
            // manifestSeq was NOT incremented before segment failure.
            assertEquals(2L, harness.syncLocalStateDao.getState()?.nextManifestSeq)

            // Now fail on the manifest PUT itself!
            val manifestPath = SyncStoragePaths.deviceManifestPath(vaultId, deviceHash)
            harness.storage.injectFaultForPath(
                operation = InMemorySyncStorage.Operation.PUT,
                relativePath = manifestPath,
                fault = InMemorySyncStorage.Fault.FailPut(message = "crash on manifest PUT")
            )
            val manifestCrashCaught = try {
                harness.publisher.publish(harness.storage, keys, deviceId, "Pixel 10")
                false
            } catch (_: SyncStorageException) {
                true
            }
            assertTrue("Expected SyncStorageException on manifest PUT", manifestCrashCaught)
            // Remote manifest is STILL manifestSeq = 1, buckets STILL dirty,
            // AND nextManifestSeq WAS reserved (now 3) so retry never reuses seq 2!
            assertEquals(1L, readManifest(harness.storage, keys, deviceHash)!!.manifestSeq)
            assertEquals(3L, harness.syncLocalStateDao.getState()?.nextManifestSeq)
            assertEquals(
                setOf(bucket1, bucket2),
                harness.syncBucketStateDao.getDirtyBuckets().map {
                    it.bucket
                }.toSet()
            )

            // Recovery publish succeeds with seq = 3 and fresh segmentIds!
            val recovered = harness.publisher.publish(harness.storage, keys, deviceId, "Pixel 10")
            assertTrue(recovered.published)
            assertEquals(3L, recovered.manifestSeq)
            assertTrue(harness.syncBucketStateDao.getDirtyBuckets().isEmpty())
            val remoteRecovered = readManifest(harness.storage, keys, deviceHash)!!
            assertEquals(3L, remoteRecovered.manifestSeq)
            assertEquals(setOf(bucket1, bucket2), remoteRecovered.buckets.keys)
            // All 4 orphaned PENDING segments (2 from segment-PUT crash + 2 from manifest-PUT crash, since
            // PENDING is recorded before PUT) remain PENDING so Section 7.7 GC can clean them up after 24h.
            val stillPending = harness.syncOwnSegmentDao.getAll().filter { it.state == SyncOwnSegmentStates.PENDING }
            assertEquals(4, stillPending.size)
        }
    }

    @Test
    fun publish_editsMadeDuringUploadStayDirtyAndPublishOnNextCycle() = runTest {
        val harness = Harness()
        val writer = harness.writer(deviceId)
        val uuid1 = "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaa1"
        val bucket1 = SyncBuckets.bucketFor(SyncEntityType.SAVED_PLACE.name, uuid1)

        writer.captureSavedPlace(
            SavedPlaceEntity(uuid = uuid1, label = "Version 1", createdAt = harness.nowMs, updatedAt = harness.nowMs)
        )

        var editInjected = false
        val interceptingStorage = object : SyncStorage by harness.storage {
            override suspend fun put(relativePath: String, content: ByteArray, ifNoneMatch: Boolean): PutResult {
                val res = harness.storage.put(relativePath, content, ifNoneMatch)
                // Simulate a concurrent local edit arriving right after the segment PUT lands,
                // before post-commit bookkeeping runs!
                if (!editInjected && relativePath.endsWith(".mseg")) {
                    editInjected = true
                    harness.nowMs += 2_000L
                    writer.captureSavedPlace(
                        SavedPlaceEntity(
                            uuid = uuid1,
                            label = "Version 2 (concurrent)",
                            createdAt = 1L,
                            updatedAt = harness.nowMs
                        )
                    )
                }
                return res
            }
        }

        SyncVaultKeys.derive(vaultId, vaultKey).use { keys ->
            val deviceHash = keys.computeDeviceHash(deviceId)
            val first = harness.publisher.publish(interceptingStorage, keys, deviceId, "Pixel 10")

            assertTrue(editInjected)
            assertTrue(first.published)
            assertEquals(setOf(bucket1), first.stillDirtyBuckets)

            // Bucket MUST stay dirty because its current contentHash differs from the published snapshot!
            val stateAfterFirst = harness.syncBucketStateDao.getBucket(bucket1)!!
            assertTrue(stateAfterFirst.dirty)
            assertNotNull(stateAfterFirst.contentHash)
            assertNotNull(stateAfterFirst.publishedContentHash)
            assertNotEquals(stateAfterFirst.contentHash, stateAfterFirst.publishedContentHash)

            // Remote manifest #1 consistently contains Version 1.
            val m1 = readManifest(harness.storage, keys, deviceHash)!!
            val s1 = readSegment(harness.storage, keys, deviceHash, bucket1, m1.buckets.getValue(bucket1))
            val fields1 = (
                SyncRecordMappers.decodeSavedPlaceFields(
                    s1.canonicalRecords.single().groups.getValue(SyncGroupNames.FIELDS).value
                ) as SyncDecodeResult.Ok
                ).value
            assertEquals("Version 1", fields1.label)

            // Next cycle publishes Version 2 and clears dirty!
            val second = harness.publisher.publish(harness.storage, keys, deviceId, "Pixel 10")
            assertTrue(second.published)
            assertEquals(2L, second.manifestSeq)
            assertTrue(second.stillDirtyBuckets.isEmpty())
            assertFalse(harness.syncBucketStateDao.getBucket(bucket1)!!.dirty)

            val m2 = readManifest(harness.storage, keys, deviceHash)!!
            val s2 = readSegment(harness.storage, keys, deviceHash, bucket1, m2.buckets.getValue(bucket1))
            val fields2 = (
                SyncRecordMappers.decodeSavedPlaceFields(
                    s2.canonicalRecords.single().groups.getValue(SyncGroupNames.FIELDS).value
                ) as SyncDecodeResult.Ok
                ).value
            assertEquals("Version 2 (concurrent)", fields2.label)
        }
    }

    @Test
    fun publish_initialEmptyVaultAndLeftStatusPublishManifestWithoutSegments() = runTest {
        val harness = Harness()
        SyncVaultKeys.derive(vaultId, vaultKey).use { keys ->
            val deviceHash = keys.computeDeviceHash(deviceId)

            // First publish on an empty vault publishes manifestSeq = 1 with empty buckets map.
            val initial = harness.publisher.publish(harness.storage, keys, deviceId, "Pixel 10")
            assertTrue(initial.published)
            assertEquals(1L, initial.manifestSeq)
            assertTrue(initial.manifest!!.buckets.isEmpty())
            assertEquals(1, harness.storage.operationCount(InMemorySyncStorage.Operation.PUT))

            // Turning sync off publishes LEFT manifest without re-uploading any segments.
            val left = harness.publisher.publish(
                storage = harness.storage,
                keys = keys,
                deviceId = deviceId,
                displayName = "Pixel 10",
                status = SyncDeviceStatus.LEFT
            )
            assertTrue(left.published)
            assertEquals(2L, left.manifestSeq)
            val remote = readManifest(harness.storage, keys, deviceHash)!!
            assertEquals(SyncDeviceStatus.LEFT, remote.status)
            assertEquals(2L, remote.manifestSeq)
        }
    }

    @Test
    fun vaultPointerAndWireCompression_roundTripAndEnforceDecompressionBound() {
        SyncVaultKeys.derive(vaultId, vaultKey).use { keys ->
            val pointer = SyncVaultPointer(vaultId = vaultId, mac = keys.computeVaultPointerMac())
            val parsed = SyncVaultPointer.fromCanonicalBytes(pointer.toCanonicalBytes())
            assertEquals(pointer, parsed)
        }

        val largeZeros = ByteArray(10_000)
        val compressed = SyncWireCompression.gzip(largeZeros)
        val decompressed = SyncWireCompression.gunzip(compressed, maxUncompressedBytes = 10_000)
        assertEquals(10_000, decompressed.size)

        val exceeded = try {
            SyncWireCompression.gunzip(compressed, maxUncompressedBytes = 1_024)
            false
        } catch (_: IOException) {
            true
        }
        assertTrue("Expected IOException when gunzip exceeds maxUncompressedBytes", exceeded)
    }
}
