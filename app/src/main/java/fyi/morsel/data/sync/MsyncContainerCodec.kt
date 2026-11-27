package fyi.morsel.data.sync

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Encrypted remote file categories under `vaults/<vaultId>/`, with per-type plaintext size limits, path rules,
 * and overwrite semantics (specs/device-sync.md Sections 4.1 & 4.3).
 */
enum class SyncFileType(val maxPlaintextBytes: Long, val overwritable: Boolean) {
    MANIFEST(maxPlaintextBytes = 4L * 1024L * 1024L, overwritable = true),
    SEGMENT(maxPlaintextBytes = 16L * 1024L * 1024L, overwritable = false),
    BLOB(maxPlaintextBytes = 16L * 1024L * 1024L, overwritable = true);

    fun matchesPath(relativePath: String): Boolean {
        val valid = try {
            SyncCrypto.requireValidRelativePath(relativePath)
        } catch (_: IllegalArgumentException) {
            return false
        }
        return when (this) {
            MANIFEST -> MANIFEST_PATH_REGEX.matches(valid)

            SEGMENT -> SEGMENT_PATH_REGEX.matches(valid)

            BLOB -> {
                val match = BLOB_PATH_REGEX.matchEntire(valid) ?: return false
                match.groupValues[2].startsWith(match.groupValues[1])
            }
        }
    }

    fun requireMatchingPath(relativePath: String): String {
        val valid = SyncCrypto.requireValidRelativePath(relativePath)
        require(matchesPath(valid)) {
            "Relative path '$valid' is not valid for file type $name"
        }
        return valid
    }

    private companion object {
        val MANIFEST_PATH_REGEX = Regex("^devices/[0-9a-f]{32}\\.mdev$")
        val SEGMENT_PATH_REGEX = Regex("^segments/[0-9a-f]{32}/[0-9a-f]{2}-[0-9a-f]{32}\\.mseg$")
        val BLOB_PATH_REGEX = Regex("^blobs/([0-9a-f]{2})/([0-9a-f]{64})\\.mblob$")
    }
}

/**
 * Classification of `MSYNC001` read/decrypt failures per specs/device-sync.md Section 4.3.
 */
enum class SyncContainerFailureKind {
    /** Short read (shorter than `expectedFileLength`) or transport I/O failure; retry with backoff. */
    TRANSIENT,

    /**
     * Complete-length authentication failure on an overwritable path (`.mdev` or `.mblob`), where a torn read on
     * a non-atomic WebDAV server is possible. Retry on later cycles and escalate to an integrity error only after
     * persisting across at least 3 attempts spanning at least 1 hour.
     */
    TORN_OR_INTEGRITY,

    /**
     * Unambiguous integrity or validation failure (bad header, wrong vault, oversized payload, trailing bytes,
     * length/SHA-256 mismatch, or GCM tag failure on an immutable `.mseg` segment). Fail closed immediately.
     */
    INTEGRITY;

    fun shouldSurfaceIntegrityError(attemptCount: Int, elapsedMs: Long): Boolean = when (this) {
        INTEGRITY -> true

        TORN_OR_INTEGRITY ->
            attemptCount >= MsyncContainerCodec.TORN_READ_MIN_ATTEMPTS &&
                elapsedMs >= MsyncContainerCodec.TORN_READ_MIN_SPAN_MS

        TRANSIENT -> false
    }
}

class SyncContainerException(val kind: SyncContainerFailureKind, message: String, cause: Throwable? = null) :
    IOException(message, cause)

data class MsyncEncryptedMeta(
    val ciphertextLength: Long,
    val ciphertextSha256: String,
    val totalPlaintextBytes: Long,
    val chunkCount: Long
)

data class MsyncDecryptedMeta(
    val totalPlaintextBytes: Long,
    val ciphertextLength: Long,
    val ciphertextSha256: String,
    val chunkCount: Long
)

/**
 * Streaming `MSYNC001` chunked AES-256-GCM container codec (specs/device-sync.md Section 4.3).
 *
 * Uses reusable `64 KiB` chunk buffers so memory usage is O(1) regardless of payload size up to `16 MiB`.
 */
object MsyncContainerCodec {
    const val MAGIC = "MSYNC001"
    const val HEADER_BYTES = 71
    const val FORMAT_VERSION = 1
    const val CIPHER_SUITE = 1
    const val CHUNK_PLAINTEXT_SIZE = 65_536
    const val GCM_NONCE_BYTES = 12
    const val GCM_TAG_BYTES = 16
    const val GCM_TAG_BITS = 128
    const val TORN_READ_MIN_ATTEMPTS = 3
    const val TORN_READ_MIN_SPAN_MS = 3_600_000L

    private const val AES_GCM_TRANSFORMATION = "AES/GCM/NoPadding"
    private const val OFFSET_FORMAT_VERSION = 8
    private const val OFFSET_CIPHER_SUITE = 10
    private const val OFFSET_VAULT_ID = 11
    private const val OFFSET_FILE_SALT = 27
    private const val OFFSET_CHUNK_SIZE = 59
    private const val OFFSET_TOTAL_PLAINTEXT = 63
    private const val UNSIGNED_SHORT_MASK = 0xFFFF
    private const val UNSIGNED_BYTE_MASK = 0xFF
    private const val UNSIGNED_INT_MASK = 0xFFFF_FFFFL

    private val MAGIC_BYTES = MAGIC.toByteArray(Charsets.US_ASCII)
    private val secureRandom = SecureRandom()

    fun chunkCountFor(totalPlaintextBytes: Long): Long {
        require(totalPlaintextBytes >= 0L) { "totalPlaintextBytes must be non-negative (got $totalPlaintextBytes)" }
        return if (totalPlaintextBytes == 0L) {
            1L
        } else {
            (totalPlaintextBytes - 1L) / CHUNK_PLAINTEXT_SIZE + 1L
        }
    }

    fun expectedFileLength(totalPlaintextBytes: Long): Long =
        HEADER_BYTES.toLong() + totalPlaintextBytes + GCM_TAG_BYTES.toLong() * chunkCountFor(totalPlaintextBytes)

    /**
     * Streams [totalPlaintextBytes] from [plaintextInput], encrypts into the `MSYNC001` container format bound to
     * [relativePath], and writes the ciphertext to [ciphertextOutput].
     *
     * Supplying [fileSalt] is intended for deterministic golden-vector tests; production callers should omit it so
     * a fresh 32-byte CSPRNG salt is generated per write.
     */
    fun encryptStream(
        keys: SyncVaultKeys,
        fileType: SyncFileType,
        relativePath: String,
        totalPlaintextBytes: Long,
        plaintextInput: InputStream,
        ciphertextOutput: OutputStream,
        fileSalt: ByteArray? = null
    ): MsyncEncryptedMeta {
        val validPath = fileType.requireMatchingPath(relativePath)
        require(totalPlaintextBytes in 0L..fileType.maxPlaintextBytes) {
            "Plaintext size $totalPlaintextBytes exceeds ${fileType.name} limit (${fileType.maxPlaintextBytes} bytes)"
        }
        val salt = if (fileSalt != null) {
            require(fileSalt.size == SyncKeyHierarchy.FILE_SALT_BYTES) {
                "fileSalt must be ${SyncKeyHierarchy.FILE_SALT_BYTES} bytes (got ${fileSalt.size})"
            }
            fileSalt.copyOf()
        } else {
            ByteArray(SyncKeyHierarchy.FILE_SALT_BYTES).also(secureRandom::nextBytes)
        }

        val vaultIdBytes = keys.vaultIdBytesCopy()
        val header = buildHeader(
            vaultIdBytes = vaultIdBytes,
            fileSalt = salt,
            totalPlaintextBytes = totalPlaintextBytes
        )
        val fileKey = keys.deriveFileKey(salt, validPath)
        val pathBytes = validPath.toByteArray(Charsets.UTF_8)
        val aad = ByteArray(HEADER_BYTES + pathBytes.size + Long.SIZE_BYTES + 1)
        header.copyInto(aad, destinationOffset = 0)
        pathBytes.copyInto(aad, destinationOffset = HEADER_BYTES)
        val aadIndexOffset = HEADER_BYTES + pathBytes.size
        val aadFinalOffset = aadIndexOffset + Long.SIZE_BYTES

        val nonce = ByteArray(GCM_NONCE_BYTES)
        val plainBuf = ByteArray(CHUNK_PLAINTEXT_SIZE)
        val cipherBuf = ByteArray(CHUNK_PLAINTEXT_SIZE + GCM_TAG_BYTES)
        val sha256 = MessageDigest.getInstance("SHA-256")
        val chunkCount = chunkCountFor(totalPlaintextBytes)

        try {
            val keySpec = SecretKeySpec(fileKey, "AES")
            val cipher = Cipher.getInstance(AES_GCM_TRANSFORMATION)

            ciphertextOutput.write(header)
            sha256.update(header)
            var ciphertextLength = HEADER_BYTES.toLong()

            for (chunkIndex in 0L until chunkCount) {
                val isFinal = chunkIndex == chunkCount - 1L
                val expectedPlainLen = if (isFinal) {
                    (totalPlaintextBytes - chunkIndex * CHUNK_PLAINTEXT_SIZE).toInt()
                } else {
                    CHUNK_PLAINTEXT_SIZE
                }

                val read = readFully(plaintextInput, plainBuf, expectedPlainLen)
                require(read == expectedPlainLen) {
                    "Plaintext stream ended early at chunk $chunkIndex: expected $expectedPlainLen bytes, got $read"
                }

                writeBe64(nonce, offset = 4, value = chunkIndex)
                writeBe64(aad, offset = aadIndexOffset, value = chunkIndex)
                aad[aadFinalOffset] = if (isFinal) 1 else 0

                cipher.init(Cipher.ENCRYPT_MODE, keySpec, GCMParameterSpec(GCM_TAG_BITS, nonce))
                cipher.updateAAD(aad)
                val encryptedLen = cipher.doFinal(plainBuf, 0, expectedPlainLen, cipherBuf, 0)
                ciphertextOutput.write(cipherBuf, 0, encryptedLen)
                sha256.update(cipherBuf, 0, encryptedLen)
                ciphertextLength += encryptedLen.toLong()
            }

            require(plaintextInput.read() == -1) {
                "Plaintext stream had trailing bytes beyond declared totalPlaintextBytes ($totalPlaintextBytes)"
            }

            val digest = sha256.digest()
            val ciphertextSha256 = try {
                SyncCrypto.encodeHex(digest)
            } finally {
                digest.fill(0)
            }
            return MsyncEncryptedMeta(
                ciphertextLength = ciphertextLength,
                ciphertextSha256 = ciphertextSha256,
                totalPlaintextBytes = totalPlaintextBytes,
                chunkCount = chunkCount
            )
        } finally {
            fileKey.fill(0)
            salt.fill(0)
            plainBuf.fill(0)
            cipherBuf.fill(0)
            aad.fill(0)
            nonce.fill(0)
        }
    }

    /**
     * Streams, validates, and decrypts an `MSYNC001` container from [ciphertextInput] into [plaintextOutput].
     *
     * Callers MUST treat bytes written to [plaintextOutput] as uncommitted until this call returns normally: a
     * failure in a later chunk or a trailing-byte/SHA-256 check throws [SyncContainerException], at which point
     * any partial output must be discarded without mutating local database or photo storage.
     */
    fun decryptStream(
        keys: SyncVaultKeys,
        fileType: SyncFileType,
        relativePath: String,
        ciphertextInput: InputStream,
        plaintextOutput: OutputStream,
        expectedCiphertextLength: Long? = null,
        expectedCiphertextSha256: String? = null
    ): MsyncDecryptedMeta {
        val validPath = fileType.requireMatchingPath(relativePath)
        val expectedSha256Bytes = if (expectedCiphertextSha256 != null) {
            SyncCrypto.decodeLowercaseHexOrNull(
                hex = expectedCiphertextSha256,
                expectedByteLength = SyncCrypto.SHA256_BYTES
            ) ?: throw IllegalArgumentException("Invalid expectedCiphertextSha256: '$expectedCiphertextSha256'")
        } else {
            null
        }
        if (expectedCiphertextLength != null) {
            require(expectedCiphertextLength >= 0L) {
                "expectedCiphertextLength must be non-negative (got $expectedCiphertextLength)"
            }
        }

        val header = ByteArray(HEADER_BYTES)
        val headerRead = readFromRemote(ciphertextInput, header, HEADER_BYTES)
        if (headerRead < HEADER_BYTES) {
            throw SyncContainerException(
                SyncContainerFailureKind.TRANSIENT,
                "Truncated MSYNC001 header: read $headerRead of $HEADER_BYTES bytes"
            )
        }

        val parsed = parseAndValidateHeader(
            header = header,
            expectedVaultIdBytes = keys.vaultIdBytesCopy(),
            fileType = fileType,
            expectedCiphertextLength = expectedCiphertextLength
        )

        val fileKey = keys.deriveFileKey(parsed.fileSalt, validPath)
        val pathBytes = validPath.toByteArray(Charsets.UTF_8)
        val aad = ByteArray(HEADER_BYTES + pathBytes.size + Long.SIZE_BYTES + 1)
        header.copyInto(aad, destinationOffset = 0)
        pathBytes.copyInto(aad, destinationOffset = HEADER_BYTES)
        val aadIndexOffset = HEADER_BYTES + pathBytes.size
        val aadFinalOffset = aadIndexOffset + Long.SIZE_BYTES

        val nonce = ByteArray(GCM_NONCE_BYTES)
        val cipherBuf = ByteArray(CHUNK_PLAINTEXT_SIZE + GCM_TAG_BYTES)
        val plainBuf = ByteArray(CHUNK_PLAINTEXT_SIZE)
        val sha256 = MessageDigest.getInstance("SHA-256")
        sha256.update(header)

        var totalBytesRead = HEADER_BYTES.toLong()
        try {
            val keySpec = SecretKeySpec(fileKey, "AES")
            val cipher = Cipher.getInstance(AES_GCM_TRANSFORMATION)

            for (chunkIndex in 0L until parsed.chunkCount) {
                val isFinal = chunkIndex == parsed.chunkCount - 1L
                val expectedPlainLen = if (isFinal) {
                    (parsed.totalPlaintextBytes - chunkIndex * CHUNK_PLAINTEXT_SIZE).toInt()
                } else {
                    CHUNK_PLAINTEXT_SIZE
                }
                val expectedCipherLen = expectedPlainLen + GCM_TAG_BYTES

                val read = readFromRemote(ciphertextInput, cipherBuf, expectedCipherLen)
                totalBytesRead += read.toLong()
                if (read < expectedCipherLen) {
                    throw SyncContainerException(
                        SyncContainerFailureKind.TRANSIENT,
                        "Truncated MSYNC001 stream at chunk $chunkIndex: read $totalBytesRead of " +
                            "${parsed.expectedFileLength} bytes"
                    )
                }
                sha256.update(cipherBuf, 0, expectedCipherLen)

                writeBe64(nonce, offset = 4, value = chunkIndex)
                writeBe64(aad, offset = aadIndexOffset, value = chunkIndex)
                aad[aadFinalOffset] = if (isFinal) 1 else 0

                cipher.init(Cipher.DECRYPT_MODE, keySpec, GCMParameterSpec(GCM_TAG_BITS, nonce))
                cipher.updateAAD(aad)
                val decryptedLen = try {
                    cipher.doFinal(cipherBuf, 0, expectedCipherLen, plainBuf, 0)
                } catch (e: AEADBadTagException) {
                    throw classifyAuthFailure(
                        ciphertextInput = ciphertextInput,
                        fileType = fileType,
                        chunkIndex = chunkIndex,
                        totalBytesRead = totalBytesRead,
                        expectedFileLength = parsed.expectedFileLength,
                        scratchBuffer = cipherBuf,
                        cause = e
                    )
                }
                if (decryptedLen > 0) {
                    plaintextOutput.write(plainBuf, 0, decryptedLen)
                }
            }

            val trailing = readSingleByteFromRemote(ciphertextInput)
            if (trailing != -1) {
                throw SyncContainerException(
                    SyncContainerFailureKind.INTEGRITY,
                    "MSYNC001 container has trailing bytes beyond expectedFileLength (${parsed.expectedFileLength})"
                )
            }

            val actualDigest = sha256.digest()
            val actualSha256Hex = try {
                if (expectedSha256Bytes != null && !SyncCrypto.constantTimeEquals(expectedSha256Bytes, actualDigest)) {
                    throw SyncContainerException(
                        SyncContainerFailureKind.INTEGRITY,
                        "MSYNC001 ciphertext SHA-256 did not match expected manifest hash"
                    )
                }
                SyncCrypto.encodeHex(actualDigest)
            } finally {
                actualDigest.fill(0)
            }

            return MsyncDecryptedMeta(
                totalPlaintextBytes = parsed.totalPlaintextBytes,
                ciphertextLength = totalBytesRead,
                ciphertextSha256 = actualSha256Hex,
                chunkCount = parsed.chunkCount
            )
        } finally {
            fileKey.fill(0)
            parsed.fileSalt.fill(0)
            expectedSha256Bytes?.fill(0)
            cipherBuf.fill(0)
            plainBuf.fill(0)
            aad.fill(0)
            nonce.fill(0)
        }
    }

    fun encryptBytes(
        keys: SyncVaultKeys,
        fileType: SyncFileType,
        relativePath: String,
        plaintext: ByteArray,
        fileSalt: ByteArray? = null
    ): Pair<ByteArray, MsyncEncryptedMeta> {
        val output = ByteArrayOutputStream(expectedFileLength(plaintext.size.toLong()).toInt())
        val meta = encryptStream(
            keys = keys,
            fileType = fileType,
            relativePath = relativePath,
            totalPlaintextBytes = plaintext.size.toLong(),
            plaintextInput = ByteArrayInputStream(plaintext),
            ciphertextOutput = output,
            fileSalt = fileSalt
        )
        return output.toByteArray() to meta
    }

    fun decryptBytes(
        keys: SyncVaultKeys,
        fileType: SyncFileType,
        relativePath: String,
        ciphertext: ByteArray,
        expectedCiphertextLength: Long? = null,
        expectedCiphertextSha256: String? = null
    ): Pair<ByteArray, MsyncDecryptedMeta> {
        val output = ByteArrayOutputStream()
        val meta = decryptStream(
            keys = keys,
            fileType = fileType,
            relativePath = relativePath,
            ciphertextInput = ByteArrayInputStream(ciphertext),
            plaintextOutput = output,
            expectedCiphertextLength = expectedCiphertextLength,
            expectedCiphertextSha256 = expectedCiphertextSha256
        )
        return output.toByteArray() to meta
    }

    private class ParsedHeader(
        val fileSalt: ByteArray,
        val totalPlaintextBytes: Long,
        val chunkCount: Long,
        val expectedFileLength: Long
    )

    private fun buildHeader(vaultIdBytes: ByteArray, fileSalt: ByteArray, totalPlaintextBytes: Long): ByteArray {
        val buffer = ByteBuffer.allocate(HEADER_BYTES)
        buffer.put(MAGIC_BYTES)
        buffer.putShort(FORMAT_VERSION.toShort())
        buffer.put(CIPHER_SUITE.toByte())
        buffer.put(vaultIdBytes)
        buffer.put(fileSalt)
        buffer.putInt(CHUNK_PLAINTEXT_SIZE)
        buffer.putLong(totalPlaintextBytes)
        return buffer.array()
    }

    private fun parseAndValidateHeader(
        header: ByteArray,
        expectedVaultIdBytes: ByteArray,
        fileType: SyncFileType,
        expectedCiphertextLength: Long?
    ): ParsedHeader {
        for (i in MAGIC_BYTES.indices) {
            if (header[i] != MAGIC_BYTES[i]) {
                throw SyncContainerException(
                    SyncContainerFailureKind.INTEGRITY,
                    "Invalid MSYNC001 magic header"
                )
            }
        }
        val buffer = ByteBuffer.wrap(header)
        val formatVersion = buffer.getShort(OFFSET_FORMAT_VERSION).toInt() and UNSIGNED_SHORT_MASK
        if (formatVersion != FORMAT_VERSION) {
            throw SyncContainerException(
                SyncContainerFailureKind.INTEGRITY,
                "Unsupported MSYNC001 formatVersion: $formatVersion"
            )
        }
        val cipherSuite = buffer.get(OFFSET_CIPHER_SUITE).toInt() and UNSIGNED_BYTE_MASK
        if (cipherSuite != CIPHER_SUITE) {
            throw SyncContainerException(
                SyncContainerFailureKind.INTEGRITY,
                "Unsupported MSYNC001 cipherSuite: $cipherSuite"
            )
        }
        val headerVaultId = header.copyOfRange(OFFSET_VAULT_ID, OFFSET_VAULT_ID + SyncKeyHierarchy.UUID_BYTES)
        if (!headerVaultId.contentEquals(expectedVaultIdBytes)) {
            throw SyncContainerException(
                SyncContainerFailureKind.INTEGRITY,
                "MSYNC001 vaultId mismatch"
            )
        }
        val chunkSize = buffer.getInt(OFFSET_CHUNK_SIZE).toLong() and UNSIGNED_INT_MASK
        if (chunkSize != CHUNK_PLAINTEXT_SIZE.toLong()) {
            throw SyncContainerException(
                SyncContainerFailureKind.INTEGRITY,
                "Unsupported MSYNC001 chunkPlaintextSize: $chunkSize"
            )
        }
        val totalPlaintextBytes = buffer.getLong(OFFSET_TOTAL_PLAINTEXT)
        if (totalPlaintextBytes < 0L || totalPlaintextBytes > fileType.maxPlaintextBytes) {
            throw SyncContainerException(
                SyncContainerFailureKind.INTEGRITY,
                "MSYNC001 totalPlaintextBytes ($totalPlaintextBytes) exceeds ${fileType.name} limit " +
                    "(${fileType.maxPlaintextBytes})"
            )
        }

        val chunkCount = chunkCountFor(totalPlaintextBytes)
        val expectedFileLength = HEADER_BYTES.toLong() + totalPlaintextBytes + GCM_TAG_BYTES.toLong() * chunkCount
        if (expectedCiphertextLength != null && expectedFileLength != expectedCiphertextLength) {
            throw SyncContainerException(
                SyncContainerFailureKind.INTEGRITY,
                "MSYNC001 header length ($expectedFileLength) does not match expected manifest length " +
                    "($expectedCiphertextLength)"
            )
        }
        val fileSalt = header.copyOfRange(OFFSET_FILE_SALT, OFFSET_FILE_SALT + SyncKeyHierarchy.FILE_SALT_BYTES)
        return ParsedHeader(
            fileSalt = fileSalt,
            totalPlaintextBytes = totalPlaintextBytes,
            chunkCount = chunkCount,
            expectedFileLength = expectedFileLength
        )
    }

    private fun classifyAuthFailure(
        ciphertextInput: InputStream,
        fileType: SyncFileType,
        chunkIndex: Long,
        totalBytesRead: Long,
        expectedFileLength: Long,
        scratchBuffer: ByteArray,
        cause: AEADBadTagException
    ): SyncContainerException {
        val remainingExpected = expectedFileLength - totalBytesRead
        val cap = remainingExpected + 1L
        var drained = 0L
        while (drained < cap) {
            val toRead = minOf(scratchBuffer.size.toLong(), cap - drained).toInt()
            val read = try {
                ciphertextInput.read(scratchBuffer, 0, toRead)
            } catch (ioe: IOException) {
                return SyncContainerException(
                    SyncContainerFailureKind.TRANSIENT,
                    "Transport error while verifying container length after auth failure at chunk $chunkIndex",
                    ioe
                )
            }
            if (read < 0) break
            drained += read.toLong()
        }

        return when {
            drained < remainingExpected -> SyncContainerException(
                SyncContainerFailureKind.TRANSIENT,
                "Truncated MSYNC001 stream (${totalBytesRead + drained} of $expectedFileLength bytes) " +
                    "with auth failure at chunk $chunkIndex",
                cause
            )

            drained > remainingExpected -> SyncContainerException(
                SyncContainerFailureKind.INTEGRITY,
                "MSYNC001 authentication failed at chunk $chunkIndex with trailing bytes",
                cause
            )

            fileType.overwritable -> SyncContainerException(
                SyncContainerFailureKind.TORN_OR_INTEGRITY,
                "Complete-length authentication failure on overwritable ${fileType.name} at chunk $chunkIndex",
                cause
            )

            else -> SyncContainerException(
                SyncContainerFailureKind.INTEGRITY,
                "Complete-length authentication failure on immutable ${fileType.name} at chunk $chunkIndex",
                cause
            )
        }
    }

    private fun readFully(input: InputStream, buffer: ByteArray, length: Int): Int {
        var total = 0
        while (total < length) {
            val read = input.read(buffer, total, length - total)
            if (read < 0) break
            total += read
        }
        return total
    }

    private fun readFromRemote(input: InputStream, buffer: ByteArray, length: Int): Int = try {
        readFully(input, buffer, length)
    } catch (e: IOException) {
        throw SyncContainerException(SyncContainerFailureKind.TRANSIENT, "Transport error reading MSYNC001 stream", e)
    }

    private fun readSingleByteFromRemote(input: InputStream): Int = try {
        input.read()
    } catch (e: IOException) {
        throw SyncContainerException(SyncContainerFailureKind.TRANSIENT, "Transport error reading MSYNC001 stream", e)
    }

    private fun writeBe64(dest: ByteArray, offset: Int, value: Long) {
        dest[offset] = (value ushr 56).toByte()
        dest[offset + 1] = (value ushr 48).toByte()
        dest[offset + 2] = (value ushr 40).toByte()
        dest[offset + 3] = (value ushr 32).toByte()
        dest[offset + 4] = (value ushr 24).toByte()
        dest[offset + 5] = (value ushr 16).toByte()
        dest[offset + 6] = (value ushr 8).toByte()
        dest[offset + 7] = value.toByte()
    }
}
