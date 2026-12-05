package fyi.morsel.data.sync

import java.net.URI
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * Persisted OAuth 2.0 broker grant metadata stored alongside the current access token inside
 * hardware-wrapped `morsel_sync.key` (format v2).
 *
 * Callers MUST [close] (or use `.use { ... }`) immediately after use so [refreshTokenChars] is zeroed.
 */
class SyncWebDavOAuthConfig(
    val clientId: String,
    val issuer: String,
    val tokenEndpoint: String,
    val revocationEndpoint: String?,
    refreshToken: CharArray,
    val accessTokenExpiresAtEpochMs: Long?
) : AutoCloseable {
    private val refreshTokenChars: CharArray = refreshToken.copyOf()

    @Volatile
    private var closed: Boolean = false

    init {
        require(clientId.isNotBlank()) { "OAuth clientId must not be blank" }
        validateHttpsEndpoint(issuer, "OAuth issuer")
        validateHttpsEndpoint(tokenEndpoint, "OAuth tokenEndpoint")
        if (revocationEndpoint != null) {
            validateHttpsEndpoint(revocationEndpoint, "OAuth revocationEndpoint")
        }
    }

    val hasRefreshToken: Boolean
        get() {
            checkOpen()
            return refreshTokenChars.isNotEmpty()
        }

    fun refreshTokenCopy(): CharArray {
        checkOpen()
        return refreshTokenChars.copyOf()
    }

    fun copy(
        refreshToken: CharArray = refreshTokenChars,
        accessTokenExpiresAtEpochMs: Long? = this.accessTokenExpiresAtEpochMs
    ): SyncWebDavOAuthConfig {
        checkOpen()
        return SyncWebDavOAuthConfig(
            clientId = clientId,
            issuer = issuer,
            tokenEndpoint = tokenEndpoint,
            revocationEndpoint = revocationEndpoint,
            refreshToken = refreshToken,
            accessTokenExpiresAtEpochMs = accessTokenExpiresAtEpochMs
        )
    }

    internal fun isZeroed(): Boolean = refreshTokenChars.all { it == '\u0000' }

    override fun close() {
        closed = true
        refreshTokenChars.fill('\u0000')
    }

    private fun checkOpen() {
        check(!closed) { "SyncWebDavOAuthConfig has been closed and zeroed" }
    }

    companion object {
        fun fromStrings(
            clientId: String,
            issuer: String,
            tokenEndpoint: String,
            revocationEndpoint: String?,
            refreshToken: String,
            accessTokenExpiresAtEpochMs: Long?
        ): SyncWebDavOAuthConfig {
            val chars = refreshToken.toCharArray()
            return try {
                SyncWebDavOAuthConfig(
                    clientId = clientId,
                    issuer = issuer,
                    tokenEndpoint = tokenEndpoint,
                    revocationEndpoint = revocationEndpoint,
                    refreshToken = chars,
                    accessTokenExpiresAtEpochMs = accessTokenExpiresAtEpochMs
                )
            } finally {
                chars.fill('\u0000')
            }
        }

        internal fun validateHttpsEndpoint(rawUrl: String, label: String) {
            val trimmed = rawUrl.trim()
            require(trimmed.isNotEmpty() && trimmed == rawUrl) { "$label must not be blank" }
            val uri = try {
                URI(trimmed)
            } catch (e: Exception) {
                throw IllegalArgumentException("Malformed $label", e)
            }
            require(uri.scheme.equals("https", ignoreCase = true)) { "$label must use https://" }
            require(!uri.host.isNullOrBlank()) { "$label must include a host" }
            require(uri.rawUserInfo == null) { "$label must not contain embedded credentials" }
            require(uri.rawQuery == null && uri.rawFragment == null) {
                "$label must not contain query parameters or fragments"
            }
        }
    }
}

/**
 * Validated RFC 9728 Protected Resource + RFC 8414 Authorization Server metadata for a WebDAV server.
 */
data class WebDavOAuthServerMetadata(
    val resource: String,
    val issuer: String,
    val authorizationEndpoint: String,
    val tokenEndpoint: String,
    val registrationEndpoint: String,
    val revocationEndpoint: String?,
    val scopesSupported: List<String>,
    val authorizationResponseIssSupported: Boolean
) {
    /**
     * Requests `dav:write` plus `offline_access` (when supported) per davd AUTH.md §2.3.
     */
    val requestedScope: String
        get() = if (scopesSupported.isEmpty() || SCOPE_OFFLINE_ACCESS in scopesSupported) {
            "$SCOPE_DAV_WRITE $SCOPE_OFFLINE_ACCESS"
        } else {
            SCOPE_DAV_WRITE
        }

    companion object {
        const val SCOPE_DAV_READ = "dav:read"
        const val SCOPE_DAV_WRITE = "dav:write"
        const val SCOPE_OFFLINE_ACCESS = "offline_access"
    }
}

sealed interface WebDavOAuthDiscoveryResult {
    data class Supported(val metadata: WebDavOAuthServerMetadata) : WebDavOAuthDiscoveryResult

    data object NotSupported : WebDavOAuthDiscoveryResult

    data class Failure(val reason: SyncProbeFailureReason, val detail: String? = null) : WebDavOAuthDiscoveryResult
}

/**
 * In-memory pending OAuth authorization request holding the single-use PKCE `code_verifier`.
 * Must never be persisted to disk or `SavedStateHandle`; zeroed via [close].
 */
class WebDavOAuthAuthorizationRequest(
    val authorizationUrl: String,
    val state: String,
    val redirectUri: String,
    val clientId: String,
    val metadata: WebDavOAuthServerMetadata,
    val requestedBaseUrl: String,
    codeVerifier: CharArray
) : AutoCloseable {
    private val verifierChars: CharArray = codeVerifier.copyOf()

    @Volatile
    private var closed: Boolean = false

    fun codeVerifierCopy(): CharArray {
        check(!closed) { "WebDavOAuthAuthorizationRequest has been closed and zeroed" }
        return verifierChars.copyOf()
    }

    override fun close() {
        closed = true
        verifierChars.fill('\u0000')
    }
}

data class WebDavOAuthCallbackPayload(
    val code: String?,
    val state: String?,
    val iss: String?,
    val error: String?,
    val errorDescription: String?
)

enum class WebDavOAuthErrorKind {
    ACCESS_DENIED,
    INVALID_STATE,
    ISSUER_MISMATCH,
    INVALID_GRANT,
    REGISTRATION_FAILED,
    TOKEN_EXCHANGE_FAILED,
    RATE_LIMITED,
    CERTIFICATE_ERROR,
    NETWORK_ERROR,
    SERVER_ERROR
}

sealed interface WebDavOAuthTokenResult {
    data class Success(val credentials: SyncWebDavCredentials, val grantedScope: String?) : WebDavOAuthTokenResult

    data class Failure(val kind: WebDavOAuthErrorKind, val detail: String? = null) : WebDavOAuthTokenResult
}

/**
 * Cryptographic, header-parsing, and URL canonicalization helpers for WebDAV OAuth 2.0 (davd AUTH.md §2).
 */
object WebDavOAuthCrypto {
    private const val RANDOM_BYTES = 32
    private const val MAX_CLIENT_NAME_CHARS = 100
    private const val WELL_KNOWN_PROTECTED_RESOURCE_PREFIX = "/.well-known/oauth-protected-resource"
    private val secureRandom = SecureRandom()

    fun generatePkceVerifier(): CharArray {
        val bytes = ByteArray(RANDOM_BYTES)
        secureRandom.nextBytes(bytes)
        return try {
            Base64.getUrlEncoder().withoutPadding().encodeToString(bytes).toCharArray()
        } finally {
            bytes.fill(0)
        }
    }

    /** Computes RFC 7636 S256 `code_challenge` (43 base64url chars without padding). */
    fun computePkceS256Challenge(verifier: CharArray): String {
        val ascii = ByteArray(verifier.size) { index -> verifier[index].code.toByte() }
        return try {
            val digest = MessageDigest.getInstance("SHA-256").digest(ascii)
            Base64.getUrlEncoder().withoutPadding().encodeToString(digest)
        } finally {
            ascii.fill(0)
        }
    }

    fun generateState(): String {
        val bytes = ByteArray(RANDOM_BYTES)
        secureRandom.nextBytes(bytes)
        return try {
            Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
        } finally {
            bytes.fill(0)
        }
    }

    fun constantTimeEquals(a: String, b: String): Boolean =
        MessageDigest.isEqual(a.toByteArray(Charsets.UTF_8), b.toByteArray(Charsets.UTF_8))

    /**
     * Builds a sanitized DCR `client_name` of 1–100 printable characters (davd AUTH.md §2.4).
     */
    fun formatClientName(deviceDisplayName: String): String {
        val cleaned = deviceDisplayName
            .filter { !it.isISOControl() }
            .trim()
            .replace(Regex("\\s+"), " ")
        val full = if (cleaned.isEmpty()) "Morsel" else "Morsel ($cleaned)"
        return full.take(MAX_CLIENT_NAME_CHARS).trim()
    }

    /**
     * Extracts `resource_metadata` from RFC 6750 / RFC 9728 `WWW-Authenticate: Bearer ...` header(s).
     * Handles both multiple `WWW-Authenticate` header lines and comma-merged challenges on a single line.
     */
    fun extractBearerResourceMetadataUrl(wwwAuthenticateHeaders: List<String>): String? {
        for (header in wwwAuthenticateHeaders) {
            val parsed = parseBearerResourceMetadataFromHeader(header)
            if (parsed != null) return parsed
        }
        return null
    }

    private fun parseBearerResourceMetadataFromHeader(header: String): String? {
        var i = 0
        val len = header.length
        while (i < len) {
            i = skipWhitespaceAndCommas(header, i)
            if (i >= len) break

            val schemeStart = i
            while (i < len && isTokenChar(header[i])) i++
            val scheme = header.substring(schemeStart, i)
            i = skipHorizontalWhitespace(header, i)

            if (scheme.isEmpty()) {
                i++
                continue
            }

            val isBearer = scheme.equals("Bearer", ignoreCase = true)
            // Consume auth-params for this challenge until a new challenge scheme or end-of-header.
            while (i < len) {
                i = skipHorizontalWhitespace(header, i)
                if (i >= len) break
                if (header[i] == ',') {
                    i++
                    i = skipHorizontalWhitespace(header, i)
                    // Peek ahead: if next token is NOT followed by '=', it is the next auth scheme.
                    if (isNextTokenNewScheme(header, i)) break
                    continue
                }
                if (isNextTokenNewScheme(header, i)) break

                val paramStart = i
                while (i < len && isTokenChar(header[i])) i++
                val paramName = header.substring(paramStart, i)
                i = skipHorizontalWhitespace(header, i)
                if (i >= len || header[i] != '=') {
                    // Token68 or malformed parameter; skip to next comma.
                    while (i < len && header[i] != ',') i++
                    continue
                }
                i++ // consume '='
                i = skipHorizontalWhitespace(header, i)
                val (value, nextIndex) = readAuthParamValue(header, i)
                i = nextIndex
                if (isBearer && paramName.equals("resource_metadata", ignoreCase = true) && value.isNotBlank()) {
                    return value
                }
            }
        }
        return null
    }

    private fun isNextTokenNewScheme(header: String, start: Int): Boolean {
        var idx = start
        while (idx < header.length && isTokenChar(header[idx])) idx++
        if (idx == start) return false
        idx = skipHorizontalWhitespace(header, idx)
        return idx >= header.length || header[idx] != '='
    }

    private fun readAuthParamValue(header: String, start: Int): Pair<String, Int> {
        if (start >= header.length) return "" to start
        if (header[start] == '"') {
            val sb = StringBuilder()
            var i = start + 1
            while (i < header.length) {
                val ch = header[i]
                if (ch == '\\' && i + 1 < header.length) {
                    sb.append(header[i + 1])
                    i += 2
                } else if (ch == '"') {
                    return sb.toString() to (i + 1)
                } else {
                    sb.append(ch)
                    i++
                }
            }
            return sb.toString() to i
        }
        var i = start
        while (i < header.length && header[i] != ',' && !header[i].isWhitespace()) i++
        return header.substring(start, i) to i
    }

    private fun skipWhitespaceAndCommas(s: String, start: Int): Int {
        var i = start
        while (i < s.length && (s[i].isWhitespace() || s[i] == ',')) i++
        return i
    }

    private fun skipHorizontalWhitespace(s: String, start: Int): Int {
        var i = start
        while (i < s.length && (s[i] == ' ' || s[i] == '\t')) i++
        return i
    }

    private fun isTokenChar(ch: Char): Boolean = ch.code in 0x21..0x7E && ch !in "()<>@,;:\\\"/[]?={}"

    /**
     * Verifies RFC 9728 §3.3: `resource` MUST equal the resource identifier that
     * `/.well-known/oauth-protected-resource` was inserted into.
     */
    fun matchesExpectedProtectedResource(metadataUrl: HttpUrl, advertisedResource: String): Boolean {
        val resourceUrl = advertisedResource.toHttpUrlOrNull() ?: return false
        if (!resourceUrl.isHttps || !metadataUrl.isHttps) return false
        if (!resourceUrl.host.equals(metadataUrl.host, ignoreCase = true) || resourceUrl.port != metadataUrl.port) {
            return false
        }
        if (resourceUrl.username.isNotEmpty() || resourceUrl.password.isNotEmpty()) return false
        if (resourceUrl.encodedQuery != null || resourceUrl.encodedFragment != null) return false

        val metaPath = metadataUrl.encodedPath
        if (metaPath != WELL_KNOWN_PROTECTED_RESOURCE_PREFIX &&
            !metaPath.startsWith("$WELL_KNOWN_PROTECTED_RESOURCE_PREFIX/")
        ) {
            return false
        }
        val expectedPath = metaPath.removePrefix(WELL_KNOWN_PROTECTED_RESOURCE_PREFIX).trimEnd('/')
        val actualPath = resourceUrl.encodedPath.trimEnd('/')
        return expectedPath == actualPath
    }

    /**
     * Resolves the effective WebDAV `baseUrl` after token exchange, honoring `davd`'s `dav_url` extension
     * (AUTH.md §2.2 & §2.3) when it is same-origin HTTPS and either selects a vault or matches the entered URL.
     * If the user entered a subfolder inside the granted `dav_url`, preserves the subfolder.
     */
    fun resolveEffectiveWebDavBaseUrl(requestedBaseUrl: String, davUrl: String?): String {
        val trimmedRequested = requestedBaseUrl.trim()
        if (davUrl.isNullOrBlank()) return trimmedRequested
        val trimmedDav = davUrl.trim()
        val reqHttp = trimmedRequested.toHttpUrlOrNull() ?: return trimmedRequested
        val davHttp = trimmedDav.toHttpUrlOrNull() ?: return trimmedRequested
        if (!davHttp.isHttps || !reqHttp.isHttps) return trimmedRequested
        if (!davHttp.host.equals(reqHttp.host, ignoreCase = true) || davHttp.port != reqHttp.port) {
            return trimmedRequested
        }
        if (davHttp.username.isNotEmpty() || davHttp.password.isNotEmpty()) return trimmedRequested
        if (davHttp.encodedQuery != null || davHttp.encodedFragment != null) return trimmedRequested

        val davPathWithSlash = if (davHttp.encodedPath.endsWith("/")) {
            davHttp.encodedPath
        } else {
            "${davHttp.encodedPath}/"
        }
        val reqPathWithSlash = if (reqHttp.encodedPath.endsWith("/")) {
            reqHttp.encodedPath
        } else {
            "${reqHttp.encodedPath}/"
        }
        // Keep a user-specified subfolder inside the granted vault; otherwise adopt the granted vault's dav_url.
        return if (reqPathWithSlash.startsWith(davPathWithSlash) && reqPathWithSlash.length > davPathWithSlash.length) {
            trimmedRequested
        } else {
            davHttp.newBuilder().encodedPath(davPathWithSlash).build().toString()
        }
    }

    fun isSameOriginHttps(origin: HttpUrl, candidate: HttpUrl): Boolean = candidate.isHttps &&
        origin.isHttps &&
        candidate.host.equals(origin.host, ignoreCase = true) &&
        candidate.port == origin.port &&
        candidate.username.isEmpty() &&
        candidate.password.isEmpty() &&
        candidate.encodedQuery == null &&
        candidate.encodedFragment == null
}
