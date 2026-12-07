package fyi.morsel.data.sync

import fyi.morsel.data.sync.WebDavOAuthResponseParser.MAX_METADATA_BYTES
import fyi.morsel.data.sync.WebDavOAuthResponseParser.buildAuthServerMetadataUrl
import fyi.morsel.data.sync.WebDavOAuthResponseParser.buildWellKnownResourceCandidates
import fyi.morsel.data.sync.WebDavOAuthResponseParser.parseAuthServerMetadata
import fyi.morsel.data.sync.WebDavOAuthResponseParser.parseJsonObjectOrNull
import fyi.morsel.data.sync.WebDavOAuthResponseParser.parseProtectedResourceMetadata
import fyi.morsel.data.sync.WebDavOAuthResponseParser.parseTokenSuccessResponse
import fyi.morsel.data.sync.WebDavOAuthResponseParser.readBoundedBytes
import fyi.morsel.data.sync.WebDavOAuthResponseParser.stringOrNull
import java.io.IOException
import java.security.cert.CertPathValidatorException
import java.time.Clock
import javax.net.ssl.SSLException
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLPeerUnverifiedException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.FormBody
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response

/**
 * WebDAV OAuth 2.0 broker client implementing davd AUTH.md §2:
 * - RFC 9728 Protected Resource Metadata discovery (`WWW-Authenticate` + `.well-known`)
 * - RFC 8414 Authorization Server Metadata validation
 * - RFC 7591 Public-client Dynamic Client Registration (`token_endpoint_auth_method = "none"`)
 * - RFC 7636 PKCE (`S256`), RFC 8707 `resource`, RFC 9207 `iss`, and `dav_url` token extension
 * - OAuth 2.1 rotating refresh tokens and RFC 7009 revocation
 */
interface WebDavOAuthClient {
    suspend fun discover(webDavUrl: String): WebDavOAuthDiscoveryResult

    suspend fun startAuthorization(
        metadata: WebDavOAuthServerMetadata,
        requestedBaseUrl: String,
        redirectUri: String,
        clientName: String
    ): WebDavOAuthAuthorizationRequest

    suspend fun exchangeCode(
        request: WebDavOAuthAuthorizationRequest,
        callback: WebDavOAuthCallbackPayload
    ): WebDavOAuthTokenResult

    suspend fun refreshTokens(credentials: SyncWebDavCredentials): WebDavOAuthTokenResult

    suspend fun revokeGrant(credentials: SyncWebDavCredentials)
}

class HttpWebDavOAuthClient(
    clientProvider: () -> OkHttpClient,
    private val clock: Clock = Clock.systemUTC(),
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) : WebDavOAuthClient {
    constructor(
        client: OkHttpClient,
        clock: Clock = Clock.systemUTC(),
        ioDispatcher: CoroutineDispatcher = Dispatchers.IO
    ) : this(
        clientProvider = { client },
        clock = clock,
        ioDispatcher = ioDispatcher
    )

    // Lazily resolved inside ioDispatcher so constructing this client on the main thread
    // never triggers OkHttp's SSLContext setup under StrictMode.
    private val client: OkHttpClient by lazy(clientProvider)

    override suspend fun discover(webDavUrl: String): WebDavOAuthDiscoveryResult = withContext(ioDispatcher) {
        val targetUrl = try {
            WebDavSyncStorage.parseAndValidateBaseUrl(webDavUrl.trim())
        } catch (_: SyncStorageException) {
            return@withContext WebDavOAuthDiscoveryResult.Failure(SyncProbeFailureReason.HTTPS_REQUIRED)
        } catch (_: IllegalArgumentException) {
            return@withContext WebDavOAuthDiscoveryResult.Failure(SyncProbeFailureReason.INVALID_URL)
        }

        try {
            val probe = probeForResourceMetadata(targetUrl)
            when (probe) {
                is ProbeStep.Failure -> return@withContext WebDavOAuthDiscoveryResult.Failure(
                    probe.reason,
                    probe.detail
                )

                is ProbeStep.Advertised -> {
                    val discovered = fetchAndValidateOAuthMetadata(probe.metadataUrl)
                    return@withContext discovered ?: WebDavOAuthDiscoveryResult.NotSupported
                }

                ProbeStep.NoChallenge -> Unit
            }

            // Fallback per RFC 9728 §3.1: check path-specific then root protected resource metadata.
            for (candidateUrl in buildWellKnownResourceCandidates(targetUrl)) {
                val discovered = fetchAndValidateOAuthMetadata(candidateUrl)
                if (discovered != null) return@withContext discovered
            }
            WebDavOAuthDiscoveryResult.NotSupported
        } catch (e: CancellationException) {
            throw e
        } catch (e: SyncStorageException) {
            WebDavOAuthDiscoveryResult.Failure(e.kind.toProbeReason(), e.message)
        } catch (e: SSLHandshakeException) {
            WebDavOAuthDiscoveryResult.Failure(SyncProbeFailureReason.CERTIFICATE_ERROR, e.message)
        } catch (e: SSLPeerUnverifiedException) {
            WebDavOAuthDiscoveryResult.Failure(SyncProbeFailureReason.CERTIFICATE_ERROR, e.message)
        } catch (e: SSLException) {
            val reason = if (e.hasCertCause()) {
                SyncProbeFailureReason.CERTIFICATE_ERROR
            } else {
                SyncProbeFailureReason.NETWORK_ERROR
            }
            WebDavOAuthDiscoveryResult.Failure(reason, e.message)
        } catch (e: IOException) {
            WebDavOAuthDiscoveryResult.Failure(SyncProbeFailureReason.NETWORK_ERROR, e.message)
        }
    }

    override suspend fun startAuthorization(
        metadata: WebDavOAuthServerMetadata,
        requestedBaseUrl: String,
        redirectUri: String,
        clientName: String
    ): WebDavOAuthAuthorizationRequest = withContext(ioDispatcher) {
        val clientId = registerDynamicClient(
            registrationEndpoint = metadata.registrationEndpoint,
            redirectUri = redirectUri,
            clientName = WebDavOAuthCrypto.formatClientName(clientName)
        )
        val verifier = WebDavOAuthCrypto.generatePkceVerifier()
        try {
            val challenge = WebDavOAuthCrypto.computePkceS256Challenge(verifier)
            val state = WebDavOAuthCrypto.generateState()
            val authBase = metadata.authorizationEndpoint.toHttpUrlOrNull()
                ?: throw WebDavOAuthException(WebDavOAuthErrorKind.SERVER_ERROR, "Invalid authorization endpoint")
            val authUrl = authBase.newBuilder()
                .addQueryParameter("response_type", "code")
                .addQueryParameter("client_id", clientId)
                .addQueryParameter("redirect_uri", redirectUri)
                .addQueryParameter("scope", metadata.requestedScope)
                .addQueryParameter("resource", metadata.resource)
                .addQueryParameter("state", state)
                .addQueryParameter("code_challenge", challenge)
                .addQueryParameter("code_challenge_method", "S256")
                .build()
                .toString()

            WebDavOAuthAuthorizationRequest(
                authorizationUrl = authUrl,
                state = state,
                redirectUri = redirectUri,
                clientId = clientId,
                metadata = metadata,
                requestedBaseUrl = requestedBaseUrl.trim(),
                codeVerifier = verifier
            )
        } finally {
            verifier.fill('\u0000')
        }
    }

    override suspend fun exchangeCode(
        request: WebDavOAuthAuthorizationRequest,
        callback: WebDavOAuthCallbackPayload
    ): WebDavOAuthTokenResult = withContext(ioDispatcher) {
        val callbackState = callback.state
        if (callbackState.isNullOrEmpty() || !WebDavOAuthCrypto.constantTimeEquals(request.state, callbackState)) {
            return@withContext WebDavOAuthTokenResult.Failure(
                WebDavOAuthErrorKind.INVALID_STATE,
                "OAuth state mismatch"
            )
        }
        val expectedIssuer = request.metadata.issuer
        if (request.metadata.authorizationResponseIssSupported) {
            if (callback.iss != expectedIssuer) {
                return@withContext WebDavOAuthTokenResult.Failure(
                    WebDavOAuthErrorKind.ISSUER_MISMATCH,
                    "OAuth issuer mismatch"
                )
            }
        } else if (callback.iss != null && callback.iss != expectedIssuer) {
            return@withContext WebDavOAuthTokenResult.Failure(
                WebDavOAuthErrorKind.ISSUER_MISMATCH,
                "OAuth issuer mismatch"
            )
        }

        if (!callback.error.isNullOrBlank()) {
            val kind = if (callback.error.equals("access_denied", ignoreCase = true)) {
                WebDavOAuthErrorKind.ACCESS_DENIED
            } else {
                WebDavOAuthErrorKind.TOKEN_EXCHANGE_FAILED
            }
            return@withContext WebDavOAuthTokenResult.Failure(kind, callback.error)
        }

        val code = callback.code
        if (code.isNullOrBlank()) {
            return@withContext WebDavOAuthTokenResult.Failure(
                WebDavOAuthErrorKind.TOKEN_EXCHANGE_FAILED,
                "Missing authorization code"
            )
        }

        val verifierChars = request.codeVerifierCopy()
        try {
            // Omit RFC 8707 `resource` on code exchange: `resource` was already bound at the
            // authorization endpoint, and in user-selected vault mode the server narrows the code
            // to the chosen vault (returned via `dav_url`), so resending the root resource fails
            // with `invalid_target`.
            val formBody = FormBody.Builder()
                .add("grant_type", "authorization_code")
                .add("code", code)
                .add("code_verifier", String(verifierChars))
                .add("redirect_uri", request.redirectUri)
                .add("client_id", request.clientId)
                .build()

            executeTokenEndpointRequest(
                tokenEndpoint = request.metadata.tokenEndpoint,
                formBody = formBody,
                clientId = request.clientId,
                issuer = request.metadata.issuer,
                revocationEndpoint = request.metadata.revocationEndpoint,
                fallbackBaseUrl = request.requestedBaseUrl,
                fallbackRefreshToken = null
            )
        } finally {
            verifierChars.fill('\u0000')
        }
    }

    override suspend fun refreshTokens(credentials: SyncWebDavCredentials): WebDavOAuthTokenResult =
        withContext(ioDispatcher) {
            val oauth = credentials.oauth
                ?: return@withContext WebDavOAuthTokenResult.Failure(
                    WebDavOAuthErrorKind.INVALID_GRANT,
                    "Not an OAuth credential"
                )
            val refreshChars = oauth.refreshTokenCopy()
            if (refreshChars.isEmpty()) {
                return@withContext WebDavOAuthTokenResult.Failure(
                    WebDavOAuthErrorKind.INVALID_GRANT,
                    "Missing refresh token"
                )
            }
            try {
                val formBody = FormBody.Builder()
                    .add("grant_type", "refresh_token")
                    .add("refresh_token", String(refreshChars))
                    .add("client_id", oauth.clientId)
                    .build()

                executeTokenEndpointRequest(
                    tokenEndpoint = oauth.tokenEndpoint,
                    formBody = formBody,
                    clientId = oauth.clientId,
                    issuer = oauth.issuer,
                    revocationEndpoint = oauth.revocationEndpoint,
                    fallbackBaseUrl = credentials.baseUrl,
                    fallbackRefreshToken = refreshChars
                )
            } finally {
                refreshChars.fill('\u0000')
            }
        }

    override suspend fun revokeGrant(credentials: SyncWebDavCredentials) {
        withContext(ioDispatcher) {
            val oauth = credentials.oauth ?: return@withContext
            val revocationEndpoint = oauth.revocationEndpoint ?: return@withContext
            val url = revocationEndpoint.toHttpUrlOrNull() ?: return@withContext
            if (!url.isHttps) return@withContext

            val refreshChars = oauth.refreshTokenCopy()
            val accessChars = credentials.passwordOrTokenCopy()
            try {
                val (tokenValue, hint) = if (refreshChars.isNotEmpty()) {
                    String(refreshChars) to "refresh_token"
                } else if (accessChars.isNotEmpty()) {
                    String(accessChars) to "access_token"
                } else {
                    return@withContext
                }
                val form = FormBody.Builder()
                    .add("token", tokenValue)
                    .add("token_type_hint", hint)
                    .add("client_id", oauth.clientId)
                    .build()
                val request = Request.Builder()
                    .url(url)
                    .post(form)
                    .build()
                try {
                    client.newCall(request).execute().close()
                } catch (_: IOException) {
                    // Best-effort revocation per RFC 7009.
                }
            } finally {
                refreshChars.fill('\u0000')
                accessChars.fill('\u0000')
            }
        }
    }

    private sealed interface ProbeStep {
        data class Advertised(val metadataUrl: HttpUrl) : ProbeStep
        data object NoChallenge : ProbeStep
        data class Failure(val reason: SyncProbeFailureReason, val detail: String? = null) : ProbeStep
    }

    private fun probeForResourceMetadata(targetUrl: HttpUrl): ProbeStep {
        executeGetOrPropfindWithSameOriginRedirect(targetUrl) { url ->
            Request.Builder()
                .url(url)
                .header("Depth", "0")
                .method("PROPFIND", WebDavXmlParser.PROPFIND_REQUEST_BODY.toRequestBody(XML_MEDIA_TYPE))
                .build()
        }.use { response ->
            if (response.code == 401) {
                val rawMetaUrl = WebDavOAuthCrypto.extractBearerResourceMetadataUrl(
                    response.headers("WWW-Authenticate")
                )
                if (rawMetaUrl != null) {
                    val parsed = rawMetaUrl.toHttpUrlOrNull()
                    if (parsed != null && WebDavOAuthCrypto.isSameOriginHttps(targetUrl, parsed)) {
                        return ProbeStep.Advertised(parsed)
                    }
                }
                return ProbeStep.NoChallenge
            }
            if (response.code in 500..599) {
                return ProbeStep.Failure(
                    SyncProbeFailureReason.SERVER_ERROR,
                    "Server error (HTTP ${response.code})"
                )
            }
            return ProbeStep.NoChallenge
        }
    }

    private fun fetchAndValidateOAuthMetadata(protectedResourceUrl: HttpUrl): WebDavOAuthDiscoveryResult.Supported? {
        val prmJson = fetchJsonObject(protectedResourceUrl) ?: return null
        val (resource, authServers) = parseProtectedResourceMetadata(protectedResourceUrl, prmJson) ?: return null
        val authServerRaw = authServers.firstOrNull() ?: return null
        val authServerUrl = authServerRaw.toHttpUrlOrNull() ?: return null
        if (!WebDavOAuthResponseParser.isValidHttpsUrl(authServerRaw)) return null

        val asMetadataUrl = buildAuthServerMetadataUrl(authServerUrl)
        val asJson = fetchJsonObject(asMetadataUrl) ?: return null
        val metadata = parseAuthServerMetadata(resource, authServerRaw, prmJson, asJson) ?: return null
        return WebDavOAuthDiscoveryResult.Supported(metadata)
    }

    private fun fetchJsonObject(url: HttpUrl): JsonObject? {
        executeGetOrPropfindWithSameOriginRedirect(url) { target ->
            Request.Builder()
                .url(target)
                .header("Accept", "application/json")
                .get()
                .build()
        }.use { response ->
            if (response.code != 200) return null
            val bytes = readBoundedBytes(response.body.byteStream(), MAX_METADATA_BYTES) ?: return null
            return parseJsonObjectOrNull(bytes)
        }
    }

    private fun registerDynamicClient(registrationEndpoint: String, redirectUri: String, clientName: String): String {
        val url = registrationEndpoint.toHttpUrlOrNull()
            ?: throw WebDavOAuthException(WebDavOAuthErrorKind.REGISTRATION_FAILED, "Invalid registration endpoint")
        if (!url.isHttps) {
            throw WebDavOAuthException(WebDavOAuthErrorKind.REGISTRATION_FAILED, "Registration endpoint must be HTTPS")
        }
        val payload = JsonObject(
            mapOf(
                "client_name" to JsonPrimitive(clientName),
                "redirect_uris" to JsonArray(listOf(JsonPrimitive(redirectUri))),
                "token_endpoint_auth_method" to JsonPrimitive("none"),
                "grant_types" to JsonArray(
                    listOf(JsonPrimitive("authorization_code"), JsonPrimitive("refresh_token"))
                ),
                "response_types" to JsonArray(listOf(JsonPrimitive("code")))
            )
        )
        val body = payload.toString().toRequestBody(JSON_MEDIA_TYPE)
        val request = Request.Builder()
            .url(url)
            .header("Accept", "application/json")
            .post(body)
            .build()

        return try {
            client.newCall(request).execute().use { response ->
                when (response.code) {
                    200, 201 -> {
                        val bytes = readBoundedBytes(response.body.byteStream(), MAX_METADATA_BYTES)
                            ?: throw WebDavOAuthException(
                                WebDavOAuthErrorKind.REGISTRATION_FAILED,
                                "Registration response too large"
                            )
                        val json = parseJsonObjectOrNull(bytes)
                            ?: throw WebDavOAuthException(
                                WebDavOAuthErrorKind.REGISTRATION_FAILED,
                                "Malformed registration JSON"
                            )
                        json.stringOrNull("client_id")?.takeIf { it.isNotBlank() }
                            ?: throw WebDavOAuthException(
                                WebDavOAuthErrorKind.REGISTRATION_FAILED,
                                "Registration response missing client_id"
                            )
                    }

                    429 -> throw WebDavOAuthException(
                        WebDavOAuthErrorKind.RATE_LIMITED,
                        "Dynamic client registration rate-limited (HTTP 429)"
                    )

                    in 500..599 -> throw WebDavOAuthException(
                        WebDavOAuthErrorKind.SERVER_ERROR,
                        "Registration server error (HTTP ${response.code})"
                    )

                    else -> throw WebDavOAuthException(
                        WebDavOAuthErrorKind.REGISTRATION_FAILED,
                        "Registration failed (HTTP ${response.code})"
                    )
                }
            }
        } catch (e: WebDavOAuthException) {
            throw e
        } catch (e: SSLHandshakeException) {
            throw WebDavOAuthException(WebDavOAuthErrorKind.CERTIFICATE_ERROR, e.message)
        } catch (e: SSLPeerUnverifiedException) {
            throw WebDavOAuthException(WebDavOAuthErrorKind.CERTIFICATE_ERROR, e.message)
        } catch (e: SSLException) {
            val kind = if (e.hasCertCause()) {
                WebDavOAuthErrorKind.CERTIFICATE_ERROR
            } else {
                WebDavOAuthErrorKind.NETWORK_ERROR
            }
            throw WebDavOAuthException(kind, e.message)
        } catch (e: IOException) {
            throw WebDavOAuthException(WebDavOAuthErrorKind.NETWORK_ERROR, e.message)
        }
    }

    private fun executeTokenEndpointRequest(
        tokenEndpoint: String,
        formBody: FormBody,
        clientId: String,
        issuer: String,
        revocationEndpoint: String?,
        fallbackBaseUrl: String,
        fallbackRefreshToken: CharArray?
    ): WebDavOAuthTokenResult {
        val url = tokenEndpoint.toHttpUrlOrNull()
            ?: return WebDavOAuthTokenResult.Failure(
                WebDavOAuthErrorKind.TOKEN_EXCHANGE_FAILED,
                "Invalid token endpoint"
            )
        if (!url.isHttps) {
            return WebDavOAuthTokenResult.Failure(
                WebDavOAuthErrorKind.TOKEN_EXCHANGE_FAILED,
                "Token endpoint must use HTTPS"
            )
        }
        val request = Request.Builder()
            .url(url)
            .header("Accept", "application/json")
            .post(formBody)
            .build()

        return try {
            client.newCall(request).execute().use { response ->
                when (response.code) {
                    200 -> parseTokenSuccessResponse(
                        bodyStream = response.body.byteStream(),
                        clientId = clientId,
                        issuer = issuer,
                        tokenEndpoint = tokenEndpoint,
                        revocationEndpoint = revocationEndpoint,
                        fallbackBaseUrl = fallbackBaseUrl,
                        fallbackRefreshToken = fallbackRefreshToken,
                        clock = clock
                    )

                    429 -> WebDavOAuthTokenResult.Failure(
                        WebDavOAuthErrorKind.RATE_LIMITED,
                        "Token endpoint rate-limited (HTTP 429)"
                    )

                    400, 401 -> {
                        val errCode = readBoundedBytes(response.body.byteStream(), MAX_METADATA_BYTES)
                            ?.let(::parseJsonObjectOrNull)
                            ?.stringOrNull("error")
                        val kind = when (errCode) {
                            "invalid_grant", "invalid_client" -> WebDavOAuthErrorKind.INVALID_GRANT
                            "slow_down" -> WebDavOAuthErrorKind.RATE_LIMITED
                            else -> WebDavOAuthErrorKind.TOKEN_EXCHANGE_FAILED
                        }
                        WebDavOAuthTokenResult.Failure(kind, errCode ?: "HTTP ${response.code}")
                    }

                    in 500..599 -> WebDavOAuthTokenResult.Failure(
                        WebDavOAuthErrorKind.SERVER_ERROR,
                        "Token endpoint error (HTTP ${response.code})"
                    )

                    else -> WebDavOAuthTokenResult.Failure(
                        WebDavOAuthErrorKind.TOKEN_EXCHANGE_FAILED,
                        "Unexpected token status (HTTP ${response.code})"
                    )
                }
            }
        } catch (e: SSLHandshakeException) {
            WebDavOAuthTokenResult.Failure(WebDavOAuthErrorKind.CERTIFICATE_ERROR, e.message)
        } catch (e: SSLPeerUnverifiedException) {
            WebDavOAuthTokenResult.Failure(WebDavOAuthErrorKind.CERTIFICATE_ERROR, e.message)
        } catch (e: SSLException) {
            val kind = if (e.hasCertCause()) {
                WebDavOAuthErrorKind.CERTIFICATE_ERROR
            } else {
                WebDavOAuthErrorKind.NETWORK_ERROR
            }
            WebDavOAuthTokenResult.Failure(kind, e.message)
        } catch (e: IOException) {
            WebDavOAuthTokenResult.Failure(WebDavOAuthErrorKind.NETWORK_ERROR, e.message)
        }
    }

    private fun executeGetOrPropfindWithSameOriginRedirect(
        initialUrl: HttpUrl,
        buildRequest: (HttpUrl) -> Request
    ): Response {
        if (!initialUrl.isHttps) {
            throw SyncStorageException(SyncStorageErrorKind.HTTPS_REQUIRED, "HTTPS is required")
        }
        val first = client.newCall(buildRequest(initialUrl)).execute()
        if (!isRedirectCode(first.code)) return first

        val location = first.header("Location")
        first.close()
        if (location.isNullOrBlank()) {
            throw SyncStorageException(SyncStorageErrorKind.REDIRECT_REJECTED, "Redirect missing Location header")
        }
        val redirected = initialUrl.resolve(location)
            ?: throw SyncStorageException(SyncStorageErrorKind.REDIRECT_REJECTED, "Malformed redirect Location")
        if (!redirected.isHttps || !redirected.host.equals(initialUrl.host, ignoreCase = true) ||
            redirected.port != initialUrl.port || redirected.username.isNotEmpty() || redirected.password.isNotEmpty()
        ) {
            throw SyncStorageException(
                SyncStorageErrorKind.REDIRECT_REJECTED,
                "Cross-origin or non-HTTPS redirect rejected"
            )
        }
        val second = client.newCall(buildRequest(redirected)).execute()
        if (isRedirectCode(second.code)) {
            second.close()
            throw SyncStorageException(
                SyncStorageErrorKind.REDIRECT_REJECTED,
                "More than one redirect is not permitted"
            )
        }
        return second
    }

    private fun isRedirectCode(code: Int): Boolean =
        code == 301 || code == 302 || code == 303 || code == 307 || code == 308

    private fun SyncStorageErrorKind.toProbeReason(): SyncProbeFailureReason = when (this) {
        SyncStorageErrorKind.HTTPS_REQUIRED -> SyncProbeFailureReason.HTTPS_REQUIRED

        SyncStorageErrorKind.AUTH_FAILED -> SyncProbeFailureReason.AUTH_FAILED

        SyncStorageErrorKind.READ_ONLY -> SyncProbeFailureReason.READ_ONLY

        SyncStorageErrorKind.REDIRECT_REJECTED -> SyncProbeFailureReason.REDIRECT_REJECTED

        SyncStorageErrorKind.RESPONSE_TOO_LARGE,
        SyncStorageErrorKind.MALFORMED_RESPONSE -> SyncProbeFailureReason.SERVER_ERROR

        SyncStorageErrorKind.TRANSIENT -> SyncProbeFailureReason.NETWORK_ERROR
    }

    private fun Throwable.hasCertCause(): Boolean {
        var cur: Throwable? = this
        while (cur != null) {
            if (cur is CertPathValidatorException || cur is SSLHandshakeException ||
                cur is SSLPeerUnverifiedException
            ) {
                return true
            }
            cur = cur.cause
        }
        return false
    }

    companion object {
        private val XML_MEDIA_TYPE = "application/xml; charset=utf-8".toMediaType()
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
    }
}

class WebDavOAuthException(val kind: WebDavOAuthErrorKind, message: String? = null) : IOException(message ?: kind.name)
