package fyi.morsel.data.sync

import java.io.ByteArrayInputStream
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Runs the shared [SyncStorageContractTest] suite against [InMemorySyncStorage] and verifies
 * fault injection (truncated reads, `404`s, failed `PUT`s, corruption) and deterministic helpers.
 */
class InMemorySyncStorageTest : SyncStorageContractTest() {

    override fun createStorage(): SyncStorage = InMemorySyncStorage()

    @Test
    fun faultInjection_truncatedReadTruncatesGetAndStreamThenRecovers() = runTest {
        val storage = InMemorySyncStorage()
        val path = "vaults/550e8400-e29b-41d4-a716-446655440000/devices/0000000000000000000000000000000a.mdev"
        val full = ByteArray(100) { it.toByte() }
        storage.put(path, full)

        // One-shot clean early EOF on GET.
        storage.injectFaultForPath(
            operation = InMemorySyncStorage.Operation.GET,
            relativePath = path,
            fault = InMemorySyncStorage.Fault.TruncatedRead(maxBytes = 25, throwOnEof = false)
        )
        assertArrayEquals(full.copyOf(25), storage.get(path))
        // Next GET succeeds with full bytes.
        assertArrayEquals(full, storage.get(path))

        // Mid-stream IOException on OPEN_STREAM after reading prefix.
        storage.injectFaultForPath(
            operation = InMemorySyncStorage.Operation.OPEN_STREAM,
            relativePath = path,
            fault = InMemorySyncStorage.Fault.TruncatedRead(maxBytes = 10, throwOnEof = true)
        )
        val stream = storage.openStream(path)!!
        val firstChunk = ByteArray(10)
        assertEquals(10, stream.read(firstChunk))
        assertArrayEquals(full.copyOf(10), firstChunk)
        val threw = try {
            stream.read()
            false
        } catch (e: SyncStorageException) {
            e.kind == SyncStorageErrorKind.TRANSIENT
        }
        assertTrue("Expected TRANSIENT SyncStorageException after truncated stream prefix", threw)
    }

    @Test
    fun faultInjection_notFoundHidesExistingFileOnceThenRecovers() = runTest {
        val storage = InMemorySyncStorage()
        val path = "vaults/550e8400-e29b-41d4-a716-446655440000/segments/0000000000000000000000000000000a/" +
            "3f-11111111111111111111111111111111.mseg"
        val payload = "segment-bytes".toByteArray()
        storage.put(path, payload)

        storage.injectFaultForPath(
            operation = InMemorySyncStorage.Operation.GET,
            relativePath = path,
            fault = InMemorySyncStorage.Fault.NotFound
        )
        storage.injectFaultForPath(
            operation = InMemorySyncStorage.Operation.HEAD,
            relativePath = path,
            fault = InMemorySyncStorage.Fault.NotFound
        )
        assertNull(storage.get(path))
        assertNull(storage.head(path))

        // Recovers on subsequent reads.
        assertArrayEquals(payload, storage.get(path))
        assertNotNull(storage.head(path))
    }

    @Test
    fun faultInjection_failPutAfterCallsLeavesNoPartialState() = runTest {
        val storage = InMemorySyncStorage()
        val vaultId = "550e8400-e29b-41d4-a716-446655440000"
        val deviceHash = "0000000000000000000000000000000a"
        val seg1 = SyncStoragePaths.segmentPath(vaultId, deviceHash, "01", "1".repeat(32))
        val seg2 = SyncStoragePaths.segmentPath(vaultId, deviceHash, "02", "2".repeat(32))
        val manifest = SyncStoragePaths.deviceManifestPath(vaultId, deviceHash)

        // Allow 1 PUT (seg1), then fail the 2nd PUT (seg2) atomically.
        storage.injectFault(
            operation = InMemorySyncStorage.Operation.PUT,
            fault = InMemorySyncStorage.Fault.FailPut(SyncStorageErrorKind.TRANSIENT, "simulated crash"),
            afterCalls = 1,
            times = 1
        )
        assertTrue(storage.put(seg1, "s1".toByteArray()) is PutResult.Success)
        val failed = try {
            storage.put(seg2, "s2".toByteArray())
            false
        } catch (e: SyncStorageException) {
            e.kind == SyncStorageErrorKind.TRANSIENT
        }
        assertTrue(failed)
        assertNull(storage.rawBytes(seg2))
        assertNull(storage.rawBytes(manifest))

        // Also verify PUT_STREAM failure leaves no object behind.
        storage.injectFaultForPath(
            operation = InMemorySyncStorage.Operation.PUT_STREAM,
            relativePath = seg2,
            fault = InMemorySyncStorage.Fault.FailPut()
        )
        val streamFailed = try {
            storage.putStream(seg2, 2L) { ByteArrayInputStream("s2".toByteArray()) }
            false
        } catch (_: SyncStorageException) {
            true
        }
        assertTrue(streamFailed)
        assertNull(storage.rawBytes(seg2))
    }

    @Test
    fun faultInjection_corruptBytesAndReadOnlyAndClockSkewWorkDeterministically() = runTest {
        val fixedClock = Clock.fixed(Instant.ofEpochMilli(1_750_000_000_000L), ZoneOffset.UTC)
        val storage = InMemorySyncStorage(clock = fixedClock)
        val path = SyncStoragePaths.VAULT_POINTER_PATH
        storage.put(path, byteArrayOf(1, 2, 3, 4))

        storage.injectFaultForPath(
            operation = InMemorySyncStorage.Operation.GET,
            relativePath = path,
            fault = InMemorySyncStorage.Fault.CorruptBytes { bytes ->
                bytes.copyOf().also { it[0] = (it[0].toInt() xor 0xFF).toByte() }
            }
        )
        assertArrayEquals(byteArrayOf(0xFE.toByte(), 2, 3, 4), storage.get(path))
        // Underlying stored bytes remain unmodified.
        assertArrayEquals(byteArrayOf(1, 2, 3, 4), storage.get(path))

        // Server Date skew + custom lastModified for GC tests.
        storage.serverDateOverrideEpochMs = 1_750_000_999_000L
        assertEquals(1_750_000_999_000L, (storage.probe() as SyncProbeResult.Success).serverDateEpochMs)
        storage.setLastModified(path, 1_700_000_000_000L)
        assertEquals(1_700_000_000_000L, storage.head(path)?.lastModifiedEpochMs)

        // Read-only mode.
        storage.readOnly = true
        val roProbe = storage.probe()
        assertEquals(SyncProbeFailureReason.READ_ONLY, (roProbe as SyncProbeResult.Failure).reason)
        val roWriteFailed = try {
            storage.put(path, byteArrayOf(9))
            false
        } catch (e: SyncStorageException) {
            e.kind == SyncStorageErrorKind.READ_ONLY
        }
        assertTrue(roWriteFailed)

        // Operation counts tracked accurately.
        assertEquals(2, storage.operationCount(InMemorySyncStorage.Operation.GET, path))
        assertEquals(2, storage.operationCount(InMemorySyncStorage.Operation.PROBE))
    }

    @Test
    fun storagePaths_buildsCanonicalPathsAndDetectsHiddenOrTemporaryEntries() {
        val vaultId = "550e8400-e29b-41d4-a716-446655440000"
        val deviceHash = "0123456789abcdef0123456789abcdef"
        val segmentId = "fedcba9876543210fedcba9876543210"
        val blobId = "ab" + "0".repeat(62)

        assertEquals(
            "vaults/$vaultId/devices/$deviceHash.mdev",
            SyncStoragePaths.deviceManifestPath(vaultId, deviceHash)
        )
        assertEquals(
            "devices/$deviceHash.mdev",
            SyncStoragePaths.vaultRelativeManifestPath(deviceHash)
        )
        assertEquals(
            "vaults/$vaultId/segments/$deviceHash/3f-$segmentId.mseg",
            SyncStoragePaths.segmentPath(vaultId, deviceHash, "3f", segmentId)
        )
        assertEquals(
            "segments/$deviceHash/3f-$segmentId.mseg",
            SyncStoragePaths.vaultRelativeSegmentPath(deviceHash, "3f", segmentId)
        )
        assertEquals(
            "vaults/$vaultId/blobs/ab/$blobId.mblob",
            SyncStoragePaths.blobPath(vaultId, blobId)
        )
        assertEquals(
            "blobs/ab/$blobId.mblob",
            SyncStoragePaths.vaultRelativeBlobPath(blobId)
        )
        assertTrue(SyncStoragePaths.isHiddenOrTemporaryName(".DS_Store"))
        assertTrue(SyncStoragePaths.isHiddenOrTemporaryName("foo.mseg.part"))
        assertTrue(SyncStoragePaths.isHiddenOrTemporaryName("bar.tmp"))
        assertFalse(SyncStoragePaths.isHiddenOrTemporaryName("$deviceHash.mdev"))
    }
}
