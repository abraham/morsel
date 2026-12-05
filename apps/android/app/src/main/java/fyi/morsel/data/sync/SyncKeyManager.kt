package fyi.morsel.data.sync

import android.content.Context
import fyi.morsel.data.crypto.AndroidKeystoreKeyEncryptionKeys
import fyi.morsel.data.crypto.KeyEncryptionKeys
import fyi.morsel.data.crypto.UnrecoverableKeyException
import fyi.morsel.data.crypto.WrappedKeyFile
import java.io.File
import java.net.URI
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.CodingErrorAction

/**
 * WebDAV endpoint and authentication credentials held inside the hardware-wrapped `morsel_sync.key` bundle.
 *
 * Callers MUST [close] (or use `.use { ... }`) immediately after use so [username] and [passwordOrToken] buffers
 * are zeroed in memory. Never persist these fields in `SharedPreferences` or `morsel.db`.
 */
class SyncWebDavCredentials(
    val baseUrl: String,
    username: CharArray,
    passwordOrToken: CharArray,
    oauth: SyncWebDavOAuthConfig? = null
) : AutoCloseable {
    private val usernameChars: CharArray = username.copyOf()
    private val passwordChars: CharArray = passwordOrToken.copyOf()
    val oauth: SyncWebDavOAuthConfig? = oauth?.copy()

    @Volatile
    private var closed: Boolean = false

    val isOAuth: Boolean
        get() = oauth != null

    init {
        validateBaseUrl(baseUrl)
    }

    fun usernameCopy(): CharArray {
        checkOpen()
        return usernameChars.copyOf()
    }

    fun passwordOrTokenCopy(): CharArray {
        checkOpen()
        return passwordChars.copyOf()
    }

    fun copy(): SyncWebDavCredentials {
        checkOpen()
        return SyncWebDavCredentials(
            baseUrl = baseUrl,
            username = usernameChars,
            passwordOrToken = passwordChars,
            oauth = oauth
        )
    }

    internal fun credentialsZeroed(): Boolean = usernameChars.all { it == '\u0000' } &&
        passwordChars.all { it == '\u0000' } &&
        (oauth == null || oauth.isZeroed())

    override fun close() {
        closed = true
        usernameChars.fill('\u0000')
        passwordChars.fill('\u0000')
        oauth?.close()
    }

    private fun checkOpen() {
        check(!closed) { "SyncWebDavCredentials has been closed and zeroed" }
    }

    companion object {
        const val MAX_FIELD_UTF8_BYTES = 4096

        fun fromStrings(baseUrl: String, username: String, passwordOrToken: String): SyncWebDavCredentials {
            val u = username.toCharArray()
            val p = passwordOrToken.toCharArray()
            return try {
                SyncWebDavCredentials(baseUrl = baseUrl.trim(), username = u, passwordOrToken = p)
            } finally {
                u.fill('\u0000')
                p.fill('\u0000')
            }
        }

        fun validateBaseUrl(baseUrl: String) {
            val trimmed = baseUrl.trim()
            require(trimmed.isNotEmpty() && trimmed == baseUrl) {
                "WebDAV base URL must not be blank or have leading/trailing whitespace"
            }
            val uri = try {
                URI(trimmed)
            } catch (e: Exception) {
                throw IllegalArgumentException("Malformed WebDAV base URL", e)
            }
            require(uri.scheme.equals("https", ignoreCase = true)) {
                "WebDAV base URL must use https://"
            }
            require(!uri.host.isNullOrBlank()) { "WebDAV base URL must include a host" }
            require(uri.rawUserInfo == null) { "WebDAV base URL must not contain embedded credentials" }
            require(uri.rawQuery == null && uri.rawFragment == null) {
                "WebDAV base URL must not contain query parameters or fragments"
            }
        }
    }
}

/**
 * Unwrapped sync secret bundle stored in `noBackupFilesDir/morsel_sync.key` (specs/device-sync.md Section 2.1).
 *
 * Callers MUST [close] (or use `.use { ... }`) immediately after use so [vaultKey] and [webDav] credential buffers
 * are zeroed in memory.
 */
class SyncSecretBundle(val vaultId: String, vaultKey: ByteArray, val deviceId: String, webDav: SyncWebDavCredentials) :
    AutoCloseable {
    private val vaultKeyBytes: ByteArray = vaultKey.copyOf()
    val webDav: SyncWebDavCredentials = webDav.copy()

    @Volatile
    private var closed: Boolean = false

    init {
        SyncCrypto.requireCanonicalUuid(vaultId, "vaultId")
        require(vaultKeyBytes.size == SyncKeyHierarchy.VAULT_KEY_BYTES) {
            "vaultKey must be ${SyncKeyHierarchy.VAULT_KEY_BYTES} bytes (got ${vaultKeyBytes.size})"
        }
        SyncCrypto.requireCanonicalUuid(deviceId, "deviceId")
    }

    fun vaultKeyCopy(): ByteArray {
        checkOpen()
        return vaultKeyBytes.copyOf()
    }

    fun deriveVaultKeys(): SyncVaultKeys {
        checkOpen()
        return SyncVaultKeys.derive(vaultId = vaultId, vaultKey = vaultKeyBytes)
    }

    internal fun allSecretsZeroed(): Boolean = vaultKeyBytes.all { it == 0.toByte() } && webDav.credentialsZeroed()

    override fun close() {
        closed = true
        vaultKeyBytes.fill(0)
        webDav.close()
    }

    private fun checkOpen() {
        check(!closed) { "SyncSecretBundle has been closed and zeroed" }
    }
}

/**
 * Owns `noBackupFilesDir/morsel_sync.key` wrapped under `AndroidKeyStore` alias `fyi.morsel.sync.kek.v<N>`
 * (`domain = "sync-state"`, AAD `"fyi.morsel:sync-state:v1:kek=<N>"`, `setUnlockedDeviceRequired(true)`).
 */
class SyncKeyManager(private val keyFile: WrappedKeyFile) {
    private val lock = Any()

    fun hasBundle(): Boolean = synchronized(lock) { keyFile.exists() }

    /** Atomically wraps and persists [bundle] into `morsel_sync.key`. */
    fun write(bundle: SyncSecretBundle) = synchronized(lock) {
        val plaintext = encodeBundle(bundle)
        try {
            keyFile.write(plaintext)
        } finally {
            plaintext.fill(0)
        }
    }

    /**
     * Unwraps and decodes `morsel_sync.key`, or returns `null` if sync is not configured (file absent).
     * Throws [UnrecoverableKeyException] if the Keystore KEK is missing/invalidated or the file is corrupted.
     * Callers MUST close the returned [SyncSecretBundle] in a `finally` block.
     */
    fun read(): SyncSecretBundle? = synchronized(lock) {
        if (!keyFile.exists()) return@synchronized null
        val plaintext = keyFile.read()
        try {
            decodeBundle(plaintext)
        } finally {
            plaintext.fill(0)
        }
    }

    /** Unwraps `morsel_sync.key`, invokes [block], and guarantees the bundle is zeroed before returning. */
    fun <T> withBundle(block: (SyncSecretBundle) -> T): T? {
        val bundle = read() ?: return null
        return bundle.use(block)
    }

    /** Updates WebDAV endpoint/credentials inside `morsel_sync.key` without re-pairing or changing `vaultKey`. */
    fun updateWebDavCredentials(webDav: SyncWebDavCredentials) = synchronized(lock) {
        val existing = read()
            ?: throw IllegalStateException("Cannot update WebDAV credentials when sync bundle does not exist")
        existing.use { current ->
            val keyCopy = current.vaultKeyCopy()
            try {
                SyncSecretBundle(
                    vaultId = current.vaultId,
                    vaultKey = keyCopy,
                    deviceId = current.deviceId,
                    webDav = webDav
                ).use { updated ->
                    write(updated)
                }
            } finally {
                keyCopy.fill(0)
            }
        }
    }

    /**
     * Persists rotated OAuth access/refresh tokens into `morsel_sync.key` if and only if a bundle exists
     * whose active OAuth grant matches [refreshed] (`clientId` and `tokenEndpoint`).
     */
    fun updateOAuthTokensIfMatching(refreshed: SyncWebDavCredentials): Boolean = synchronized(lock) {
        val refreshedOAuth = refreshed.oauth ?: return@synchronized false
        val existing = try {
            read()
        } catch (_: UnrecoverableKeyException) {
            return@synchronized false
        } ?: return@synchronized false

        existing.use { current ->
            val currentOAuth = current.webDav.oauth ?: return@synchronized false
            if (currentOAuth.clientId != refreshedOAuth.clientId ||
                currentOAuth.tokenEndpoint != refreshedOAuth.tokenEndpoint
            ) {
                return@synchronized false
            }
            val keyCopy = current.vaultKeyCopy()
            val accessCopy = refreshed.passwordOrTokenCopy()
            try {
                SyncWebDavCredentials(
                    baseUrl = current.webDav.baseUrl,
                    username = CharArray(0),
                    passwordOrToken = accessCopy,
                    oauth = refreshedOAuth
                ).use { mergedWebDav ->
                    SyncSecretBundle(
                        vaultId = current.vaultId,
                        vaultKey = keyCopy,
                        deviceId = current.deviceId,
                        webDav = mergedWebDav
                    ).use { updatedBundle ->
                        write(updatedBundle)
                    }
                }
                true
            } finally {
                keyCopy.fill(0)
                accessCopy.fill('\u0000')
            }
        }
    }

    /** Re-wraps `morsel_sync.key` under the next Keystore KEK version and deletes the previous KEK. */
    fun rotateKek(): Int = synchronized(lock) { keyFile.rotateKek() }

    /** Deletes `morsel_sync.key` and all `fyi.morsel.sync.kek.*` Keystore aliases. Never touches remote files. */
    fun destroy() = synchronized(lock) { keyFile.destroy() }

    companion object {
        const val KEY_FILE_NAME = "morsel_sync.key"
        internal const val KEY_DOMAIN = "sync-state"

        private const val BUNDLE_FORMAT_VERSION_V1: Byte = 1
        private const val BUNDLE_FORMAT_VERSION_V2: Byte = 2
        private const val FIXED_HEADER_BYTES =
            1 + SyncKeyHierarchy.UUID_BYTES + SyncKeyHierarchy.VAULT_KEY_BYTES + SyncKeyHierarchy.UUID_BYTES
        private const val LENGTH_PREFIX_BYTES = 2
        private const val UNSIGNED_SHORT_MASK = 0xFFFF

        fun create(
            context: Context,
            keks: KeyEncryptionKeys =
                AndroidKeystoreKeyEncryptionKeys(AndroidKeystoreKeyEncryptionKeys.SYNC_ALIAS_PREFIX),
            keyFileName: String = KEY_FILE_NAME
        ): SyncKeyManager {
            val appContext = context.applicationContext
            val keyFile = WrappedKeyFile(
                file = lazy { File(appContext.noBackupFilesDir, keyFileName) },
                domain = KEY_DOMAIN,
                keks = keks
            )
            return SyncKeyManager(keyFile)
        }

        private fun encodeBundle(bundle: SyncSecretBundle): ByteArray {
            val vaultIdBytes = SyncCrypto.uuidToBytes(bundle.vaultId, "vaultId")
            val deviceIdBytes = SyncCrypto.uuidToBytes(bundle.deviceId, "deviceId")
            val vaultKey = bundle.vaultKeyCopy()
            val usernameChars = bundle.webDav.usernameCopy()
            val passwordChars = bundle.webDav.passwordOrTokenCopy()
            val baseUrlBytes = bundle.webDav.baseUrl.toByteArray(Charsets.UTF_8)
            val oauth = bundle.webDav.oauth
            var usernameBytes: ByteArray? = null
            var passwordBytes: ByteArray? = null
            var refreshChars: CharArray? = null
            var refreshBytes: ByteArray? = null
            try {
                usernameBytes = encodeUtf8Chars(usernameChars)
                passwordBytes = encodeUtf8Chars(passwordChars)
                requireFieldLength(baseUrlBytes.size, "WebDAV base URL")
                requireFieldLength(usernameBytes.size, "WebDAV username")
                requireFieldLength(passwordBytes.size, "WebDAV password/token")

                val coreLen = FIXED_HEADER_BYTES +
                    LENGTH_PREFIX_BYTES + baseUrlBytes.size +
                    LENGTH_PREFIX_BYTES + usernameBytes.size +
                    LENGTH_PREFIX_BYTES + passwordBytes.size

                if (oauth == null) {
                    val buffer = ByteBuffer.allocate(coreLen)
                    buffer.put(BUNDLE_FORMAT_VERSION_V1)
                    buffer.put(vaultIdBytes)
                    buffer.put(vaultKey)
                    buffer.put(deviceIdBytes)
                    writeLengthPrefixed(buffer, baseUrlBytes)
                    writeLengthPrefixed(buffer, usernameBytes)
                    writeLengthPrefixed(buffer, passwordBytes)
                    return buffer.array()
                }

                val clientIdBytes = oauth.clientId.toByteArray(Charsets.UTF_8)
                val issuerBytes = oauth.issuer.toByteArray(Charsets.UTF_8)
                val tokenEndpointBytes = oauth.tokenEndpoint.toByteArray(Charsets.UTF_8)
                val revocationBytes = (oauth.revocationEndpoint ?: "").toByteArray(Charsets.UTF_8)
                refreshChars = oauth.refreshTokenCopy()
                refreshBytes = encodeUtf8Chars(refreshChars)
                requireFieldLength(clientIdBytes.size, "OAuth clientId")
                requireFieldLength(issuerBytes.size, "OAuth issuer")
                requireFieldLength(tokenEndpointBytes.size, "OAuth tokenEndpoint")
                requireFieldLength(revocationBytes.size, "OAuth revocationEndpoint")
                requireFieldLength(refreshBytes.size, "OAuth refreshToken")

                val expiresAt = oauth.accessTokenExpiresAtEpochMs
                val oauthLen = 1 +
                    LENGTH_PREFIX_BYTES + clientIdBytes.size +
                    LENGTH_PREFIX_BYTES + issuerBytes.size +
                    LENGTH_PREFIX_BYTES + tokenEndpointBytes.size +
                    LENGTH_PREFIX_BYTES + revocationBytes.size +
                    LENGTH_PREFIX_BYTES + refreshBytes.size +
                    1 + (if (expiresAt != null) Long.SIZE_BYTES else 0)

                val buffer = ByteBuffer.allocate(coreLen + oauthLen)
                buffer.put(BUNDLE_FORMAT_VERSION_V2)
                buffer.put(vaultIdBytes)
                buffer.put(vaultKey)
                buffer.put(deviceIdBytes)
                writeLengthPrefixed(buffer, baseUrlBytes)
                writeLengthPrefixed(buffer, usernameBytes)
                writeLengthPrefixed(buffer, passwordBytes)
                buffer.put(1.toByte())
                writeLengthPrefixed(buffer, clientIdBytes)
                writeLengthPrefixed(buffer, issuerBytes)
                writeLengthPrefixed(buffer, tokenEndpointBytes)
                writeLengthPrefixed(buffer, revocationBytes)
                writeLengthPrefixed(buffer, refreshBytes)
                buffer.put(if (expiresAt != null) 1.toByte() else 0.toByte())
                if (expiresAt != null) {
                    buffer.putLong(expiresAt)
                }
                return buffer.array()
            } finally {
                vaultKey.fill(0)
                usernameChars.fill('\u0000')
                passwordChars.fill('\u0000')
                usernameBytes?.fill(0)
                passwordBytes?.fill(0)
                refreshChars?.fill('\u0000')
                refreshBytes?.fill(0)
            }
        }

        private fun decodeBundle(plaintext: ByteArray): SyncSecretBundle {
            if (plaintext.size < FIXED_HEADER_BYTES + LENGTH_PREFIX_BYTES * 3) {
                throw UnrecoverableKeyException("Sync secret bundle is truncated")
            }
            val buffer = ByteBuffer.wrap(plaintext)
            val version = buffer.get()
            if (version != BUNDLE_FORMAT_VERSION_V1 && version != BUNDLE_FORMAT_VERSION_V2) {
                throw UnrecoverableKeyException("Unsupported sync secret bundle version: $version")
            }

            val vaultIdBytes = ByteArray(SyncKeyHierarchy.UUID_BYTES).also(buffer::get)
            val vaultKey = ByteArray(SyncKeyHierarchy.VAULT_KEY_BYTES).also(buffer::get)
            val deviceIdBytes = ByteArray(SyncKeyHierarchy.UUID_BYTES).also(buffer::get)
            var baseUrlBytes: ByteArray? = null
            var usernameBytes: ByteArray? = null
            var passwordBytes: ByteArray? = null
            var usernameChars: CharArray? = null
            var passwordChars: CharArray? = null
            var oauthConfig: SyncWebDavOAuthConfig? = null
            try {
                baseUrlBytes = readLengthPrefixed(buffer, "baseUrl")
                usernameBytes = readLengthPrefixed(buffer, "username")
                passwordBytes = readLengthPrefixed(buffer, "passwordOrToken")
                if (version == BUNDLE_FORMAT_VERSION_V2) {
                    oauthConfig = decodeOAuthSection(buffer)
                }
                if (buffer.hasRemaining()) {
                    throw UnrecoverableKeyException("Sync secret bundle contains trailing bytes")
                }

                val vaultId = SyncCrypto.bytesToUuid(vaultIdBytes)
                val deviceId = SyncCrypto.bytesToUuid(deviceIdBytes)
                val baseUrl = baseUrlBytes.toString(Charsets.UTF_8)
                usernameChars = decodeUtf8Chars(usernameBytes)
                passwordChars = decodeUtf8Chars(passwordBytes)

                val webDav = try {
                    SyncWebDavCredentials(
                        baseUrl = baseUrl,
                        username = usernameChars,
                        passwordOrToken = passwordChars,
                        oauth = oauthConfig
                    )
                } catch (e: IllegalArgumentException) {
                    throw UnrecoverableKeyException("Sync secret bundle has invalid WebDAV URL", e)
                }
                return webDav.use { creds ->
                    SyncSecretBundle(
                        vaultId = vaultId,
                        vaultKey = vaultKey,
                        deviceId = deviceId,
                        webDav = creds
                    )
                }
            } finally {
                vaultKey.fill(0)
                baseUrlBytes?.fill(0)
                usernameBytes?.fill(0)
                passwordBytes?.fill(0)
                usernameChars?.fill('\u0000')
                passwordChars?.fill('\u0000')
                oauthConfig?.close()
            }
        }

        private fun decodeOAuthSection(buffer: ByteBuffer): SyncWebDavOAuthConfig? {
            if (!buffer.hasRemaining()) {
                throw UnrecoverableKeyException("Sync secret bundle truncated before OAuth flag")
            }
            val hasOAuth = buffer.get()
            if (hasOAuth == 0.toByte()) return null
            if (hasOAuth != 1.toByte()) {
                throw UnrecoverableKeyException("Invalid OAuth flag in sync secret bundle: $hasOAuth")
            }
            var clientIdBytes: ByteArray? = null
            var issuerBytes: ByteArray? = null
            var tokenEndpointBytes: ByteArray? = null
            var revocationBytes: ByteArray? = null
            var refreshBytes: ByteArray? = null
            var refreshChars: CharArray? = null
            try {
                clientIdBytes = readLengthPrefixed(buffer, "oauth.clientId")
                issuerBytes = readLengthPrefixed(buffer, "oauth.issuer")
                tokenEndpointBytes = readLengthPrefixed(buffer, "oauth.tokenEndpoint")
                revocationBytes = readLengthPrefixed(buffer, "oauth.revocationEndpoint")
                refreshBytes = readLengthPrefixed(buffer, "oauth.refreshToken")
                if (!buffer.hasRemaining()) {
                    throw UnrecoverableKeyException("Sync secret bundle truncated before OAuth expiry flag")
                }
                val hasExpiresAt = buffer.get()
                val expiresAt = when (hasExpiresAt) {
                    0.toByte() -> null

                    1.toByte() -> {
                        if (buffer.remaining() < Long.SIZE_BYTES) {
                            throw UnrecoverableKeyException("Sync secret bundle truncated reading OAuth expiry")
                        }
                        buffer.long
                    }

                    else -> throw UnrecoverableKeyException("Invalid OAuth expiry flag: $hasExpiresAt")
                }
                refreshChars = decodeUtf8Chars(refreshBytes)
                val revocationStr = revocationBytes.toString(Charsets.UTF_8).takeIf { it.isNotEmpty() }
                return try {
                    SyncWebDavOAuthConfig(
                        clientId = clientIdBytes.toString(Charsets.UTF_8),
                        issuer = issuerBytes.toString(Charsets.UTF_8),
                        tokenEndpoint = tokenEndpointBytes.toString(Charsets.UTF_8),
                        revocationEndpoint = revocationStr,
                        refreshToken = refreshChars,
                        accessTokenExpiresAtEpochMs = expiresAt
                    )
                } catch (e: IllegalArgumentException) {
                    throw UnrecoverableKeyException("Sync secret bundle has invalid OAuth metadata", e)
                }
            } finally {
                clientIdBytes?.fill(0)
                issuerBytes?.fill(0)
                tokenEndpointBytes?.fill(0)
                revocationBytes?.fill(0)
                refreshBytes?.fill(0)
                refreshChars?.fill('\u0000')
            }
        }

        private fun requireFieldLength(size: Int, label: String) {
            require(size <= SyncWebDavCredentials.MAX_FIELD_UTF8_BYTES) { "$label exceeds max length" }
        }

        private fun writeLengthPrefixed(buffer: ByteBuffer, bytes: ByteArray) {
            buffer.putShort(bytes.size.toShort())
            buffer.put(bytes)
        }

        private fun readLengthPrefixed(buffer: ByteBuffer, fieldName: String): ByteArray {
            if (buffer.remaining() < LENGTH_PREFIX_BYTES) {
                throw UnrecoverableKeyException("Sync secret bundle truncated before $fieldName length")
            }
            val length = buffer.short.toInt() and UNSIGNED_SHORT_MASK
            if (length > SyncWebDavCredentials.MAX_FIELD_UTF8_BYTES || buffer.remaining() < length) {
                throw UnrecoverableKeyException("Sync secret bundle truncated reading $fieldName")
            }
            return ByteArray(length).also(buffer::get)
        }

        private fun encodeUtf8Chars(chars: CharArray): ByteArray {
            val encoder = Charsets.UTF_8.newEncoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
            val byteBuffer = encoder.encode(CharBuffer.wrap(chars))
            val result = ByteArray(byteBuffer.remaining())
            byteBuffer.get(result)
            if (byteBuffer.hasArray()) {
                byteBuffer.array().fill(0)
            }
            return result
        }

        private fun decodeUtf8Chars(bytes: ByteArray): CharArray {
            val decoder = Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
            val charBuffer = try {
                decoder.decode(ByteBuffer.wrap(bytes))
            } catch (e: Exception) {
                throw UnrecoverableKeyException("Sync secret bundle contains invalid UTF-8", e)
            }
            val result = CharArray(charBuffer.remaining())
            charBuffer.get(result)
            if (charBuffer.hasArray()) {
                charBuffer.array().fill('\u0000')
            }
            return result
        }
    }
}
