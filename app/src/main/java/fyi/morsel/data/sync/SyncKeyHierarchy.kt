package fyi.morsel.data.sync

import java.io.InputStream

/**
 * Protocol v1 vault key hierarchy constants and standalone verification helpers (specs/device-sync.md Section 2.2).
 */
object SyncKeyHierarchy {
    const val PROTOCOL_VERSION = 1
    const val VAULT_KEY_BYTES = 32
    const val SUBKEY_BYTES = 32
    const val UUID_BYTES = SyncCrypto.UUID_BYTES
    const val FILE_SALT_BYTES = 32
    const val DEVICE_HASH_BYTES = 16
    const val POINTER_MAC_BYTES = 32

    const val INFO_VAULT_MAC = "morsel-sync:v1:vault-mac"
    const val INFO_DEVICE_ID = "morsel-sync:v1:device-id"
    const val INFO_PHOTO_ID = "morsel-sync:v1:photo-id"
    const val INFO_FILE_MASTER = "morsel-sync:v1:file-master"
    const val INFO_FILE_KEY_PREFIX = "morsel-sync:v1:file-key:"
    const val VAULT_POINTER_MAC_PREFIX = "morsel-vault:v1:"

    /**
     * Verifies `morsel-vault.json`'s [candidateMac] for [vaultId] under [vaultKey] using constant-time comparison,
     * deriving only `vaultMacKey` and zeroing it immediately in `finally`.
     */
    fun verifyVaultPointerMac(vaultId: String, vaultKey: ByteArray, candidateMac: String): Boolean {
        require(vaultKey.size == VAULT_KEY_BYTES) {
            "vaultKey must be $VAULT_KEY_BYTES bytes (got ${vaultKey.size})"
        }
        val canonicalVaultId = SyncCrypto.requireCanonicalUuid(vaultId, "vaultId")
        val candidateBytes = SyncCrypto.decodeLowercaseHexOrNull(candidateMac, expectedByteLength = POINTER_MAC_BYTES)
            ?: return false
        val vaultIdBytes = SyncCrypto.uuidToBytes(canonicalVaultId, "vaultId")
        val vaultMacKey = HkdfSha256.deriveKey(
            ikm = vaultKey,
            salt = vaultIdBytes,
            info = INFO_VAULT_MAC.toByteArray(Charsets.UTF_8),
            length = SUBKEY_BYTES
        )
        var expectedBytes: ByteArray? = null
        return try {
            expectedBytes = SyncCrypto.hmacSha256(
                key = vaultMacKey,
                data = "$VAULT_POINTER_MAC_PREFIX$canonicalVaultId".toByteArray(Charsets.UTF_8)
            )
            SyncCrypto.constantTimeEquals(expectedBytes, candidateBytes)
        } finally {
            vaultMacKey.fill(0)
            expectedBytes?.fill(0)
            candidateBytes.fill(0)
        }
    }
}

/**
 * Derived subkey material for a single Morsel Sync v1 vault.
 *
 * Callers MUST [close] (or use `.use { ... }`) immediately after finishing sync operations so all derived subkey
 * buffers are zeroed in memory.
 */
class SyncVaultKeys private constructor(
    val vaultId: String,
    private val vaultIdBytes: ByteArray,
    private val vaultMacKey: ByteArray,
    private val deviceIdKey: ByteArray,
    private val photoIdKey: ByteArray,
    private val fileMasterKey: ByteArray
) : AutoCloseable {
    @Volatile
    private var closed: Boolean = false

    fun vaultIdBytesCopy(): ByteArray {
        checkOpen()
        return vaultIdBytes.copyOf()
    }

    /** `hex(HMAC-SHA256(vaultMacKey, utf8("morsel-vault:v1:" + vaultId)))` (64 lowercase hex chars). */
    fun computeVaultPointerMac(): String {
        checkOpen()
        val mac = computeVaultPointerMacBytes()
        return try {
            SyncCrypto.encodeHex(mac)
        } finally {
            mac.fill(0)
        }
    }

    /** Verifies a 64-character lowercase hex vault pointer MAC in constant time. */
    fun verifyVaultPointerMac(candidateMac: String): Boolean {
        checkOpen()
        val candidateBytes = SyncCrypto.decodeLowercaseHexOrNull(
            hex = candidateMac,
            expectedByteLength = SyncKeyHierarchy.POINTER_MAC_BYTES
        ) ?: return false
        val expectedBytes = computeVaultPointerMacBytes()
        return try {
            SyncCrypto.constantTimeEquals(expectedBytes, candidateBytes)
        } finally {
            expectedBytes.fill(0)
            candidateBytes.fill(0)
        }
    }

    /** `hex(HMAC-SHA256(deviceIdKey, deviceIdBytes)[0..16])` (32 lowercase hex chars). */
    fun computeDeviceHash(deviceId: String): String {
        checkOpen()
        val deviceIdBytes = SyncCrypto.uuidToBytes(deviceId, "deviceId")
        val mac = SyncCrypto.hmacSha256(key = deviceIdKey, data = deviceIdBytes)
        return try {
            SyncCrypto.encodeHex(mac, offset = 0, length = SyncKeyHierarchy.DEVICE_HASH_BYTES)
        } finally {
            mac.fill(0)
        }
    }

    /** `hex(HMAC-SHA256(photoIdKey, SHA-256(jpegBytes)))` (64 lowercase hex chars). */
    fun computeBlobId(jpegBytes: ByteArray): String {
        checkOpen()
        val sha256 = SyncCrypto.sha256(jpegBytes)
        return try {
            computeBlobIdFromSha256(sha256)
        } finally {
            sha256.fill(0)
        }
    }

    /** Streaming equivalent of [computeBlobId] for bounded-memory photo hashing. */
    fun computeBlobId(stream: InputStream): String {
        checkOpen()
        val sha256 = SyncCrypto.sha256(stream)
        return try {
            computeBlobIdFromSha256(sha256)
        } finally {
            sha256.fill(0)
        }
    }

    /** `hex(HMAC-SHA256(photoIdKey, jpegSha256))` (64 lowercase hex chars). */
    fun computeBlobIdFromSha256(jpegSha256: ByteArray): String {
        checkOpen()
        require(jpegSha256.size == SyncCrypto.SHA256_BYTES) {
            "SHA-256 digest must be ${SyncCrypto.SHA256_BYTES} bytes (got ${jpegSha256.size})"
        }
        val mac = SyncCrypto.hmacSha256(key = photoIdKey, data = jpegSha256)
        return try {
            SyncCrypto.encodeHex(mac)
        } finally {
            mac.fill(0)
        }
    }

    /**
     * Derives the 32-byte per-file AES-256-GCM key bound to [fileSalt], [vaultId], and [relativePath]
     * (Section 4.3). Callers MUST zero the returned array in a `finally` block.
     */
    fun deriveFileKey(fileSalt: ByteArray, relativePath: String): ByteArray {
        checkOpen()
        require(fileSalt.size == SyncKeyHierarchy.FILE_SALT_BYTES) {
            "fileSalt must be ${SyncKeyHierarchy.FILE_SALT_BYTES} bytes (got ${fileSalt.size})"
        }
        val validPath = SyncCrypto.requireValidRelativePath(relativePath)
        val prefixBytes = SyncKeyHierarchy.INFO_FILE_KEY_PREFIX.toByteArray(Charsets.UTF_8)
        val pathBytes = validPath.toByteArray(Charsets.UTF_8)
        val info = ByteArray(prefixBytes.size + vaultIdBytes.size + pathBytes.size)
        prefixBytes.copyInto(info, destinationOffset = 0)
        vaultIdBytes.copyInto(info, destinationOffset = prefixBytes.size)
        pathBytes.copyInto(info, destinationOffset = prefixBytes.size + vaultIdBytes.size)
        return HkdfSha256.deriveKey(
            ikm = fileMasterKey,
            salt = fileSalt,
            info = info,
            length = SyncKeyHierarchy.SUBKEY_BYTES
        )
    }

    internal fun vaultMacKeyCopy(): ByteArray {
        checkOpen()
        return vaultMacKey.copyOf()
    }

    internal fun deviceIdKeyCopy(): ByteArray {
        checkOpen()
        return deviceIdKey.copyOf()
    }

    internal fun photoIdKeyCopy(): ByteArray {
        checkOpen()
        return photoIdKey.copyOf()
    }

    internal fun fileMasterKeyCopy(): ByteArray {
        checkOpen()
        return fileMasterKey.copyOf()
    }

    internal fun allSubkeyBuffersZeroed(): Boolean = vaultMacKey.all { it == 0.toByte() } &&
        deviceIdKey.all { it == 0.toByte() } &&
        photoIdKey.all { it == 0.toByte() } &&
        fileMasterKey.all { it == 0.toByte() }

    override fun close() {
        closed = true
        vaultMacKey.fill(0)
        deviceIdKey.fill(0)
        photoIdKey.fill(0)
        fileMasterKey.fill(0)
    }

    private fun computeVaultPointerMacBytes(): ByteArray = SyncCrypto.hmacSha256(
        key = vaultMacKey,
        data = "${SyncKeyHierarchy.VAULT_POINTER_MAC_PREFIX}$vaultId".toByteArray(Charsets.UTF_8)
    )

    private fun checkOpen() {
        check(!closed) { "SyncVaultKeys has been closed and zeroed" }
    }

    companion object {
        /**
         * Derives all four vault subkeys via HKDF-SHA256 (`IKM = vaultKey`, `salt = vaultIdBytes`, `L = 32`).
         * Does not retain a reference to [vaultKey]; callers may zero [vaultKey] immediately after return.
         */
        fun derive(vaultId: String, vaultKey: ByteArray): SyncVaultKeys {
            require(vaultKey.size == SyncKeyHierarchy.VAULT_KEY_BYTES) {
                "vaultKey must be ${SyncKeyHierarchy.VAULT_KEY_BYTES} bytes (got ${vaultKey.size})"
            }
            val canonicalVaultId = SyncCrypto.requireCanonicalUuid(vaultId, "vaultId")
            val vaultIdBytes = SyncCrypto.uuidToBytes(canonicalVaultId, "vaultId")
            val prk = HkdfSha256.extract(salt = vaultIdBytes, ikm = vaultKey)
            var vaultMacKey: ByteArray? = null
            var deviceIdKey: ByteArray? = null
            var photoIdKey: ByteArray? = null
            var fileMasterKey: ByteArray? = null
            var constructed = false
            try {
                vaultMacKey = HkdfSha256.expand(
                    prk = prk,
                    info = SyncKeyHierarchy.INFO_VAULT_MAC.toByteArray(Charsets.UTF_8),
                    length = SyncKeyHierarchy.SUBKEY_BYTES
                )
                deviceIdKey = HkdfSha256.expand(
                    prk = prk,
                    info = SyncKeyHierarchy.INFO_DEVICE_ID.toByteArray(Charsets.UTF_8),
                    length = SyncKeyHierarchy.SUBKEY_BYTES
                )
                photoIdKey = HkdfSha256.expand(
                    prk = prk,
                    info = SyncKeyHierarchy.INFO_PHOTO_ID.toByteArray(Charsets.UTF_8),
                    length = SyncKeyHierarchy.SUBKEY_BYTES
                )
                fileMasterKey = HkdfSha256.expand(
                    prk = prk,
                    info = SyncKeyHierarchy.INFO_FILE_MASTER.toByteArray(Charsets.UTF_8),
                    length = SyncKeyHierarchy.SUBKEY_BYTES
                )
                val keys = SyncVaultKeys(
                    vaultId = canonicalVaultId,
                    vaultIdBytes = vaultIdBytes,
                    vaultMacKey = vaultMacKey,
                    deviceIdKey = deviceIdKey,
                    photoIdKey = photoIdKey,
                    fileMasterKey = fileMasterKey
                )
                constructed = true
                return keys
            } finally {
                prk.fill(0)
                if (!constructed) {
                    vaultMacKey?.fill(0)
                    deviceIdKey?.fill(0)
                    photoIdKey?.fill(0)
                    fileMasterKey?.fill(0)
                }
            }
        }
    }
}
