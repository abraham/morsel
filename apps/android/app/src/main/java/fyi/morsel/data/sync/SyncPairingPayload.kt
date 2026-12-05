package fyi.morsel.data.sync

import java.util.Base64
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull

/**
 * Pairing payload serialized as `morsel-pair://v1/<base64url>` for offline QR code pairing
 * (specs/device-sync.md Section 3.1 & Section 4.6).
 *
 * Callers MUST [close] (or use `.use { ... }`) immediately after use so [vaultKey] and [passwordOrToken]
 * buffers are zeroed in memory.
 */
class SyncPairingPayload(
    val protocolVersion: Int = SyncKeyHierarchy.PROTOCOL_VERSION,
    val vaultId: String,
    vaultKey: ByteArray,
    val baseUrl: String,
    val username: String,
    passwordOrToken: CharArray? = null
) : AutoCloseable {
    private val vaultKeyBytes: ByteArray = vaultKey.copyOf()
    private val passwordChars: CharArray? = passwordOrToken?.copyOf()

    @Volatile
    private var closed: Boolean = false

    val hasPasswordOrToken: Boolean
        get() = passwordChars != null && passwordChars.isNotEmpty()

    init {
        require(protocolVersion == SyncKeyHierarchy.PROTOCOL_VERSION) {
            "Unsupported pairing protocolVersion: $protocolVersion"
        }
        SyncCrypto.requireCanonicalUuid(vaultId, "vaultId")
        require(vaultKeyBytes.size == SyncKeyHierarchy.VAULT_KEY_BYTES) {
            "vaultKey must be ${SyncKeyHierarchy.VAULT_KEY_BYTES} bytes (got ${vaultKeyBytes.size})"
        }
        SyncWebDavCredentials.validateBaseUrl(baseUrl)
    }

    fun vaultKeyCopy(): ByteArray {
        checkOpen()
        return vaultKeyBytes.copyOf()
    }

    fun passwordOrTokenCopy(): CharArray? {
        checkOpen()
        return passwordChars?.copyOf()
    }

    fun encodeUri(): String {
        checkOpen()
        val vaultKeyBase64 = Base64.getEncoder().encodeToString(vaultKeyBytes)
        val webDavFields = LinkedHashMap<String, JsonPrimitive>(3)
        webDavFields["baseUrl"] = JsonPrimitive(baseUrl)
        webDavFields["username"] = JsonPrimitive(username)
        val pwd = passwordChars
        if (pwd != null && pwd.isNotEmpty()) {
            webDavFields["passwordOrToken"] = JsonPrimitive(String(pwd))
        }
        val root = JsonObject(
            mapOf(
                "protocolVersion" to JsonPrimitive(protocolVersion),
                "vaultId" to JsonPrimitive(vaultId),
                "vaultKeyBase64" to JsonPrimitive(vaultKeyBase64),
                "webDav" to JsonObject(webDavFields)
            )
        )
        val jsonBytes = CanonicalJson.encodeToBytes(root)
        return try {
            val encoded = Base64.getUrlEncoder().withoutPadding().encodeToString(jsonBytes)
            "$URI_PREFIX$encoded"
        } finally {
            jsonBytes.fill(0)
        }
    }

    internal fun secretsZeroed(): Boolean =
        vaultKeyBytes.all { it == 0.toByte() } && (passwordChars == null || passwordChars.all { it == '\u0000' })

    override fun close() {
        closed = true
        vaultKeyBytes.fill(0)
        passwordChars?.fill('\u0000')
    }

    private fun checkOpen() {
        check(!closed) { "SyncPairingPayload has been closed and zeroed" }
    }

    companion object {
        const val URI_PREFIX = "morsel-pair://v1/"

        fun fromSecretBundle(bundle: SyncSecretBundle, includePassword: Boolean): SyncPairingPayload {
            val keyCopy = bundle.vaultKeyCopy()
            // Never share rotating per-device OAuth tokens across devices (davd AUTH.md §2.5).
            val isOAuth = bundle.webDav.isOAuth
            val userChars = if (isOAuth) CharArray(0) else bundle.webDav.usernameCopy()
            val passChars = if (includePassword && !isOAuth) bundle.webDav.passwordOrTokenCopy() else null
            return try {
                SyncPairingPayload(
                    vaultId = bundle.vaultId,
                    vaultKey = keyCopy,
                    baseUrl = bundle.webDav.baseUrl,
                    username = String(userChars),
                    passwordOrToken = passChars
                )
            } finally {
                keyCopy.fill(0)
                userChars.fill('\u0000')
                passChars?.fill('\u0000')
            }
        }

        fun decodeUri(raw: String): SyncPairingPayload {
            val trimmed = raw.trim()
            require(trimmed.startsWith(URI_PREFIX)) { "Invalid pairing URI prefix" }
            val b64 = trimmed.removePrefix(URI_PREFIX)
            require(b64.isNotEmpty()) { "Empty pairing payload" }
            val jsonBytes = try {
                Base64.getUrlDecoder().decode(b64)
            } catch (e: IllegalArgumentException) {
                throw IllegalArgumentException("Malformed base64url in pairing URI", e)
            }
            val keyBytes: ByteArray
            var pwdChars: CharArray? = null
            try {
                val obj = CanonicalJson.parseObject(jsonBytes.toString(Charsets.UTF_8))
                val version = (obj["protocolVersion"] as? JsonPrimitive)?.takeIf { !it.isString }?.intOrNull
                    ?: throw IllegalArgumentException("Missing protocolVersion")
                val vaultId = (obj["vaultId"] as? JsonPrimitive)?.takeIf { it.isString }?.content
                    ?: throw IllegalArgumentException("Missing vaultId")
                val vaultKeyBase64 = (obj["vaultKeyBase64"] as? JsonPrimitive)?.takeIf { it.isString }?.content
                    ?: throw IllegalArgumentException("Missing vaultKeyBase64")
                keyBytes = try {
                    Base64.getDecoder().decode(vaultKeyBase64)
                } catch (e: IllegalArgumentException) {
                    throw IllegalArgumentException("Malformed vaultKeyBase64", e)
                }
                val webDav = obj["webDav"] as? JsonObject
                    ?: throw IllegalArgumentException("Missing webDav object")
                val baseUrl = (webDav["baseUrl"] as? JsonPrimitive)?.takeIf { it.isString }?.content
                    ?: throw IllegalArgumentException("Missing webDav.baseUrl")
                val username = (webDav["username"] as? JsonPrimitive)?.takeIf { it.isString }?.content
                    ?: throw IllegalArgumentException("Missing webDav.username")
                val passwordStr = (webDav["passwordOrToken"] as? JsonPrimitive)?.takeIf { it.isString }?.content
                pwdChars = passwordStr?.toCharArray()
                return try {
                    SyncPairingPayload(
                        protocolVersion = version,
                        vaultId = vaultId,
                        vaultKey = keyBytes,
                        baseUrl = baseUrl,
                        username = username,
                        passwordOrToken = pwdChars
                    )
                } finally {
                    keyBytes.fill(0)
                    pwdChars?.fill('\u0000')
                }
            } finally {
                jsonBytes.fill(0)
            }
        }
    }
}
