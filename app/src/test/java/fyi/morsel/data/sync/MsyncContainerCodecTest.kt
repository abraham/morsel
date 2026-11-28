package fyi.morsel.data.sync

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class MsyncContainerCodecTest {
    @Serializable
    private data class MsyncVectorFile(
        val protocolVersion: Int,
        val exactCases: List<ExactCase>,
        val patternCases: List<PatternCase>
    )

    @Serializable
    private data class ExactCase(
        val name: String,
        val fileType: String,
        val vaultId: String,
        val vaultKeyHex: String,
        val fileSaltHex: String,
        val relativePath: String,
        val plaintextHex: String,
        val expectedHeaderHex: String,
        val expectedCiphertextHex: String,
        val expectedCiphertextLength: Long,
        val expectedCiphertextSha256: String
    )

    @Serializable
    private data class PatternCase(
        val name: String,
        val fileType: String,
        val vaultId: String,
        val vaultKeyHex: String,
        val fileSaltHex: String,
        val relativePath: String,
        val plaintextLength: Int,
        val byteModulus: Int,
        val expectedChunkCount: Long,
        val expectedHeaderHex: String,
        val expectedCiphertextLength: Long,
        val expectedCiphertextSha256: String,
        val expectedLast32BytesHex: String
    )

    private val vaultId = "550e8400-e29b-41d4-a716-446655440000"
    private val vaultKey = hex("000102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f")
    private val manifestPath = "devices/0123456789abcdef0123456789abcdef.mdev"
    private val segmentPath = "segments/0123456789abcdef0123456789abcdef/3f-fedcba9876543210fedcba9876543210.mseg"
    private val otherSegmentPath = "segments/0123456789abcdef0123456789abcdef/3f-00000000000000000000000000000001.mseg"
    private val blobPath = "blobs/ab/abcdef0123456789abcdef0123456789abcdef0123456789abcdef0123456789.mblob"

    @Test
    fun goldenVectors_matchEncodeAndDecodeByteForByte() {
        val stream = checkNotNull(javaClass.classLoader?.getResourceAsStream("sync/vectors/msync001.json")) {
            "Missing sync/vectors/msync001.json test resource"
        }
        val vectors = stream.bufferedReader(Charsets.UTF_8).use {
            Json.decodeFromString<MsyncVectorFile>(it.readText())
        }
        assertEquals(SyncKeyHierarchy.PROTOCOL_VERSION, vectors.protocolVersion)

        for (case in vectors.exactCases) {
            val fileType = SyncFileType.valueOf(case.fileType)
            val plaintext = hex(case.plaintextHex)
            val salt = hex(case.fileSaltHex)

            SyncVaultKeys.derive(case.vaultId, hex(case.vaultKeyHex)).use { keys ->
                val (ciphertext, encMeta) = MsyncContainerCodec.encryptBytes(
                    keys = keys,
                    fileType = fileType,
                    relativePath = case.relativePath,
                    plaintext = plaintext,
                    fileSalt = salt
                )
                assertEquals("${case.name}: header", case.expectedHeaderHex, encode(ciphertext.copyOfRange(0, 71)))
                assertEquals("${case.name}: ciphertext", case.expectedCiphertextHex, encode(ciphertext))
                assertEquals("${case.name}: length", case.expectedCiphertextLength, encMeta.ciphertextLength)
                assertEquals("${case.name}: sha256", case.expectedCiphertextSha256, encMeta.ciphertextSha256)

                val (decrypted, decMeta) = MsyncContainerCodec.decryptBytes(
                    keys = keys,
                    fileType = fileType,
                    relativePath = case.relativePath,
                    ciphertext = ciphertext,
                    expectedCiphertextLength = case.expectedCiphertextLength,
                    expectedCiphertextSha256 = case.expectedCiphertextSha256
                )
                assertArrayEquals("${case.name}: roundtrip plaintext", plaintext, decrypted)
                assertEquals(plaintext.size.toLong(), decMeta.totalPlaintextBytes)
                assertEquals(case.expectedCiphertextSha256, decMeta.ciphertextSha256)
            }
        }

        for (case in vectors.patternCases) {
            val fileType = SyncFileType.valueOf(case.fileType)
            val plaintext = ByteArray(case.plaintextLength) { (it % case.byteModulus).toByte() }
            val salt = hex(case.fileSaltHex)

            SyncVaultKeys.derive(case.vaultId, hex(case.vaultKeyHex)).use { keys ->
                val (ciphertext, encMeta) = MsyncContainerCodec.encryptBytes(
                    keys = keys,
                    fileType = fileType,
                    relativePath = case.relativePath,
                    plaintext = plaintext,
                    fileSalt = salt
                )
                assertEquals("${case.name}: chunkCount", case.expectedChunkCount, encMeta.chunkCount)
                assertEquals("${case.name}: header", case.expectedHeaderHex, encode(ciphertext.copyOfRange(0, 71)))
                assertEquals("${case.name}: length", case.expectedCiphertextLength, encMeta.ciphertextLength)
                assertEquals("${case.name}: sha256", case.expectedCiphertextSha256, encMeta.ciphertextSha256)
                assertEquals(
                    "${case.name}: last32",
                    case.expectedLast32BytesHex,
                    encode(ciphertext.copyOfRange(ciphertext.size - 32, ciphertext.size))
                )

                val (decrypted, _) = MsyncContainerCodec.decryptBytes(
                    keys = keys,
                    fileType = fileType,
                    relativePath = case.relativePath,
                    ciphertext = ciphertext,
                    expectedCiphertextLength = case.expectedCiphertextLength,
                    expectedCiphertextSha256 = case.expectedCiphertextSha256
                )
                assertArrayEquals("${case.name}: roundtrip plaintext", plaintext, decrypted)
            }
        }
    }

    @Test
    fun encrypt_usesFreshRandomSaltOnEveryWrite() {
        SyncVaultKeys.derive(vaultId, vaultKey).use { keys ->
            val plaintext = "same payload".toByteArray(Charsets.UTF_8)
            val (first, _) = MsyncContainerCodec.encryptBytes(keys, SyncFileType.MANIFEST, manifestPath, plaintext)
            val (second, _) = MsyncContainerCodec.encryptBytes(keys, SyncFileType.MANIFEST, manifestPath, plaintext)

            assertFalse(first.copyOfRange(27, 59).contentEquals(second.copyOfRange(27, 59)))
            assertFalse(first.contentEquals(second))
        }
    }

    @Test
    fun tamper_headerBodyTagSwapOrTrailingBytesFailClosed() {
        SyncVaultKeys.derive(vaultId, vaultKey).use { keys ->
            // Multi-chunk segment (2 chunks: 65536 + 100 bytes).
            val plaintext = ByteArray(MsyncContainerCodec.CHUNK_PLAINTEXT_SIZE + 100) { (it % 199).toByte() }
            val (ciphertext, meta) = MsyncContainerCodec.encryptBytes(
                keys = keys,
                fileType = SyncFileType.SEGMENT,
                relativePath = segmentPath,
                plaintext = plaintext
            )

            // Flip a byte in fileSalt (header byte 30) -> GCM auth fails -> INTEGRITY on .mseg.
            assertFailureKind(SyncContainerFailureKind.INTEGRITY) {
                MsyncContainerCodec.decryptBytes(
                    keys,
                    SyncFileType.SEGMENT,
                    segmentPath,
                    flipByte(ciphertext, 30)
                )
            }

            // Flip a byte in chunk 0 ciphertext -> INTEGRITY on .mseg.
            assertFailureKind(SyncContainerFailureKind.INTEGRITY) {
                MsyncContainerCodec.decryptBytes(
                    keys,
                    SyncFileType.SEGMENT,
                    segmentPath,
                    flipByte(ciphertext, 71 + 42)
                )
            }

            // Flip a byte in chunk 1 tag (final byte) -> INTEGRITY on .mseg.
            assertFailureKind(SyncContainerFailureKind.INTEGRITY) {
                MsyncContainerCodec.decryptBytes(
                    keys,
                    SyncFileType.SEGMENT,
                    segmentPath,
                    flipByte(ciphertext, ciphertext.lastIndex)
                )
            }

            // Append a trailing byte -> INTEGRITY.
            assertFailureKind(SyncContainerFailureKind.INTEGRITY) {
                MsyncContainerCodec.decryptBytes(
                    keys,
                    SyncFileType.SEGMENT,
                    segmentPath,
                    ciphertext + byteArrayOf(0)
                )
            }

            // Wrong expected SHA-256 -> INTEGRITY.
            val wrongHash = "0".repeat(64)
            assertFailureKind(SyncContainerFailureKind.INTEGRITY) {
                MsyncContainerCodec.decryptBytes(
                    keys = keys,
                    fileType = SyncFileType.SEGMENT,
                    relativePath = segmentPath,
                    ciphertext = ciphertext,
                    expectedCiphertextLength = meta.ciphertextLength,
                    expectedCiphertextSha256 = wrongHash
                )
            }

            // Wrong expected length -> INTEGRITY.
            assertFailureKind(SyncContainerFailureKind.INTEGRITY) {
                MsyncContainerCodec.decryptBytes(
                    keys = keys,
                    fileType = SyncFileType.SEGMENT,
                    relativePath = segmentPath,
                    ciphertext = ciphertext,
                    expectedCiphertextLength = meta.ciphertextLength + 1L
                )
            }

            // Swapping two identical-length chunks fails due to chunk index in nonce + AAD.
            val twoFullChunks = ByteArray(MsyncContainerCodec.CHUNK_PLAINTEXT_SIZE * 2) { (it % 233).toByte() }
            val (twoChunkCipher, _) = MsyncContainerCodec.encryptBytes(
                keys,
                SyncFileType.SEGMENT,
                segmentPath,
                twoFullChunks
            )
            val chunkLen = MsyncContainerCodec.CHUNK_PLAINTEXT_SIZE + MsyncContainerCodec.GCM_TAG_BYTES
            val swapped = twoChunkCipher.copyOf()
            twoChunkCipher.copyInto(
                swapped,
                destinationOffset = 71,
                startIndex = 71 + chunkLen,
                endIndex =
                    71 + 2 * chunkLen
            )
            twoChunkCipher.copyInto(
                swapped,
                destinationOffset = 71 + chunkLen,
                startIndex = 71,
                endIndex =
                    71 + chunkLen
            )
            assertFailureKind(SyncContainerFailureKind.INTEGRITY) {
                MsyncContainerCodec.decryptBytes(keys, SyncFileType.SEGMENT, segmentPath, swapped)
            }
        }
    }

    @Test
    fun truncationAndTransportError_classifyAsTransientWhereasCompleteAuthFailureDiffersByType() {
        SyncVaultKeys.derive(vaultId, vaultKey).use { keys ->
            val plaintext = ByteArray(MsyncContainerCodec.CHUNK_PLAINTEXT_SIZE + 50) { it.toByte() }
            val (segCipher, _) = MsyncContainerCodec.encryptBytes(keys, SyncFileType.SEGMENT, segmentPath, plaintext)
            val (devCipher, _) = MsyncContainerCodec.encryptBytes(keys, SyncFileType.MANIFEST, manifestPath, plaintext)
            val (blobCipher, _) = MsyncContainerCodec.encryptBytes(keys, SyncFileType.BLOB, blobPath, plaintext)

            // Truncation in header, chunk 0, and final byte -> all TRANSIENT.
            for (cut in listOf(0, 10, 70, 71, 500, segCipher.size - 1)) {
                assertFailureKind(SyncContainerFailureKind.TRANSIENT) {
                    MsyncContainerCodec.decryptBytes(
                        keys,
                        SyncFileType.SEGMENT,
                        segmentPath,
                        segCipher.copyOfRange(0, cut)
                    )
                }
            }

            // Corrupted chunk 0 combined with truncation in chunk 1 -> still TRANSIENT (short download).
            val corruptedAndTruncated = flipByte(segCipher, 80).copyOfRange(0, segCipher.size - 5)
            assertFailureKind(SyncContainerFailureKind.TRANSIENT) {
                MsyncContainerCodec.decryptBytes(keys, SyncFileType.SEGMENT, segmentPath, corruptedAndTruncated)
            }

            // Transport IOException mid-stream -> TRANSIENT.
            val failingStream = object : InputStream() {
                var count = 0
                override fun read(): Int {
                    if (count >= 100) throw IOException("simulated reset")
                    return segCipher[count++].toInt() and 0xFF
                }
            }
            assertFailureKind(SyncContainerFailureKind.TRANSIENT) {
                MsyncContainerCodec.decryptStream(
                    keys = keys,
                    fileType = SyncFileType.SEGMENT,
                    relativePath = segmentPath,
                    ciphertextInput = failingStream,
                    plaintextOutput = ByteArrayOutputStream()
                )
            }

            // Complete-length auth failure on immutable .mseg -> immediate INTEGRITY.
            assertFailureKind(SyncContainerFailureKind.INTEGRITY) {
                MsyncContainerCodec.decryptBytes(keys, SyncFileType.SEGMENT, segmentPath, flipByte(segCipher, 80))
            }

            // Complete-length auth failure on overwritable .mdev and .mblob -> TORN_OR_INTEGRITY.
            assertFailureKind(SyncContainerFailureKind.TORN_OR_INTEGRITY) {
                MsyncContainerCodec.decryptBytes(keys, SyncFileType.MANIFEST, manifestPath, flipByte(devCipher, 80))
            }
            assertFailureKind(SyncContainerFailureKind.TORN_OR_INTEGRITY) {
                MsyncContainerCodec.decryptBytes(keys, SyncFileType.BLOB, blobPath, flipByte(blobCipher, 80))
            }

            // Torn-read escalation policy: requires >= 3 attempts spanning >= 1 hour.
            assertFalse(SyncContainerFailureKind.TORN_OR_INTEGRITY.shouldSurfaceIntegrityError(2, 3_600_000L))
            assertFalse(SyncContainerFailureKind.TORN_OR_INTEGRITY.shouldSurfaceIntegrityError(3, 3_599_999L))
            assertTrue(SyncContainerFailureKind.TORN_OR_INTEGRITY.shouldSurfaceIntegrityError(3, 3_600_000L))
            assertTrue(SyncContainerFailureKind.INTEGRITY.shouldSurfaceIntegrityError(1, 0L))
            assertFalse(SyncContainerFailureKind.TRANSIENT.shouldSurfaceIntegrityError(10, 86_400_000L))
        }
    }

    @Test
    fun crossPathCrossTypeAndCrossVaultSubstitution_areRejected() {
        val otherVaultId = "6ba7b810-9dad-41d1-80b4-00c04fd430c8"
        SyncVaultKeys.derive(vaultId, vaultKey).use { keys ->
            val payload = "secret meal record".toByteArray(Charsets.UTF_8)
            val (segCipher, _) = MsyncContainerCodec.encryptBytes(keys, SyncFileType.SEGMENT, segmentPath, payload)
            val (devCipher, _) = MsyncContainerCodec.encryptBytes(keys, SyncFileType.MANIFEST, manifestPath, payload)

            // Cross-path (same type, different segment path) -> INTEGRITY.
            assertFailureKind(SyncContainerFailureKind.INTEGRITY) {
                MsyncContainerCodec.decryptBytes(keys, SyncFileType.SEGMENT, otherSegmentPath, segCipher)
            }

            // Cross-type: decrypting .mseg ciphertext under a .mdev path fails auth (TORN_OR_INTEGRITY on .mdev).
            assertFailureKind(SyncContainerFailureKind.TORN_OR_INTEGRITY) {
                MsyncContainerCodec.decryptBytes(keys, SyncFileType.MANIFEST, manifestPath, segCipher)
            }

            // Cross-type: decrypting .mdev ciphertext under a .mseg path fails auth (INTEGRITY on .mseg).
            assertFailureKind(SyncContainerFailureKind.INTEGRITY) {
                MsyncContainerCodec.decryptBytes(keys, SyncFileType.SEGMENT, segmentPath, devCipher)
            }

            // Cross-type: passing a .mseg path with SyncFileType.MANIFEST is rejected before decrypting.
            assertThrows(IllegalArgumentException::class.java) {
                MsyncContainerCodec.decryptBytes(keys, SyncFileType.MANIFEST, segmentPath, segCipher)
            }
            assertThrows(IllegalArgumentException::class.java) {
                MsyncContainerCodec.decryptBytes(keys, SyncFileType.BLOB, "blobs/ff/${"a".repeat(64)}.mblob", segCipher)
            }

            // Cross-vault: header vaultId mismatch -> INTEGRITY before decrypting.
            SyncVaultKeys.derive(otherVaultId, vaultKey).use { otherVaultKeys ->
                assertFailureKind(SyncContainerFailureKind.INTEGRITY) {
                    MsyncContainerCodec.decryptBytes(otherVaultKeys, SyncFileType.SEGMENT, segmentPath, segCipher)
                }
            }
        }
    }

    @Test
    fun headerValidation_rejectsBadMagicVersionSuiteChunkSizeAndOversizedPayloadsBeforeDecrypting() {
        SyncVaultKeys.derive(vaultId, vaultKey).use { keys ->
            val (validDev, _) = MsyncContainerCodec.encryptBytes(
                keys,
                SyncFileType.MANIFEST,
                manifestPath,
                byteArrayOf(1, 2, 3)
            )

            // Bad magic.
            assertFailureKind(SyncContainerFailureKind.INTEGRITY) {
                MsyncContainerCodec.decryptBytes(keys, SyncFileType.MANIFEST, manifestPath, flipByte(validDev, 0))
            }

            // Bad formatVersion (2).
            val badVersion = validDev.copyOf().apply { this[9] = 2 }
            assertFailureKind(SyncContainerFailureKind.INTEGRITY) {
                MsyncContainerCodec.decryptBytes(keys, SyncFileType.MANIFEST, manifestPath, badVersion)
            }

            // Bad cipherSuite (2).
            val badSuite = validDev.copyOf().apply { this[10] = 2 }
            assertFailureKind(SyncContainerFailureKind.INTEGRITY) {
                MsyncContainerCodec.decryptBytes(keys, SyncFileType.MANIFEST, manifestPath, badSuite)
            }

            // Bad chunkPlaintextSize (4096 instead of 65536).
            val badChunkSize = validDev.copyOf().also { ByteBuffer.wrap(it).putInt(59, 4096) }
            assertFailureKind(SyncContainerFailureKind.INTEGRITY) {
                MsyncContainerCodec.decryptBytes(keys, SyncFileType.MANIFEST, manifestPath, badChunkSize)
            }

            // Oversized manifest (> 4 MiB) rejected at header check without reading body.
            val oversizedManifest = validDev.copyOf().also {
                ByteBuffer.wrap(it).putLong(63, SyncFileType.MANIFEST.maxPlaintextBytes + 1L)
            }
            assertFailureKind(SyncContainerFailureKind.INTEGRITY) {
                MsyncContainerCodec.decryptBytes(keys, SyncFileType.MANIFEST, manifestPath, oversizedManifest)
            }

            // Oversized segment (> 16 MiB) rejected at header check.
            val (validSeg, _) = MsyncContainerCodec.encryptBytes(
                keys,
                SyncFileType.SEGMENT,
                segmentPath,
                byteArrayOf(1)
            )
            val oversizedSegment = validSeg.copyOf().also {
                ByteBuffer.wrap(it).putLong(63, SyncFileType.SEGMENT.maxPlaintextBytes + 1L)
            }
            assertFailureKind(SyncContainerFailureKind.INTEGRITY) {
                MsyncContainerCodec.decryptBytes(keys, SyncFileType.SEGMENT, segmentPath, oversizedSegment)
            }

            // Negative uint64 (high bit set -> > 2^63) rejected at header check.
            val negativeLength = validSeg.copyOf().also { ByteBuffer.wrap(it).putLong(63, -1L) }
            assertFailureKind(SyncContainerFailureKind.INTEGRITY) {
                MsyncContainerCodec.decryptBytes(keys, SyncFileType.SEGMENT, segmentPath, negativeLength)
            }

            // Encryption also enforces size limits up front.
            assertThrows(IllegalArgumentException::class.java) {
                MsyncContainerCodec.encryptStream(
                    keys = keys,
                    fileType = SyncFileType.MANIFEST,
                    relativePath = manifestPath,
                    totalPlaintextBytes = SyncFileType.MANIFEST.maxPlaintextBytes + 1L,
                    plaintextInput = ByteArrayInputStream(ByteArray(0)),
                    ciphertextOutput = ByteArrayOutputStream()
                )
            }
        }
    }

    @Test
    fun streaming_handlesMultiMegabytePayloadWithBoundedChunkMemory() {
        // Stream a 5 MiB blob (80 chunks) through a generator InputStream -> temp file / verifying sink
        // without ever materializing the full plaintext in a single ByteArray.
        val totalBytes = 5L * 1024L * 1024L
        val tempFile = kotlin.io.path.createTempFile("msync001-stream-", ".mblob").toFile()
        try {
            SyncVaultKeys.derive(vaultId, vaultKey).use { keys ->
                val encryptMeta = tempFile.outputStream().buffered().use { out ->
                    MsyncContainerCodec.encryptStream(
                        keys = keys,
                        fileType = SyncFileType.BLOB,
                        relativePath = blobPath,
                        totalPlaintextBytes = totalBytes,
                        plaintextInput = PatternInputStream(totalBytes),
                        ciphertextOutput = out
                    )
                }
                assertEquals(80L, encryptMeta.chunkCount)
                assertEquals(MsyncContainerCodec.expectedFileLength(totalBytes), encryptMeta.ciphertextLength)
                assertEquals(encryptMeta.ciphertextLength, tempFile.length())

                val verifier = PatternVerifyingOutputStream()
                val decryptMeta = tempFile.inputStream().buffered().use { input ->
                    MsyncContainerCodec.decryptStream(
                        keys = keys,
                        fileType = SyncFileType.BLOB,
                        relativePath = blobPath,
                        ciphertextInput = input,
                        plaintextOutput = verifier,
                        expectedCiphertextLength = encryptMeta.ciphertextLength,
                        expectedCiphertextSha256 = encryptMeta.ciphertextSha256
                    )
                }
                assertEquals(totalBytes, verifier.bytesVerified)
                assertEquals(totalBytes, decryptMeta.totalPlaintextBytes)
                assertEquals(encryptMeta.ciphertextSha256, decryptMeta.ciphertextSha256)
                assertNotEquals(0L, decryptMeta.chunkCount)
            }
        } finally {
            tempFile.delete()
        }
    }

    private fun assertFailureKind(expected: SyncContainerFailureKind, block: () -> Unit) {
        val error = assertThrows(SyncContainerException::class.java) { block() }
        assertEquals("Unexpected failure kind: ${error.message}", expected, error.kind)
    }

    private fun flipByte(bytes: ByteArray, index: Int): ByteArray = bytes.copyOf().also {
        it[index] = (it[index].toInt() xor 0x01).toByte()
    }

    private fun hex(value: String): ByteArray = checkNotNull(SyncCrypto.decodeLowercaseHexOrNull(value)) {
        "Invalid hex literal: $value"
    }

    private fun encode(bytes: ByteArray): String = SyncCrypto.encodeHex(bytes)

    private class PatternInputStream(private val totalBytes: Long) : InputStream() {
        private var position = 0L

        override fun read(): Int {
            if (position >= totalBytes) return -1
            val b = (position % 251L).toInt()
            position += 1L
            return b
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (position >= totalBytes) return -1
            val count = minOf(len.toLong(), totalBytes - position).toInt()
            for (i in 0 until count) {
                b[off + i] = ((position + i) % 251L).toByte()
            }
            position += count.toLong()
            return count
        }
    }

    private class PatternVerifyingOutputStream : OutputStream() {
        var bytesVerified: Long = 0L
            private set

        override fun write(b: Int) {
            assertEquals(((bytesVerified % 251L).toInt()), b and 0xFF)
            bytesVerified += 1L
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            for (i in 0 until len) {
                val expected = ((bytesVerified + i) % 251L).toByte()
                if (b[off + i] != expected) {
                    assertEquals("Mismatch at byte ${bytesVerified + i}", expected, b[off + i])
                }
            }
            bytesVerified += len.toLong()
        }
    }
}
