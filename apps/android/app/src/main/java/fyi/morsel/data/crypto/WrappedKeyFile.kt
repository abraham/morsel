package fyi.morsel.data.crypto

import fyi.morsel.data.writeFileAtomically
import java.io.File
import java.io.IOException

/**
 * A secret wrapped by a versioned KEK and stored as a self-describing envelope:
 *
 * ```
 * formatVersion (u8) | kekVersion (u16, big-endian) | ivLen (u8) | IV | ciphertext + 16-byte GCM tag
 * ```
 *
 * The AES-GCM AAD binds the [domain], format version, and KEK version, so an envelope can't be replayed as
 * another kind of key or under another KEK. Malformed envelopes fail closed with [UnrecoverableKeyException].
 */
class WrappedKeyFile(file: Lazy<File>, private val domain: String, private val keks: KeyEncryptionKeys) {
    // Resolved on first use, which is always off the main thread: Context directory getters touch the disk.
    val file: File by file

    fun exists(): Boolean = file.exists()

    @Synchronized
    fun read(): ByteArray {
        val envelope = decode(file.readBytes())
        return keks.unwrap(envelope.kekVersion, envelope.secret, associatedData(envelope.kekVersion))
    }

    /** Wraps [secret] under [kekVersion] (the file's current KEK version by default) and replaces the file. */
    @Synchronized
    fun write(secret: ByteArray, kekVersion: Int = if (exists()) kekVersion() else FIRST_KEK_VERSION) {
        require(kekVersion in FIRST_KEK_VERSION..MAX_KEK_VERSION) { "Invalid KEK version: $kekVersion" }
        val wrapped = keks.wrap(kekVersion, secret, associatedData(kekVersion))
        val parent = file.absoluteFile.parentFile
        if (parent != null && !parent.exists() && !parent.mkdirs()) {
            throw IOException("Failed to create key directory")
        }
        // Losing this file would make everything it protects unreadable, so the write must be durable.
        writeFileAtomically(file) { it.write(encode(kekVersion, wrapped)) }
    }

    @Synchronized
    fun kekVersion(): Int = decode(file.readBytes()).kekVersion

    /**
     * Re-wraps the secret under a new KEK, then deletes the old KEK. Bulk data is untouched. If the process
     * dies before the old KEK is deleted, it is merely left unused.
     */
    @Synchronized
    fun rotateKek(): Int {
        val current = kekVersion()
        if (current >= MAX_KEK_VERSION) throw IOException("KEK version space exhausted")
        val next = current + 1
        val secret = read()
        try {
            write(secret, next)
        } finally {
            secret.fill(0)
        }
        keks.delete(current)
        return next
    }

    @Synchronized
    fun delete() {
        file.delete()
    }

    /** Deletes the file and every KEK version that could have wrapped it. */
    @Synchronized
    fun destroy() {
        file.delete()
        keks.deleteAll()
    }

    private fun associatedData(kekVersion: Int): ByteArray =
        "fyi.morsel:$domain:v$FORMAT_VERSION:kek=$kekVersion".toByteArray(Charsets.UTF_8)

    private class Envelope(val kekVersion: Int, val secret: WrappedSecret)

    companion object {
        const val FIRST_KEK_VERSION = 1
        private const val FORMAT_VERSION = 1
        private const val HEADER_BYTES = 4
        private const val GCM_TAG_BYTES = 16
        private const val MAX_IV_LENGTH = 255
        private const val MAX_KEK_VERSION = 0xFFFF
        private const val BYTE_MASK = 0xFF
        private const val BITS_PER_BYTE = 8

        private fun encode(kekVersion: Int, wrapped: WrappedSecret): ByteArray {
            require(wrapped.iv.isNotEmpty() && wrapped.iv.size <= MAX_IV_LENGTH) { "Invalid IV length" }
            require(wrapped.ciphertext.size >= GCM_TAG_BYTES) { "Ciphertext is shorter than a GCM tag" }
            val output = ByteArray(HEADER_BYTES + wrapped.iv.size + wrapped.ciphertext.size)
            output[0] = FORMAT_VERSION.toByte()
            output[1] = (kekVersion ushr BITS_PER_BYTE).toByte()
            output[2] = kekVersion.toByte()
            output[3] = wrapped.iv.size.toByte()
            wrapped.iv.copyInto(output, destinationOffset = HEADER_BYTES)
            wrapped.ciphertext.copyInto(output, destinationOffset = HEADER_BYTES + wrapped.iv.size)
            return output
        }

        private fun decode(bytes: ByteArray): Envelope {
            if (bytes.size < HEADER_BYTES) throw UnrecoverableKeyException("Wrapped key file is truncated")
            val formatVersion = bytes[0].toInt() and BYTE_MASK
            if (formatVersion != FORMAT_VERSION) {
                throw UnrecoverableKeyException("Unsupported wrapped key format version: $formatVersion")
            }
            val kekVersion = ((bytes[1].toInt() and BYTE_MASK) shl BITS_PER_BYTE) or (bytes[2].toInt() and BYTE_MASK)
            if (kekVersion < FIRST_KEK_VERSION) throw UnrecoverableKeyException("Invalid KEK version: $kekVersion")
            val ivLength = bytes[3].toInt() and BYTE_MASK
            if (ivLength == 0) throw UnrecoverableKeyException("Wrapped key has an empty IV")
            if (bytes.size - HEADER_BYTES - ivLength < GCM_TAG_BYTES) {
                throw UnrecoverableKeyException("Wrapped key ciphertext is truncated")
            }
            val iv = bytes.copyOfRange(HEADER_BYTES, HEADER_BYTES + ivLength)
            val ciphertext = bytes.copyOfRange(HEADER_BYTES + ivLength, bytes.size)
            return Envelope(kekVersion, WrappedSecret(iv = iv, ciphertext = ciphertext))
        }
    }
}
