package fyi.morsel.data.sync

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.time.Clock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.longOrNull
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * Pure JSON parsing and RFC 9728 / RFC 8414 / RFC 6749 response validation helpers for [HttpWebDavOAuthClient].
 */
internal object WebDavOAuthResponseParser {
    const val MAX_METADATA_BYTES = 256 * 1024
    private const val WELL_KNOWN_PROTECTED_RESOURCE = "/.well-known/oauth-protected-resource"
    private const val WELL_KNOWN_AUTH_SERVER = "/.well-known/oauth-authorization-server"
    private val jsonParser = Json { ignoreUnknownKeys = true }

    fun buildWellKnownResourceCandidates(targetUrl: HttpUrl): List<HttpUrl> {
        val origin = targetUrl.newBuilder().encodedPath("/").query(null).fragment(null).build()
        val trimmedPath = targetUrl.encodedPath.trimEnd('/')
        val candidates = ArrayList<HttpUrl>(2)
        if (trimmedPath.isNotEmpty()) {
            candidates += origin.newBuilder()
                .encodedPath("$WELL_KNOWN_PROTECTED_RESOURCE$trimmedPath")
                .build()
        }
        candidates += origin.newBuilder().encodedPath(WELL_KNOWN_PROTECTED_RESOURCE).build()
        return candidates
    }

    fun buildAuthServerMetadataUrl(authServerUrl: HttpUrl): HttpUrl {
        val path = authServerUrl.encodedPath.trimEnd('/')
        val metadataPath = if (path.isEmpty()) WELL_KNOWN_AUTH_SERVER else "$WELL_KNOWN_AUTH_SERVER$path"
        return authServerUrl.newBuilder().encodedPath(metadataPath).query(null).fragment(null).build()
    }

    fun parseProtectedResourceMetadata(
        protectedResourceUrl: HttpUrl,
        prmJson: JsonObject
    ): Pair<String, List<String>>? {
        val resource = prmJson.stringOrNull("resource") ?: return null
        if (!WebDavOAuthCrypto.matchesExpectedProtectedResource(protectedResourceUrl, resource)) {
            return null
        }
        val bearerMethods = prmJson.stringListOrEmpty("bearer_methods_supported")
        if (bearerMethods.isNotEmpty() && "header" !in bearerMethods) {
            return null
        }
        val authServers = prmJson.stringListOrEmpty("authorization_servers")
        if (authServers.isEmpty()) return null
        return resource to authServers
    }

    fun parseAuthServerMetadata(
        resource: String,
        authServerRaw: String,
        prmJson: JsonObject,
        asJson: JsonObject
    ): WebDavOAuthServerMetadata? {
        val issuer = asJson.stringOrNull("issuer") ?: return null
        if (issuer.trimEnd('/') != authServerRaw.trimEnd('/')) return null

        val authorizationEndpoint = asJson.stringOrNull("authorization_endpoint") ?: return null
        val tokenEndpoint = asJson.stringOrNull("token_endpoint") ?: return null
        val registrationEndpoint = asJson.stringOrNull("registration_endpoint") ?: return null
        val revocationEndpoint = asJson.stringOrNull("revocation_endpoint")

        if (!isValidHttpsUrl(authorizationEndpoint) ||
            !isValidHttpsUrl(tokenEndpoint) ||
            !isValidHttpsUrl(registrationEndpoint) ||
            (revocationEndpoint != null && !isValidHttpsUrl(revocationEndpoint))
        ) {
            return null
        }

        val responseTypes = asJson.stringListOrEmpty("response_types_supported")
        val grantTypes = asJson.stringListOrEmpty("grant_types_supported")
        val pkceMethods = asJson.stringListOrEmpty("code_challenge_methods_supported")
        val authMethods = asJson.stringListOrEmpty("token_endpoint_auth_methods_supported")
        val scopesSupported = asJson.stringListOrEmpty("scopes_supported")
            .ifEmpty { prmJson.stringListOrEmpty("scopes_supported") }

        val supportsCode = "code" in responseTypes
        val supportsAuthCodeGrant = grantTypes.isEmpty() || "authorization_code" in grantTypes
        val supportsS256 = "S256" in pkceMethods
        val supportsPublicClient = authMethods.isEmpty() || "none" in authMethods
        val supportsWrite = scopesSupported.isEmpty() || WebDavOAuthServerMetadata.SCOPE_DAV_WRITE in scopesSupported

        if (!supportsCode || !supportsAuthCodeGrant || !supportsS256 || !supportsPublicClient || !supportsWrite) {
            return null
        }

        val issSupported = (asJson["authorization_response_iss_parameter_supported"] as? JsonPrimitive)
            ?.booleanOrNull == true

        return WebDavOAuthServerMetadata(
            resource = resource,
            issuer = issuer,
            authorizationEndpoint = authorizationEndpoint,
            tokenEndpoint = tokenEndpoint,
            registrationEndpoint = registrationEndpoint,
            revocationEndpoint = revocationEndpoint,
            scopesSupported = scopesSupported,
            authorizationResponseIssSupported = issSupported
        )
    }

    fun parseTokenSuccessResponse(
        bodyStream: InputStream,
        clientId: String,
        issuer: String,
        tokenEndpoint: String,
        revocationEndpoint: String?,
        fallbackBaseUrl: String,
        fallbackRefreshToken: CharArray?,
        clock: Clock
    ): WebDavOAuthTokenResult {
        val bytes = readBoundedBytes(bodyStream, MAX_METADATA_BYTES)
            ?: return WebDavOAuthTokenResult.Failure(
                WebDavOAuthErrorKind.TOKEN_EXCHANGE_FAILED,
                "Token response too large"
            )
        return try {
            val json = parseJsonObjectOrNull(bytes)
                ?: return WebDavOAuthTokenResult.Failure(
                    WebDavOAuthErrorKind.TOKEN_EXCHANGE_FAILED,
                    "Malformed token response JSON"
                )
            val accessToken = json.stringOrNull("access_token")?.takeIf { it.isNotBlank() }
                ?: return WebDavOAuthTokenResult.Failure(
                    WebDavOAuthErrorKind.TOKEN_EXCHANGE_FAILED,
                    "Missing access_token"
                )
            val tokenType = json.stringOrNull("token_type")
            if (!tokenType.equals("Bearer", ignoreCase = true)) {
                return WebDavOAuthTokenResult.Failure(
                    WebDavOAuthErrorKind.TOKEN_EXCHANGE_FAILED,
                    "Unsupported token_type: $tokenType"
                )
            }
            val expiresInSeconds = (json["expires_in"] as? JsonPrimitive)?.longOrNull
            val expiresAtMs = expiresInSeconds?.takeIf { it > 0L }?.let { clock.millis() + it * 1000L }
            val newRefreshTokenStr = json.stringOrNull("refresh_token")
            val grantedScope = json.stringOrNull("scope")
            val davUrl = json.stringOrNull("dav_url")
            val effectiveBaseUrl = WebDavOAuthCrypto.resolveEffectiveWebDavBaseUrl(fallbackBaseUrl, davUrl)

            val refreshChars = newRefreshTokenStr?.toCharArray() ?: fallbackRefreshToken?.copyOf() ?: CharArray(0)
            val accessChars = accessToken.toCharArray()
            try {
                val oauthConfig = SyncWebDavOAuthConfig(
                    clientId = clientId,
                    issuer = issuer,
                    tokenEndpoint = tokenEndpoint,
                    revocationEndpoint = revocationEndpoint,
                    refreshToken = refreshChars,
                    accessTokenExpiresAtEpochMs = expiresAtMs
                )
                val credentials = oauthConfig.use { cfg ->
                    SyncWebDavCredentials(
                        baseUrl = effectiveBaseUrl,
                        username = CharArray(0),
                        passwordOrToken = accessChars,
                        oauth = cfg
                    )
                }
                WebDavOAuthTokenResult.Success(credentials = credentials, grantedScope = grantedScope)
            } finally {
                refreshChars.fill('\u0000')
                accessChars.fill('\u0000')
            }
        } finally {
            bytes.fill(0)
        }
    }

    fun isValidHttpsUrl(raw: String): Boolean {
        val parsed = raw.toHttpUrlOrNull() ?: return false
        return parsed.isHttps &&
            parsed.username.isEmpty() &&
            parsed.password.isEmpty() &&
            parsed.encodedFragment == null &&
            parsed.encodedQuery == null
    }

    fun readBoundedBytes(stream: InputStream, maxBytes: Int): ByteArray? {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        var total = 0
        while (true) {
            val read = stream.read(buf)
            if (read == -1) break
            total += read
            if (total > maxBytes) return null
            out.write(buf, 0, read)
        }
        return out.toByteArray()
    }

    fun parseJsonObjectOrNull(bytes: ByteArray): JsonObject? = try {
        jsonParser.parseToJsonElement(bytes.toString(Charsets.UTF_8)) as? JsonObject
    } catch (_: Exception) {
        null
    }

    fun JsonObject.stringOrNull(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

    fun JsonObject.stringListOrEmpty(key: String): List<String> = (this[key] as? JsonArray)
        ?.mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content }
        .orEmpty()
}
