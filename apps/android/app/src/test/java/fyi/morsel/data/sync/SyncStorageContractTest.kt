package fyi.morsel.data.sync

import java.io.ByteArrayInputStream
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Shared contract test suite for all [SyncStorage] implementations (specs/device-sync.md Phase 3.1 & 3.7).
 * Both [InMemorySyncStorage] and `WebDavSyncStorage` run this exact suite.
 */
abstract class SyncStorageContractTest {

    protected abstract fun createStorage(): SyncStorage

    protected open fun tearDownStorage() = Unit

    @After
    fun tearDown() {
        tearDownStorage()
    }

    @Test
    fun probe_succeedsAndPopulatesServerDate() = runTest {
        val storage = createStorage()
        val result = storage.probe()
        assertTrue("Expected SyncProbeResult.Success, got $result", result is SyncProbeResult.Success)
        val success = result as SyncProbeResult.Success
        assertNotNull(success.serverDateEpochMs)
        assertEquals(success.serverDateEpochMs, storage.lastServerDateEpochMs)
    }

    @Test
    fun missingPaths_returnNullForGetOpenStreamAndHead() = runTest {
        val storage = createStorage()
        assertNull(storage.get("morsel-vault.json"))
        assertNull(storage.openStream("morsel-vault.json"))
        assertNull(storage.head("morsel-vault.json"))
        assertNull(
            storage.get("vaults/550e8400-e29b-41d4-a716-446655440000/devices/0123456789abcdef0123456789abcdef.mdev")
        )
    }

    @Test
    fun putGetHeadOpenStream_roundTripsBytesAndUpdatesMetadata() = runTest {
        val storage = createStorage()
        val path = SyncStoragePaths.VAULT_POINTER_PATH
        val payload = """{"protocolVersion":1}""".toByteArray(Charsets.UTF_8)

        val put1 = storage.put(path, payload)
        assertTrue(put1 is PutResult.Success)
        assertArrayEquals(payload, storage.get(path))
        val streamed = storage.openStream(path)?.use { it.readBytes() }
        assertArrayEquals(payload, streamed)

        val meta1 = storage.head(path)
        assertNotNull(meta1)
        assertEquals("morsel-vault.json", meta1!!.name)
        assertEquals(payload.size.toLong(), meta1.length)
        assertFalse(meta1.isCollection)
        assertNotNull(meta1.etag)

        val updated = """{"protocolVersion":1,"vaultId":"550e8400-e29b-41d4-a716-446655440000"}""".toByteArray()
        val put2 = storage.put(path, updated)
        assertTrue(put2 is PutResult.Success)
        assertArrayEquals(updated, storage.get(path))
        val meta2 = storage.head(path)!!
        assertEquals(updated.size.toLong(), meta2.length)
        assertNotEquals(meta1.etag, meta2.etag)
    }

    @Test
    fun put_emptyByteArrayRoundTrips() = runTest {
        val storage = createStorage()
        val path = "vaults/550e8400-e29b-41d4-a716-446655440000/blobs/aa/${"a".repeat(64)}.mblob"
        val empty = ByteArray(0)

        val result = storage.put(path, empty)
        assertTrue(result is PutResult.Success)
        assertArrayEquals(empty, storage.get(path))
        assertEquals(0L, storage.head(path)?.length)
    }

    @Test
    fun putStream_roundTripsContentAndCreatesMissingCollectionsLazily() = runTest {
        val storage = createStorage()
        val vaultId = "550e8400-e29b-41d4-a716-446655440000"
        val blobId = "0123456789abcdef".repeat(4)
        val path = SyncStoragePaths.blobPath(vaultId, blobId)
        val payload = ByteArray(128 * 1024) { idx -> (idx * 31 + 7).toByte() }

        val putResult = storage.putStream(
            relativePath = path,
            contentLength = payload.size.toLong(),
            openSource = { ByteArrayInputStream(payload) }
        )
        assertTrue(putResult is PutResult.Success)
        assertArrayEquals(payload, storage.get(path))
        assertArrayEquals(payload, storage.openStream(path)?.use { it.readBytes() })
        assertEquals(payload.size.toLong(), storage.head(path)?.length)
    }

    @Test
    fun put_ifNoneMatchSucceedsWhenAbsentAndReturnsPreconditionFailedWhenPresent() = runTest {
        val storage = createStorage()
        val path = SyncStoragePaths.VAULT_POINTER_PATH
        val first = "first".toByteArray()
        val second = "second".toByteArray()

        assertTrue(storage.put(path, first, ifNoneMatch = true) is PutResult.Success)
        val conflict = storage.put(path, second, ifNoneMatch = true)
        assertEquals(PutResult.PreconditionFailed, conflict)
        assertArrayEquals(first, storage.get(path))
    }

    @Test
    fun list_returnsDirectChildrenOnlyExcludesSelfAndMissingCollectionReturnsEmpty() = runTest {
        val storage = createStorage()
        val vaultId = "550e8400-e29b-41d4-a716-446655440000"
        val deviceA = "0000000000000000000000000000000a"
        val deviceB = "0000000000000000000000000000000b"
        val segId = "11111111111111111111111111111111"

        assertTrue(storage.list(SyncStoragePaths.devicesCollection(vaultId)).isEmpty())

        storage.put(SyncStoragePaths.VAULT_POINTER_PATH, "ptr".toByteArray())
        storage.put(SyncStoragePaths.deviceManifestPath(vaultId, deviceB), "manifest-b".toByteArray())
        storage.put(SyncStoragePaths.deviceManifestPath(vaultId, deviceA), "manifest-a".toByteArray())
        storage.put(SyncStoragePaths.segmentPath(vaultId, deviceA, "3f", segId), "seg-3f".toByteArray())

        val devices = storage.list(SyncStoragePaths.devicesCollection(vaultId))
        assertEquals(listOf("$deviceA.mdev", "$deviceB.mdev"), devices.map { it.name })
        assertTrue(devices.none { it.isCollection })
        assertTrue(devices.all { it.length > 0L && it.etag != null })

        val vaultChildren = storage.list(SyncStoragePaths.vaultRoot(vaultId))
        assertEquals(listOf("devices", "segments"), vaultChildren.map { it.name })
        assertTrue(vaultChildren.all { it.isCollection })

        val rootChildren = storage.list("")
        assertEquals(listOf("morsel-vault.json", "vaults"), rootChildren.map { it.name })
    }

    @Test
    fun delete_removesFileRecursivelyRemovesCollectionAndIsIdempotent() = runTest {
        val storage = createStorage()
        val vaultId = "550e8400-e29b-41d4-a716-446655440000"
        val deviceA = "0000000000000000000000000000000a"
        val seg1 = "11111111111111111111111111111111"
        val seg2 = "22222222222222222222222222222222"

        // Idempotent delete on missing path.
        storage.delete("vaults/$vaultId/devices/$deviceA.mdev")

        val manifestPath = SyncStoragePaths.deviceManifestPath(vaultId, deviceA)
        val seg1Path = SyncStoragePaths.segmentPath(vaultId, deviceA, "00", seg1)
        val seg2Path = SyncStoragePaths.segmentPath(vaultId, deviceA, "ff", seg2)
        storage.put(manifestPath, "m".toByteArray())
        storage.put(seg1Path, "s1".toByteArray())
        storage.put(seg2Path, "s2".toByteArray())

        // Delete single file.
        storage.delete(manifestPath)
        assertNull(storage.get(manifestPath))
        assertNotNull(storage.get(seg1Path))

        // Delete entire collection recursively.
        storage.delete(SyncStoragePaths.deviceSegmentsCollection(vaultId, deviceA))
        assertNull(storage.get(seg1Path))
        assertNull(storage.get(seg2Path))
        assertTrue(storage.list(SyncStoragePaths.deviceSegmentsCollection(vaultId, deviceA)).isEmpty())

        // Idempotent second delete.
        storage.delete(SyncStoragePaths.deviceSegmentsCollection(vaultId, deviceA))
    }

    @Test
    fun pathValidation_rejectsInvalidPathsOnEveryMethod() = runTest {
        val storage = createStorage()
        val invalidObjectPaths = listOf(
            "",
            "/leading-slash",
            "trailing-slash/",
            "a/../b",
            "a/./b",
            "a//b",
            "UPPERCASE.json",
            "space in name.json",
            "a".repeat(257)
        )
        for (bad in invalidObjectPaths) {
            assertThrowsIllegalArgument("get($bad)") { storage.get(bad) }
            assertThrowsIllegalArgument("openStream($bad)") { storage.openStream(bad) }
            assertThrowsIllegalArgument("head($bad)") { storage.head(bad) }
            assertThrowsIllegalArgument("put($bad)") { storage.put(bad, ByteArray(1)) }
            assertThrowsIllegalArgument("putStream($bad)") {
                storage.putStream(bad, 1L) { ByteArrayInputStream(ByteArray(1)) }
            }
            assertThrowsIllegalArgument("delete($bad)") { storage.delete(bad) }
            if (bad.isNotEmpty()) {
                assertThrowsIllegalArgument("list($bad)") { storage.list(bad) }
            }
        }
    }

    private suspend fun assertThrowsIllegalArgument(label: String, block: suspend () -> Unit) {
        val threw = try {
            block()
            false
        } catch (_: IllegalArgumentException) {
            true
        }
        assertTrue("Expected IllegalArgumentException for $label", threw)
    }
}
