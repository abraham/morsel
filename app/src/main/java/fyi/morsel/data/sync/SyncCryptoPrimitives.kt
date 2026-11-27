package fyi.morsel.data.sync

import java.io.InputStream
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.UUID
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * RFC 5869 HKDF-SHA256 implementation backed by JCA `HmacSHA256`.
 * Intermediate PRK and expansion blocks are zeroed in `finally` blocks.
 */
object HkdfSha256 {
    const val HASH_LEN = 32
    const val MAX_OUTPUT_LEN = 255 * HASH_LEN

    fun extract(salt: ByteArray, ikm: ByteArray): ByteArray {
        val effectiveSalt = if (salt.isEmpty()) ByteArray(HASH_LEN) else salt
        return SyncCrypto.hmacSha256(key = effectiveSalt, data = ikm)
    }

    fun expand(prk: ByteArray, info: ByteArray, length: Int): ByteArray {
        require(prk.size >= HASH_LEN) { "HKDF PRK must be at least $HASH_LEN bytes (got ${prk.size})" }
        require(length in 1..MAX_OUTPUT_LEN) {
            "HKDF output length must be in 1..$MAX_OUTPUT_LEN (got $length)"
        }

        val blocks = (length + HASH_LEN - 1) / HASH_LEN
        val output = ByteArray(length)
        val mac = Mac.getInstance(SyncCrypto.HMAC_SHA256)
        mac.init(SecretKeySpec(prk, SyncCrypto.HMAC_SHA256))

        var previousBlock = ByteArray(0)
        var written = 0
        try {
            for (counter in 1..blocks) {
                mac.reset()
                if (previousBlock.isNotEmpty()) {
                    mac.update(previousBlock)
                }
                if (info.isNotEmpty()) {
                    mac.update(info)
                }
                mac.update(counter.toByte())
                val nextBlock = mac.doFinal()
                previousBlock.fill(0)
                previousBlock = nextBlock

                val toCopy = minOf(HASH_LEN, length - written)
                nextBlock.copyInto(output, destinationOffset = written, startIndex = 0, endIndex = toCopy)
                written += toCopy
            }
            return output
        } finally {
            previousBlock.fill(0)
        }
    }

    fun deriveKey(ikm: ByteArray, salt: ByteArray, info: ByteArray, length: Int = HASH_LEN): ByteArray {
        val prk = extract(salt = salt, ikm = ikm)
        return try {
            expand(prk = prk, info = info, length = length)
        } finally {
            prk.fill(0)
        }
    }
}

internal object SyncCrypto {
    const val HMAC_SHA256 = "HmacSHA256"
    const val SHA256_BYTES = 32
    const val UUID_BYTES = 16
    const val MAX_RELATIVE_PATH_LENGTH = 256
    private const val STREAM_BUFFER_BYTES = 8192
    private const val HEX_CHARS = "0123456789abcdef"

    private val CANONICAL_UUID_REGEX = Regex(
        "^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$"
    )
    private val RELATIVE_PATH_REGEX = Regex("^[a-z0-9._/-]+$")

    fun hmacSha256(key: ByteArray, data: ByteArray): ByteArray {
        require(key.isNotEmpty()) { "HMAC key must not be empty" }
        val mac = Mac.getInstance(HMAC_SHA256)
        mac.init(SecretKeySpec(key, HMAC_SHA256))
        return mac.doFinal(data)
    }

    fun sha256(data: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(data)

    fun sha256(stream: InputStream): ByteArray {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(STREAM_BUFFER_BYTES)
        try {
            while (true) {
                val read = stream.read(buffer)
                if (read < 0) break
                if (read > 0) digest.update(buffer, 0, read)
            }
            return digest.digest()
        } finally {
            buffer.fill(0)
        }
    }

    fun constantTimeEquals(expected: ByteArray, actual: ByteArray): Boolean = MessageDigest.isEqual(expected, actual)

    fun encodeHex(bytes: ByteArray, offset: Int = 0, length: Int = bytes.size - offset): String {
        require(offset >= 0 && length >= 0 && offset + length <= bytes.size) {
            "Invalid hex slice: offset=$offset, length=$length, size=${bytes.size}"
        }
        val chars = CharArray(length * 2)
        for (i in 0 until length) {
            val value = bytes[offset + i].toInt() and 0xFF
            chars[i * 2] = HEX_CHARS[value ushr 4]
            chars[i * 2 + 1] = HEX_CHARS[value and 0x0F]
        }
        return String(chars)
    }

    fun decodeLowercaseHexOrNull(hex: String, expectedByteLength: Int? = null): ByteArray? {
        if (hex.length % 2 != 0) return null
        val byteLen = hex.length / 2
        if (expectedByteLength != null && byteLen != expectedByteLength) return null
        val out = ByteArray(byteLen)
        for (i in 0 until byteLen) {
            val hi = decodeLowercaseNibble(hex[i * 2])
            val lo = decodeLowercaseNibble(hex[i * 2 + 1])
            if (hi < 0 || lo < 0) {
                out.fill(0)
                return null
            }
            out[i] = ((hi shl 4) or lo).toByte()
        }
        return out
    }

    private fun decodeLowercaseNibble(ch: Char): Int = when (ch) {
        in '0'..'9' -> ch - '0'
        in 'a'..'f' -> ch - 'a' + 10
        else -> -1
    }

    fun requireCanonicalUuid(uuid: String, name: String = "UUID"): String {
        require(CANONICAL_UUID_REGEX.matches(uuid)) {
            "$name must be a canonical lowercase UUID (got '$uuid')"
        }
        return uuid
    }

    fun uuidToBytes(uuid: String, name: String = "UUID"): ByteArray {
        val canonical = requireCanonicalUuid(uuid, name)
        val parsed = UUID.fromString(canonical)
        return ByteBuffer.allocate(UUID_BYTES)
            .putLong(parsed.mostSignificantBits)
            .putLong(parsed.leastSignificantBits)
            .array()
    }

    fun bytesToUuid(bytes: ByteArray): String {
        require(bytes.size == UUID_BYTES) { "UUID must be exactly $UUID_BYTES bytes (got ${bytes.size})" }
        val buffer = ByteBuffer.wrap(bytes)
        return UUID(buffer.long, buffer.long).toString()
    }

    fun requireValidRelativePath(relativePath: String): String {
        require(relativePath.isNotEmpty() && relativePath.length <= MAX_RELATIVE_PATH_LENGTH) {
            "Relative path length must be in 1..$MAX_RELATIVE_PATH_LENGTH (got ${relativePath.length})"
        }
        require(!relativePath.startsWith("/") && !relativePath.endsWith("/")) {
            "Relative path must not have leading or trailing '/': '$relativePath'"
        }
        require(RELATIVE_PATH_REGEX.matches(relativePath)) {
            "Relative path contains disallowed characters: '$relativePath'"
        }
        for (segment in relativePath.split('/')) {
            require(segment.isNotEmpty() && segment != "." && segment != "..") {
                "Relative path contains invalid segment '$segment': '$relativePath'"
            }
        }
        return relativePath
    }
}
