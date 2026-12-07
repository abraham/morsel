package fyi.morsel.data.sync

import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.security.SecureRandom
import java.security.cert.CertPathValidatorException
import java.time.Clock
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLException
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLPeerUnverifiedException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.ConnectionSpec
import okhttp3.CookieJar
import okhttp3.Credentials
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okio.BufferedSink
import okio.source

/**
 * WebDAV over HTTPS implementation of [SyncStorage] backed by OkHttp (specs/device-sync.md Section 6.2).
 *
 * Enforces:
 * - HTTPS-only base URLs with no embedded credentials or query/fragment components.
 * - `followRedirects(false)` and `followSslRedirects(false)`, no HTTP cache, no cookies, TLS 1.2/1.3 only.
 * - Cross-origin and scheme/port-changing redirect rejection (at most 1 same-origin HTTPS redirect followed).
 * - Lazy `MKCOL` parent collection creation (treating `201`, `301`, `405` as present) cached per instance.
 * - Hardened `PROPFIND Depth: 1` XML parsing (`<= 8 MiB`, `DOCTYPE`/`ENTITY` rejected).
 */
class WebDavSyncStorage private constructor(
    private val baseUrl: HttpUrl,
    initialAuthHeaderValue: String?,
    initialOAuthCredentials: SyncWebDavCredentials?,
    private val tokenRefresher: WebDavOAuthTokenRefresher?,
    private val clock: Clock,
    clientProvider: () -> OkHttpClient,
    private val ioDispatcher: CoroutineDispatcher
) : SyncStorage {

    // Lazily resolved inside ioDispatcher so storageFactory(...) can safely be invoked from ViewModels
    // without building an OkHttpClient (and SSLContext) on the main thread.
    private val client: OkHttpClient by lazy(clientProvider)

    private val knownCollections = ConcurrentHashMap.newKeySet<String>()
    private val oauthRefreshMutex = Mutex()

    @Volatile
    private var authHeaderValue: String? = initialAuthHeaderValue

    @Volatile
    private var currentOAuthCredentials: SyncWebDavCredentials? = initialOAuthCredentials

    @Volatile
    private var observedServerDateMs: Long? = null

    override val lastServerDateEpochMs: Long?
        get() = observedServerDateMs

    override suspend fun probe(): SyncProbeResult = withContext(ioDispatcher) {
        try {
            val optionsRequest = { url: HttpUrl ->
                newRequestBuilder(url).method("OPTIONS", null).build()
            }
            executeAuthorized(baseUrl, optionsRequest).use { response ->
                when (response.code) {
                    in 200..299 -> Unit

                    401, 403 -> return@withContext SyncProbeResult.Failure(
                        SyncProbeFailureReason.AUTH_FAILED,
                        "Authentication failed (HTTP ${response.code})"
                    )

                    404 -> return@withContext SyncProbeResult.Failure(
                        SyncProbeFailureReason.NOT_FOUND,
                        "WebDAV folder not found (HTTP 404)"
                    )

                    in 500..599 -> return@withContext SyncProbeResult.Failure(
                        SyncProbeFailureReason.SERVER_ERROR,
                        "Server error (HTTP ${response.code})"
                    )

                    else -> return@withContext SyncProbeResult.Failure(
                        SyncProbeFailureReason.SERVER_ERROR,
                        "Unexpected OPTIONS status (HTTP ${response.code})"
                    )
                }
            }

            // Verify write & delete permission with an ephemeral hidden probe file.
            val probeFileName = ".morsel-probe-${randomHex(8)}"
            val probeUrl = resolveRelative(probeFileName, trailingSlash = false)
            var createdProbe = false
            try {
                executeAuthorized(probeUrl) { url ->
                    newRequestBuilder(url).put("ok".toByteArray().toRequestBody(OCTET_STREAM)).build()
                }.use { putResp ->
                    when (putResp.code) {
                        in 200..299 -> createdProbe = true

                        401 -> return@withContext SyncProbeResult.Failure(
                            SyncProbeFailureReason.AUTH_FAILED,
                            "Authentication failed during write probe (HTTP 401)"
                        )

                        403, 405 -> return@withContext SyncProbeResult.Failure(
                            SyncProbeFailureReason.READ_ONLY,
                            "Folder is read-only (HTTP ${putResp.code})"
                        )

                        404 -> return@withContext SyncProbeResult.Failure(
                            SyncProbeFailureReason.NOT_FOUND,
                            "WebDAV folder not found (HTTP 404)"
                        )

                        in 500..599 -> return@withContext SyncProbeResult.Failure(
                            SyncProbeFailureReason.SERVER_ERROR,
                            "Server error during write probe (HTTP ${putResp.code})"
                        )

                        else -> return@withContext SyncProbeResult.Failure(
                            SyncProbeFailureReason.READ_ONLY,
                            "Folder rejected probe write (HTTP ${putResp.code})"
                        )
                    }
                }
            } finally {
                if (createdProbe) {
                    try {
                        executeAuthorized(probeUrl) { url ->
                            newRequestBuilder(url).delete().build()
                        }.close()
                    } catch (_: IOException) {
                        // Best-effort cleanup of probe file.
                    }
                }
            }

            SyncProbeResult.Success(serverDateEpochMs = observedServerDateMs)
        } catch (e: SyncStorageException) {
            SyncProbeResult.Failure(e.kind.toProbeReason(), e.message)
        } catch (e: SSLHandshakeException) {
            SyncProbeResult.Failure(SyncProbeFailureReason.CERTIFICATE_ERROR, e.message)
        } catch (e: SSLPeerUnverifiedException) {
            SyncProbeResult.Failure(SyncProbeFailureReason.CERTIFICATE_ERROR, e.message)
        } catch (e: SSLException) {
            val reason = if (e.hasCertCause()) {
                SyncProbeFailureReason.CERTIFICATE_ERROR
            } else {
                SyncProbeFailureReason.NETWORK_ERROR
            }
            SyncProbeResult.Failure(reason, e.message)
        } catch (e: IOException) {
            SyncProbeResult.Failure(SyncProbeFailureReason.NETWORK_ERROR, e.message)
        }
    }

    override suspend fun get(relativePath: String): ByteArray? = withContext(ioDispatcher) {
        val valid = SyncStoragePaths.validateObjectPath(relativePath)
        val url = resolveRelative(valid, trailingSlash = false)
        executeAuthorized(url) { target ->
            newRequestBuilder(target).get().build()
        }.use { response ->
            when (response.code) {
                in 200..299 -> response.body.bytes()

                404 -> null

                401, 403 -> throw SyncStorageException(
                    SyncStorageErrorKind.AUTH_FAILED,
                    "GET '$valid' unauthorized (HTTP ${response.code})"
                )

                else -> throw SyncStorageException(
                    SyncStorageErrorKind.TRANSIENT,
                    "GET '$valid' failed (HTTP ${response.code})"
                )
            }
        }
    }

    override suspend fun openStream(relativePath: String): InputStream? = withContext(ioDispatcher) {
        val valid = SyncStoragePaths.validateObjectPath(relativePath)
        val url = resolveRelative(valid, trailingSlash = false)
        val response = executeAuthorized(url) { target ->
            newRequestBuilder(target).get().build()
        }
        when (response.code) {
            in 200..299 -> ResponseClosingInputStream(response)

            404 -> {
                response.close()
                null
            }

            401, 403 -> {
                val code = response.code
                response.close()
                throw SyncStorageException(SyncStorageErrorKind.AUTH_FAILED, "GET '$valid' unauthorized (HTTP $code)")
            }

            else -> {
                val code = response.code
                response.close()
                throw SyncStorageException(SyncStorageErrorKind.TRANSIENT, "GET '$valid' failed (HTTP $code)")
            }
        }
    }

    override suspend fun head(relativePath: String): RemoteObjectMeta? = withContext(ioDispatcher) {
        val valid = SyncStoragePaths.validateObjectPath(relativePath)
        val url = resolveRelative(valid, trailingSlash = false)
        executeAuthorized(url) { target ->
            newRequestBuilder(target).head().build()
        }.use { response ->
            when (response.code) {
                in 200..299 -> RemoteObjectMeta(
                    name = valid.substringAfterLast('/'),
                    length = response.header("Content-Length")?.toLongOrNull() ?: 0L,
                    etag = response.header("ETag")?.trim()?.takeIf { it.isNotEmpty() },
                    lastModifiedEpochMs = WebDavXmlParser.parseHttpDateEpochMs(response.header("Last-Modified")),
                    isCollection = false
                )

                404 -> null

                401, 403 -> throw SyncStorageException(
                    SyncStorageErrorKind.AUTH_FAILED,
                    "HEAD '$valid' unauthorized (HTTP ${response.code})"
                )

                else -> throw SyncStorageException(
                    SyncStorageErrorKind.TRANSIENT,
                    "HEAD '$valid' failed (HTTP ${response.code})"
                )
            }
        }
    }

    override suspend fun put(relativePath: String, content: ByteArray, ifNoneMatch: Boolean): PutResult =
        withContext(ioDispatcher) {
            val valid = SyncStoragePaths.validateObjectPath(relativePath)
            ensureParentCollections(valid)
            val url = resolveRelative(valid, trailingSlash = false)
            executeAuthorized(url) { target ->
                newRequestBuilder(target).apply {
                    if (ifNoneMatch) header("If-None-Match", "*")
                    put(content.toRequestBody(OCTET_STREAM))
                }.build()
            }.use { response ->
                interpretPutResponse(valid, response)
            }
        }

    override suspend fun putStream(
        relativePath: String,
        contentLength: Long,
        openSource: () -> InputStream
    ): PutResult = withContext(ioDispatcher) {
        val valid = SyncStoragePaths.validateObjectPath(relativePath)
        require(contentLength >= 0L) { "contentLength must be >= 0 (got $contentLength)" }
        ensureParentCollections(valid)
        val url = resolveRelative(valid, trailingSlash = false)
        val streamingBody = object : RequestBody() {
            override fun contentType() = OCTET_STREAM

            override fun contentLength(): Long = contentLength

            override fun writeTo(sink: BufferedSink) {
                openSource().use { input ->
                    input.source().use { source ->
                        sink.writeAll(source)
                    }
                }
            }
        }
        executeAuthorized(url) { target ->
            newRequestBuilder(target).put(streamingBody).build()
        }.use { response ->
            interpretPutResponse(valid, response)
        }
    }

    override suspend fun list(relativeCollection: String): List<RemoteObjectMeta> = withContext(ioDispatcher) {
        val valid = SyncStoragePaths.validateCollectionPath(relativeCollection)
        val url = resolveRelative(valid, trailingSlash = true)
        executeAuthorized(url) { target ->
            newRequestBuilder(target)
                .header("Depth", "1")
                .method("PROPFIND", WebDavXmlParser.PROPFIND_REQUEST_BODY.toRequestBody(XML_MEDIA_TYPE))
                .build()
        }.use { response ->
            when (response.code) {
                207, 200 -> {
                    val advertisedLength = response.header("Content-Length")?.toLongOrNull()
                    val xmlBytes = WebDavXmlParser.readBoundedXmlBytes(response.body.byteStream(), advertisedLength)
                    WebDavXmlParser.parseMultiStatus(xmlBytes, response.request.url)
                }

                404 -> emptyList()

                401, 403 -> throw SyncStorageException(
                    SyncStorageErrorKind.AUTH_FAILED,
                    "PROPFIND '$valid' unauthorized (HTTP ${response.code})"
                )

                else -> throw SyncStorageException(
                    SyncStorageErrorKind.TRANSIENT,
                    "PROPFIND '$valid' failed (HTTP ${response.code})"
                )
            }
        }
    }

    override suspend fun delete(relativePath: String) {
        withContext(ioDispatcher) {
            val valid = SyncStoragePaths.validateObjectPath(relativePath)
            val url = resolveRelative(valid, trailingSlash = false)
            executeAuthorized(url) { target ->
                newRequestBuilder(target).delete().build()
            }.use { response ->
                when (response.code) {
                    in 200..299, 404 -> {
                        knownCollections.remove(valid)
                        val prefix = "$valid/"
                        knownCollections.removeIf { it.startsWith(prefix) }
                    }

                    401 -> throw SyncStorageException(
                        SyncStorageErrorKind.AUTH_FAILED,
                        "DELETE '$valid' unauthorized (HTTP 401)"
                    )

                    403, 405 -> throw SyncStorageException(
                        SyncStorageErrorKind.READ_ONLY,
                        "DELETE '$valid' forbidden (HTTP ${response.code})"
                    )

                    else -> throw SyncStorageException(
                        SyncStorageErrorKind.TRANSIENT,
                        "DELETE '$valid' failed (HTTP ${response.code})"
                    )
                }
            }
        }
    }

    private suspend fun ensureParentCollections(relativePath: String) {
        var slash = relativePath.indexOf('/')
        while (slash != -1) {
            val collection = relativePath.substring(0, slash)
            if (collection !in knownCollections) {
                createCollectionIfMissing(collection)
            }
            slash = relativePath.indexOf('/', startIndex = slash + 1)
        }
    }

    private suspend fun createCollectionIfMissing(collection: String) {
        val url = resolveRelative(collection, trailingSlash = true)
        executeAuthorizedDirect(url) { target ->
            newRequestBuilder(target).method("MKCOL", ByteArray(0).toRequestBody(null)).build()
        }.use { response ->
            recordServerDate(response)
            when (response.code) {
                // Section 6.2: treat 201, 301, and 405 (plus 200/204) as collection already present.
                200, 201, 204, 301, 405 -> knownCollections += collection

                401 -> throw SyncStorageException(
                    SyncStorageErrorKind.AUTH_FAILED,
                    "MKCOL '$collection' unauthorized (HTTP 401)"
                )

                403 -> throw SyncStorageException(
                    SyncStorageErrorKind.READ_ONLY,
                    "MKCOL '$collection' forbidden (HTTP 403)"
                )

                else -> throw SyncStorageException(
                    SyncStorageErrorKind.TRANSIENT,
                    "MKCOL '$collection' failed (HTTP ${response.code})"
                )
            }
        }
    }

    private fun interpretPutResponse(validPath: String, response: Response): PutResult = when (response.code) {
        in 200..299 -> PutResult.Success(etag = response.header("ETag")?.trim()?.takeIf { it.isNotEmpty() })

        412 -> PutResult.PreconditionFailed

        401 -> throw SyncStorageException(
            SyncStorageErrorKind.AUTH_FAILED,
            "PUT '$validPath' unauthorized (HTTP 401)"
        )

        403, 405 -> throw SyncStorageException(
            SyncStorageErrorKind.READ_ONLY,
            "PUT '$validPath' forbidden (HTTP ${response.code})"
        )

        else -> throw SyncStorageException(
            SyncStorageErrorKind.TRANSIENT,
            "PUT '$validPath' failed (HTTP ${response.code})"
        )
    }

    private suspend fun executeAuthorizedDirect(url: HttpUrl, buildRequest: (HttpUrl) -> Request): Response {
        maybeProactivelyRefreshOAuthToken()
        val attemptedHeader = authHeaderValue
        val firstResponse = client.newCall(buildRequest(url)).execute()
        if (firstResponse.code != 401 || currentOAuthCredentials == null || tokenRefresher == null) {
            return firstResponse
        }
        firstResponse.close()
        val failedToken = attemptedHeader?.removePrefix("Bearer ").orEmpty()
        refreshOAuthTokenOrThrow(failedToken)
        return client.newCall(buildRequest(url)).execute()
    }

    private suspend fun executeAuthorized(initialUrl: HttpUrl, buildRequest: (HttpUrl) -> Request): Response {
        maybeProactivelyRefreshOAuthToken()
        val attemptedHeader = authHeaderValue
        val firstResponse = executeWithRedirectCheck(initialUrl, buildRequest)
        if (firstResponse.code != 401 || currentOAuthCredentials == null || tokenRefresher == null) {
            return firstResponse
        }
        firstResponse.close()
        val failedToken = attemptedHeader?.removePrefix("Bearer ").orEmpty()
        refreshOAuthTokenOrThrow(failedToken)
        return executeWithRedirectCheck(initialUrl, buildRequest)
    }

    private suspend fun maybeProactivelyRefreshOAuthToken() {
        val oauth = currentOAuthCredentials?.oauth ?: return
        if (tokenRefresher == null || !oauth.hasRefreshToken) return
        val expiresAt = oauth.accessTokenExpiresAtEpochMs ?: return
        if (clock.millis() < expiresAt - KeyManagerOAuthTokenRefresher.PROACTIVE_REFRESH_MARGIN_MS) return
        val currentToken = authHeaderValue?.removePrefix("Bearer ").orEmpty()
        refreshOAuthTokenOrThrow(currentToken)
    }

    private suspend fun refreshOAuthTokenOrThrow(failedAccessToken: String) {
        val refresher = tokenRefresher ?: return
        oauthRefreshMutex.withLock {
            val activeCreds = currentOAuthCredentials ?: return
            val latestToken = authHeaderValue?.removePrefix("Bearer ").orEmpty()
            val latestExpiresAt = activeCreds.oauth?.accessTokenExpiresAtEpochMs
            val alreadyRefreshed = latestToken.isNotBlank() &&
                latestToken != failedAccessToken &&
                (
                    latestExpiresAt == null ||
                        clock.millis() < latestExpiresAt - KeyManagerOAuthTokenRefresher.PROACTIVE_REFRESH_MARGIN_MS
                    )
            if (alreadyRefreshed) return

            when (val refreshed = refresher.refresh(activeCreds, failedAccessToken)) {
                is WebDavOAuthTokenResult.Success -> {
                    val newCreds = refreshed.credentials
                    val newAccessChars = newCreds.passwordOrTokenCopy()
                    try {
                        authHeaderValue = "Bearer ${String(newAccessChars)}"
                    } finally {
                        newAccessChars.fill('\u0000')
                    }
                    val previous = currentOAuthCredentials
                    currentOAuthCredentials = newCreds
                    previous?.close()
                }

                is WebDavOAuthTokenResult.Failure -> {
                    val errorKind = when (refreshed.kind) {
                        WebDavOAuthErrorKind.NETWORK_ERROR,
                        WebDavOAuthErrorKind.SERVER_ERROR,
                        WebDavOAuthErrorKind.RATE_LIMITED -> SyncStorageErrorKind.TRANSIENT

                        else -> SyncStorageErrorKind.AUTH_FAILED
                    }
                    throw SyncStorageException(errorKind, refreshed.detail ?: "OAuth token refresh failed")
                }
            }
        }
    }

    private fun executeWithRedirectCheck(initialUrl: HttpUrl, buildRequest: (HttpUrl) -> Request): Response {
        if (!initialUrl.isHttps) {
            throw SyncStorageException(SyncStorageErrorKind.HTTPS_REQUIRED, "HTTPS is required")
        }
        val firstResponse = client.newCall(buildRequest(initialUrl)).execute()
        recordServerDate(firstResponse)
        if (!isRedirectCode(firstResponse.code)) {
            return firstResponse
        }

        val location = firstResponse.header("Location")
        firstResponse.close()
        if (location.isNullOrBlank()) {
            throw SyncStorageException(SyncStorageErrorKind.REDIRECT_REJECTED, "Redirect missing Location header")
        }
        val redirectedUrl = initialUrl.resolve(location)
            ?: throw SyncStorageException(SyncStorageErrorKind.REDIRECT_REJECTED, "Malformed redirect Location")
        if (!isSafeSameOriginHttpsRedirect(initialUrl, redirectedUrl)) {
            throw SyncStorageException(
                SyncStorageErrorKind.REDIRECT_REJECTED,
                "Cross-origin or non-HTTPS redirect rejected"
            )
        }

        val secondResponse = client.newCall(buildRequest(redirectedUrl)).execute()
        recordServerDate(secondResponse)
        if (isRedirectCode(secondResponse.code)) {
            secondResponse.close()
            throw SyncStorageException(
                SyncStorageErrorKind.REDIRECT_REJECTED,
                "More than one redirect is not permitted"
            )
        }
        return secondResponse
    }

    private fun isRedirectCode(code: Int): Boolean =
        code == 301 || code == 302 || code == 303 || code == 307 || code == 308

    private fun isSafeSameOriginHttpsRedirect(origin: HttpUrl, target: HttpUrl): Boolean = target.isHttps &&
        target.host.equals(origin.host, ignoreCase = true) &&
        target.port == origin.port &&
        target.username.isEmpty() &&
        target.password.isEmpty()

    private fun recordServerDate(response: Response) {
        WebDavXmlParser.parseHttpDateEpochMs(response.header("Date"))?.let { observedServerDateMs = it }
    }

    private fun newRequestBuilder(url: HttpUrl): Request.Builder = Request.Builder().url(url).apply {
        val header = authHeaderValue
        if (header != null) {
            header("Authorization", header)
        }
    }

    private fun resolveRelative(relativePath: String, trailingSlash: Boolean): HttpUrl {
        val builder = baseUrl.newBuilder()
        if (relativePath.isNotEmpty()) {
            for (segment in relativePath.split('/')) {
                builder.addPathSegment(segment)
            }
        }
        if (trailingSlash) {
            // Ensure trailing slash without duplicating if baseUrl already ended with '/'.
            val current = builder.build()
            if (!current.encodedPath.endsWith("/")) {
                builder.addPathSegment("")
            }
        }
        return builder.build()
    }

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

    private class ResponseClosingInputStream(private val response: Response) :
        FilterInputStream(response.body.byteStream()) {
        override fun close() {
            try {
                super.close()
            } finally {
                response.close()
            }
        }
    }

    companion object {
        private const val CONNECT_TIMEOUT_SECONDS = 15L
        private const val READ_TIMEOUT_SECONDS = 60L
        private const val WRITE_TIMEOUT_SECONDS = 60L
        private val OCTET_STREAM = "application/octet-stream".toMediaType()
        private val XML_MEDIA_TYPE = "application/xml; charset=utf-8".toMediaType()
        private val secureRandom = SecureRandom()

        fun createDefaultHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .followRedirects(false)
            .followSslRedirects(false)
            .cache(null)
            .cookieJar(CookieJar.NO_COOKIES)
            .connectionSpecs(listOf(ConnectionSpec.MODERN_TLS))
            .connectTimeout(CONNECT_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .readTimeout(READ_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .writeTimeout(WRITE_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .build()

        fun create(
            credentials: SyncWebDavCredentials,
            client: OkHttpClient,
            ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
            tokenRefresher: WebDavOAuthTokenRefresher? = null,
            clock: Clock = Clock.systemUTC()
        ): WebDavSyncStorage = create(
            credentials = credentials,
            clientProvider = { client },
            ioDispatcher = ioDispatcher,
            tokenRefresher = tokenRefresher,
            clock = clock
        )

        fun create(
            credentials: SyncWebDavCredentials,
            clientProvider: () -> OkHttpClient = ::createDefaultHttpClient,
            ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
            tokenRefresher: WebDavOAuthTokenRefresher? = null,
            clock: Clock = Clock.systemUTC()
        ): WebDavSyncStorage {
            val normalizedBase = parseAndValidateBaseUrl(credentials.baseUrl)
            val userChars = credentials.usernameCopy()
            val passChars = credentials.passwordOrTokenCopy()
            val authHeader = try {
                val userStr = String(userChars)
                val passStr = String(passChars)
                when {
                    credentials.isOAuth && passStr.isNotBlank() -> "Bearer $passStr"
                    userStr.isNotBlank() -> Credentials.basic(userStr, passStr, Charsets.UTF_8)
                    passStr.isNotBlank() -> "Bearer $passStr"
                    else -> null
                }
            } finally {
                userChars.fill('\u0000')
                passChars.fill('\u0000')
            }
            val oauthCopy = if (credentials.isOAuth) credentials.copy() else null
            return WebDavSyncStorage(
                baseUrl = normalizedBase,
                initialAuthHeaderValue = authHeader,
                initialOAuthCredentials = oauthCopy,
                tokenRefresher = tokenRefresher,
                clock = clock,
                clientProvider = clientProvider,
                ioDispatcher = ioDispatcher
            )
        }

        fun parseAndValidateBaseUrl(rawBaseUrl: String): HttpUrl {
            SyncWebDavCredentials.validateBaseUrl(rawBaseUrl)
            val parsed = try {
                rawBaseUrl.toHttpUrl()
            } catch (e: IllegalArgumentException) {
                throw SyncStorageException(SyncStorageErrorKind.HTTPS_REQUIRED, "Invalid WebDAV base URL", e)
            }
            if (!parsed.isHttps) {
                throw SyncStorageException(SyncStorageErrorKind.HTTPS_REQUIRED, "HTTPS is required")
            }
            if (parsed.username.isNotEmpty() || parsed.password.isNotEmpty()) {
                throw IllegalArgumentException("WebDAV base URL must not contain embedded credentials")
            }
            return if (parsed.encodedPath.endsWith("/")) {
                parsed
            } else {
                parsed.newBuilder().addPathSegment("").build()
            }
        }

        private fun randomHex(byteCount: Int): String {
            val bytes = ByteArray(byteCount)
            secureRandom.nextBytes(bytes)
            return SyncCrypto.encodeHex(bytes)
        }
    }
}
