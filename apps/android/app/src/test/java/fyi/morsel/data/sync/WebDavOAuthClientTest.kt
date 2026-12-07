package fyi.morsel.data.sync

import fyi.morsel.data.crypto.InMemoryKeyEncryptionKeys
import fyi.morsel.data.crypto.WrappedKeyFile
import java.io.File
import java.net.InetAddress
import java.net.URLDecoder
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.runTest
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Verifies the full WebDAV OAuth 2.0 broker flow documented in abraham/davd docs/AUTH.md:
 * - RFC 9728 Protected Resource Metadata discovery (`WWW-Authenticate` + `.well-known` root fallback)
 * - RFC 8414 Authorization Server Metadata validation
 * - RFC 7591 Dynamic Client Registration (`token_endpoint_auth_method = "none"`)
 * - RFC 7636 PKCE (`S256`), RFC 8707 `resource`, RFC 9207 `iss`, and `dav_url` resolution
 * - OAuth 2.1 rotating refresh tokens with serialized `SyncKeyManager` persistence and auto-retry in `WebDavSyncStorage`
 * - RFC 7009 token revocation and `SyncKeyManager` format v2 round-trip + zeroing
 */
class WebDavOAuthClientTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun wwwAuthenticateParser_handlesMultiHeaderCommaMergedAndExtraParams() {
        val multiHeaders = listOf(
            """Basic realm="davd", charset="UTF-8"""",
            """Bearer resource_metadata="https://dav.example.com/.well-known/oauth-protected-resource/dav/home/Notes""""
        )
        assertEquals(
            "https://dav.example.com/.well-known/oauth-protected-resource/dav/home/Notes",
            WebDavOAuthCrypto.extractBearerResourceMetadataUrl(multiHeaders)
        )

        val mergedHeader = listOf(
            """Basic realm="davd", charset="UTF-8", Bearer realm="davd", """ +
                """resource_metadata="https://dav.example.com/.well-known/oauth-protected-resource", """ +
                """error="invalid_token""""
        )
        assertEquals(
            "https://dav.example.com/.well-known/oauth-protected-resource",
            WebDavOAuthCrypto.extractBearerResourceMetadataUrl(mergedHeader)
        )

        assertNull(
            WebDavOAuthCrypto.extractBearerResourceMetadataUrl(listOf("""Basic realm="Nextcloud""""))
        )
    }

    @Test
    fun resolveEffectiveWebDavBaseUrl_adoptsDavUrlOrPreservesSubfolderAndRejectsCrossOrigin() {
        // Root URL -> adopts vault dav_url chosen in consent UI.
        assertEquals(
            "https://dav.example.com/dav/home/Morsel/",
            WebDavOAuthCrypto.resolveEffectiveWebDavBaseUrl(
                requestedBaseUrl = "https://dav.example.com",
                davUrl = "https://dav.example.com/dav/home/Morsel/"
            )
        )
        // Exact vault URL without trailing slash -> adopts canonical trailing-slash dav_url.
        assertEquals(
            "https://dav.example.com/dav/home/Morsel/",
            WebDavOAuthCrypto.resolveEffectiveWebDavBaseUrl(
                requestedBaseUrl = "https://dav.example.com/dav/home/Morsel",
                davUrl = "https://dav.example.com/dav/home/Morsel/"
            )
        )
        // Subfolder inside the granted vault -> preserves subfolder.
        assertEquals(
            "https://dav.example.com/dav/home/Morsel/food-log/",
            WebDavOAuthCrypto.resolveEffectiveWebDavBaseUrl(
                requestedBaseUrl = "https://dav.example.com/dav/home/Morsel/food-log/",
                davUrl = "https://dav.example.com/dav/home/Morsel/"
            )
        )
        // Cross-origin dav_url MUST be ignored!
        assertEquals(
            "https://dav.example.com/dav/home/Morsel/",
            WebDavOAuthCrypto.resolveEffectiveWebDavBaseUrl(
                requestedBaseUrl = "https://dav.example.com/dav/home/Morsel/",
                davUrl = "https://evil.example.net/dav/home/Morsel/"
            )
        )
    }

    @Test
    fun perVaultDiscoveryRegisterAuthorizeExchangeAndRevoke_endToEnd() = runTest {
        withHttpsServer { server, httpClient, origin ->
            val fixedClock = Clock.fixed(Instant.ofEpochMilli(1_750_000_000_000L), ZoneOffset.UTC)
            var capturedRegisterBody: String? = null
            var capturedTokenBody: String? = null
            var capturedRevokeBody: String? = null

            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    val path = request.url.encodedPath
                    return when {
                        request.method == "PROPFIND" && path == "/dav/home/Notes/" -> {
                            MockResponse.Builder()
                                .code(401)
                                .addHeader("WWW-Authenticate", """Basic realm="davd", charset="UTF-8"""")
                                .addHeader(
                                    "WWW-Authenticate",
                                    """Bearer resource_metadata="$origin/.well-known/oauth-protected-resource/dav/home/Notes""""
                                )
                                .build()
                        }

                        request.method == "GET" && path == "/.well-known/oauth-protected-resource/dav/home/Notes" -> {
                            jsonResponse(
                                200,
                                """{
                                    "resource": "$origin/dav/home/Notes",
                                    "authorization_servers": ["$origin"],
                                    "scopes_supported": ["dav:read", "dav:write", "offline_access"],
                                    "bearer_methods_supported": ["header"]
                                }"""
                            )
                        }

                        request.method == "GET" && path == "/.well-known/oauth-authorization-server" -> {
                            jsonResponse(200, authServerMetadataJson(origin))
                        }

                        request.method == "POST" && path == "/_/oauth/register" -> {
                            capturedRegisterBody = request.body?.utf8()
                            jsonResponse(201, """{"client_id": "davd_client_123"}""")
                        }

                        request.method == "POST" && path == "/_/oauth/token" -> {
                            capturedTokenBody = request.body?.utf8()
                            jsonResponse(
                                200,
                                """{
                                    "access_token": "davd_oa_key1_secret1",
                                    "token_type": "Bearer",
                                    "expires_in": 3600,
                                    "refresh_token": "davd_or_ref1_secret1",
                                    "scope": "dav:write offline_access",
                                    "dav_url": "$origin/dav/home/Notes/"
                                }"""
                            )
                        }

                        request.method == "POST" && path == "/_/oauth/revoke" -> {
                            capturedRevokeBody = request.body?.utf8()
                            MockResponse.Builder().code(200).build()
                        }

                        else -> MockResponse.Builder().code(404).build()
                    }
                }
            }

            val oauthClient = HttpWebDavOAuthClient(client = httpClient, clock = fixedClock)
            val discovered = oauthClient.discover("$origin/dav/home/Notes/")
            assertTrue("Expected Supported, got $discovered", discovered is WebDavOAuthDiscoveryResult.Supported)
            val metadata = (discovered as WebDavOAuthDiscoveryResult.Supported).metadata
            assertEquals("$origin/dav/home/Notes", metadata.resource)
            assertEquals("dav:write offline_access", metadata.requestedScope)
            assertTrue(metadata.authorizationResponseIssSupported)

            val redirectUri = "fyi.morsel://oauth/callback"
            val authReq = oauthClient.startAuthorization(
                metadata = metadata,
                requestedBaseUrl = "$origin/dav/home/Notes",
                redirectUri = redirectUri,
                clientName = "Pixel 9"
            )
            assertNotNull(capturedRegisterBody)
            assertTrue(capturedRegisterBody!!.contains(""""client_name":"Morsel (Pixel 9)""""))
            assertTrue(capturedRegisterBody!!.contains(""""token_endpoint_auth_method":"none""""))
            assertTrue(capturedRegisterBody!!.contains(redirectUri))

            val parsedAuthUrl = authReq.authorizationUrl.toHttpUrl()
            assertEquals("code", parsedAuthUrl.queryParameter("response_type"))
            assertEquals("davd_client_123", parsedAuthUrl.queryParameter("client_id"))
            assertEquals(redirectUri, parsedAuthUrl.queryParameter("redirect_uri"))
            assertEquals("dav:write offline_access", parsedAuthUrl.queryParameter("scope"))
            assertEquals("$origin/dav/home/Notes", parsedAuthUrl.queryParameter("resource"))
            assertEquals("S256", parsedAuthUrl.queryParameter("code_challenge_method"))
            val challenge = parsedAuthUrl.queryParameter("code_challenge")!!
            assertEquals("S256 challenge must be exactly 43 base64url chars", 43, challenge.length)
            assertEquals(
                challenge,
                WebDavOAuthCrypto.computePkceS256Challenge(authReq.codeVerifierCopy())
            )

            // Reject mismatched state and missing/mismatched iss (RFC 9207).
            val badState = oauthClient.exchangeCode(
                authReq,
                WebDavOAuthCallbackPayload(
                    code = "abc",
                    state = "wrong",
                    iss = origin,
                    error = null,
                    errorDescription = null
                )
            )
            assertEquals(WebDavOAuthErrorKind.INVALID_STATE, (badState as WebDavOAuthTokenResult.Failure).kind)

            val missingIss = oauthClient.exchangeCode(
                authReq,
                WebDavOAuthCallbackPayload(
                    code = "abc",
                    state = authReq.state,
                    iss = null,
                    error = null,
                    errorDescription = null
                )
            )
            assertEquals(WebDavOAuthErrorKind.ISSUER_MISMATCH, (missingIss as WebDavOAuthTokenResult.Failure).kind)

            val denied = oauthClient.exchangeCode(
                authReq,
                WebDavOAuthCallbackPayload(
                    code = null,
                    state = authReq.state,
                    iss = origin,
                    error = "access_denied",
                    errorDescription = null
                )
            )
            assertEquals(WebDavOAuthErrorKind.ACCESS_DENIED, (denied as WebDavOAuthTokenResult.Failure).kind)

            // Valid code exchange!
            val tokenResult = authReq.use { req ->
                oauthClient.exchangeCode(
                    req,
                    WebDavOAuthCallbackPayload(
                        code = "auth_code_xyz",
                        state = req.state,
                        iss = origin,
                        error = null,
                        errorDescription = null
                    )
                )
            }
            assertTrue("Expected Success, got $tokenResult", tokenResult is WebDavOAuthTokenResult.Success)
            val success = tokenResult as WebDavOAuthTokenResult.Success
            assertEquals("dav:write offline_access", success.grantedScope)
            val formParams = parseForm(capturedTokenBody!!)
            assertEquals("authorization_code", formParams["grant_type"])
            assertEquals("auth_code_xyz", formParams["code"])
            assertEquals("davd_client_123", formParams["client_id"])
            assertEquals(redirectUri, formParams["redirect_uri"])
            assertNull(formParams["resource"])
            assertTrue(formParams["code_verifier"]!!.length == 43)

            success.credentials.use { creds ->
                assertEquals("$origin/dav/home/Notes/", creds.baseUrl)
                assertTrue(creds.isOAuth)
                val oauth = creds.oauth!!
                assertEquals("davd_oa_key1_secret1", String(creds.passwordOrTokenCopy()))
                assertEquals("davd_or_ref1_secret1", String(oauth.refreshTokenCopy()))
                assertEquals(1_750_003_600_000L, oauth.accessTokenExpiresAtEpochMs)

                // RFC 7009 revocation sends refresh_token + client_id.
                oauthClient.revokeGrant(creds)
                val revokeParams = parseForm(capturedRevokeBody!!)
                assertEquals("davd_or_ref1_secret1", revokeParams["token"])
                assertEquals("refresh_token", revokeParams["token_type_hint"])
                assertEquals("davd_client_123", revokeParams["client_id"])
            }
        }
    }

    @Test
    fun rootDiscoveryFallbackAndBasicOnlyFallbackAndResourceMismatchRejection() = runTest {
        withHttpsServer { server, httpClient, origin ->
            // 1. Root URL on davd: PROPFIND / returns 302 -> /_/account, fallback hits root well-known!
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse = when (request.url.encodedPath) {
                    "/" -> MockResponse.Builder().code(302).addHeader("Location", "/_/account").build()

                    "/_/account" -> MockResponse.Builder().code(200).body("<html>sign in</html>").build()

                    "/.well-known/oauth-protected-resource" -> jsonResponse(
                        200,
                        """{"resource":"$origin","authorization_servers":["$origin"],"bearer_methods_supported":["header"]}"""
                    )

                    "/.well-known/oauth-authorization-server" -> jsonResponse(200, authServerMetadataJson(origin))

                    else -> MockResponse.Builder().code(404).build()
                }
            }
            val oauthClient = HttpWebDavOAuthClient(client = httpClient)
            val rootResult = oauthClient.discover(origin)
            assertTrue(rootResult is WebDavOAuthDiscoveryResult.Supported)
            assertEquals(origin, (rootResult as WebDavOAuthDiscoveryResult.Supported).metadata.resource)

            // 2. Basic-only WebDAV server -> NotSupported.
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse = when (request.method) {
                    "PROPFIND" -> MockResponse.Builder()
                        .code(401)
                        .addHeader("WWW-Authenticate", """Basic realm="Nextcloud"""")
                        .build()

                    else -> MockResponse.Builder().code(404).build()
                }
            }
            assertEquals(WebDavOAuthDiscoveryResult.NotSupported, oauthClient.discover("$origin/dav/morsel/"))

            // 3. RFC 9728 §3.3 resource mismatch -> rejected (NotSupported).
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse = when (request.url.encodedPath) {
                    "/dav/home/Notes/" -> MockResponse.Builder()
                        .code(401)
                        .addHeader(
                            "WWW-Authenticate",
                            """Bearer resource_metadata="$origin/.well-known/oauth-protected-resource/dav/home/Notes""""
                        )
                        .build()

                    "/.well-known/oauth-protected-resource/dav/home/Notes" -> jsonResponse(
                        200,
                        """{"resource":"$origin/dav/home/DifferentVault","authorization_servers":["$origin"]}"""
                    )

                    else -> MockResponse.Builder().code(404).build()
                }
            }
            assertEquals(WebDavOAuthDiscoveryResult.NotSupported, oauthClient.discover("$origin/dav/home/Notes/"))
        }
    }

    @Test
    fun rootUrlUserSelectedVaultExchange_omitsRootResourceAndAdoptsGrantedDavUrl() = runTest {
        withHttpsServer { server, httpClient, origin ->
            val chosenVaultResource = "$origin/dav/home/Morsel"
            var capturedTokenBody: String? = null

            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse = when (request.url.encodedPath) {
                    "/" -> MockResponse.Builder().code(302).addHeader("Location", "/_/account").build()

                    "/_/account" -> MockResponse.Builder().code(200).body("<html>sign in</html>").build()

                    "/.well-known/oauth-protected-resource" -> jsonResponse(
                        200,
                        """{"resource":"$origin","authorization_servers":["$origin"],"bearer_methods_supported":["header"]}"""
                    )

                    "/.well-known/oauth-authorization-server" -> jsonResponse(200, authServerMetadataJson(origin))

                    "/_/oauth/register" -> jsonResponse(201, """{"client_id": "davd_client_root"}""")

                    "/_/oauth/token" -> {
                        val body = request.body?.utf8().orEmpty()
                        capturedTokenBody = body
                        val params = parseForm(body)
                        // Mirrors davd validateCodeExchange: if `resource` is sent, it must match the chosen vault.
                        if ("resource" in params && params["resource"] != chosenVaultResource) {
                            jsonResponse(
                                400,
                                """{"error":"invalid_target","error_description":"resource does not match the authorization"}"""
                            )
                        } else {
                            jsonResponse(
                                200,
                                """{
                                    "access_token": "davd_oa_root_1",
                                    "token_type": "Bearer",
                                    "expires_in": 3600,
                                    "refresh_token": "davd_or_root_1",
                                    "scope": "dav:write offline_access",
                                    "dav_url": "$chosenVaultResource/"
                                }"""
                            )
                        }
                    }

                    else -> MockResponse.Builder().code(404).build()
                }
            }

            val oauthClient = HttpWebDavOAuthClient(client = httpClient)
            val metadata = (oauthClient.discover(origin) as WebDavOAuthDiscoveryResult.Supported).metadata
            assertEquals(origin, metadata.resource)

            val authReq = oauthClient.startAuthorization(
                metadata = metadata,
                requestedBaseUrl = origin,
                redirectUri = "fyi.morsel://oauth/callback",
                clientName = "Pixel"
            )
            assertEquals(origin, authReq.authorizationUrl.toHttpUrl().queryParameter("resource"))

            val tokenResult = authReq.use { req ->
                oauthClient.exchangeCode(
                    req,
                    WebDavOAuthCallbackPayload(
                        code = "auth_code_root",
                        state = req.state,
                        iss = origin,
                        error = null,
                        errorDescription = null
                    )
                )
            }
            assertTrue("Expected Success, got $tokenResult", tokenResult is WebDavOAuthTokenResult.Success)
            val formParams = parseForm(capturedTokenBody!!)
            assertNull(formParams["resource"])
            (tokenResult as WebDavOAuthTokenResult.Success).credentials.use { creds ->
                assertEquals("$chosenVaultResource/", creds.baseUrl)
            }
        }
    }

    @Test
    fun syncKeyManagerV2OAuthRoundTripAndWebDavStorageAutoRefreshWithRotation() = runTest {
        withHttpsServer { server, httpClient, origin ->
            val nowMs = 1_750_000_000_000L
            val clock = Clock.fixed(Instant.ofEpochMilli(nowMs), ZoneOffset.UTC)
            val refreshCalls = AtomicInteger(0)

            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    val path = request.url.encodedPath
                    if (request.method == "POST" && path == "/_/oauth/token") {
                        val params = parseForm(request.body?.utf8().orEmpty())
                        assertEquals("refresh_token", params["grant_type"])
                        assertEquals("davd_or_old_refresh", params["refresh_token"])
                        assertEquals("client_1", params["client_id"])
                        val callNum = refreshCalls.incrementAndGet()
                        return jsonResponse(
                            200,
                            """{
                                "access_token": "davd_oa_fresh_$callNum",
                                "token_type": "Bearer",
                                "expires_in": 3600,
                                "refresh_token": "davd_or_rotated_$callNum"
                            }"""
                        )
                    }
                    if (request.method == "GET" && path == "/dav/home/Morsel/morsel-vault.json") {
                        val auth = request.headers["Authorization"]
                        return if (auth == "Bearer davd_oa_fresh_1") {
                            MockResponse.Builder().code(200).body("""{"ok":true}""").build()
                        } else {
                            MockResponse.Builder()
                                .code(401)
                                .addHeader("WWW-Authenticate", """Bearer error="invalid_token"""")
                                .build()
                        }
                    }
                    return MockResponse.Builder().code(404).build()
                }
            }

            val keyManager = SyncKeyManager(
                WrappedKeyFile(
                    file = lazyOf(File(tempFolder.root, "morsel_sync.key")),
                    domain = SyncKeyManager.KEY_DOMAIN,
                    keks = InMemoryKeyEncryptionKeys()
                )
            )
            val vaultId = "550e8400-e29b-41d4-a716-446655440000"
            val deviceId = "660e8400-e29b-41d4-a716-446655440000"
            val vaultKey = ByteArray(32) { (it + 7).toByte() }
            val initialOAuth = SyncWebDavOAuthConfig.fromStrings(
                clientId = "client_1",
                issuer = origin,
                tokenEndpoint = "$origin/_/oauth/token",
                revocationEndpoint = "$origin/_/oauth/revoke",
                refreshToken = "davd_or_old_refresh",
                accessTokenExpiresAtEpochMs = nowMs + 600_000L
            )
            val initialCreds = initialOAuth.use { cfg ->
                SyncWebDavCredentials(
                    baseUrl = "$origin/dav/home/Morsel/",
                    username = CharArray(0),
                    passwordOrToken = "davd_oa_stale_token".toCharArray(),
                    oauth = cfg
                )
            }
            initialCreds.use { creds ->
                SyncSecretBundle(vaultId, vaultKey, deviceId, creds).use { bundle ->
                    keyManager.write(bundle)
                }
            }

            // Verify v2 round-trip and QR pairing omits OAuth tokens even if includePassword = true.
            keyManager.read()!!.use { loaded ->
                assertTrue(loaded.webDav.isOAuth)
                val loadedOAuth = loaded.webDav.oauth!!
                assertEquals("client_1", loadedOAuth.clientId)
                assertEquals("davd_or_old_refresh", String(loadedOAuth.refreshTokenCopy()))
                assertEquals("davd_oa_stale_token", String(loaded.webDav.passwordOrTokenCopy()))
                SyncPairingPayload.fromSecretBundle(loaded, includePassword = true).use { qrPayload ->
                    assertFalse("OAuth tokens must never be exported in QR code", qrPayload.hasPasswordOrToken)
                    assertEquals("", qrPayload.username)
                }
                assertArrayEquals(vaultKey, loaded.vaultKeyCopy())
            }

            // Two concurrent WebDavSyncStorage calls hitting 401 serialize through KeyManagerOAuthTokenRefresher
            // so the rotating refresh token is only submitted ONCE and persisted in morsel_sync.key!
            val oauthClient = HttpWebDavOAuthClient(client = httpClient, clock = clock)
            val refresher = KeyManagerOAuthTokenRefresher(keyManager, oauthClient, clock)
            val creds1 = keyManager.withBundle { it.webDav.copy() }!!
            val creds2 = keyManager.withBundle { it.webDav.copy() }!!
            val storage1 = WebDavSyncStorage.create(creds1, httpClient, tokenRefresher = refresher, clock = clock)
            val storage2 = WebDavSyncStorage.create(creds2, httpClient, tokenRefresher = refresher, clock = clock)
            creds1.close()
            creds2.close()

            val results = listOf(
                async { storage1.get("morsel-vault.json") },
                async { storage2.get("morsel-vault.json") }
            ).awaitAll()

            assertEquals("""{"ok":true}""", results[0]!!.toString(Charsets.UTF_8))
            assertEquals("""{"ok":true}""", results[1]!!.toString(Charsets.UTF_8))
            assertEquals("Rotating refresh token must only be exchanged once", 1, refreshCalls.get())

            // Verify rotated tokens were persisted in morsel_sync.key!
            keyManager.read()!!.use { updated ->
                val updatedOAuth = updated.webDav.oauth!!
                assertEquals("davd_oa_fresh_1", String(updated.webDav.passwordOrTokenCopy()))
                assertEquals("davd_or_rotated_1", String(updatedOAuth.refreshTokenCopy()))
                assertEquals(nowMs + 3_600_000L, updatedOAuth.accessTokenExpiresAtEpochMs)
            }
        }
    }

    @Test
    fun httpWebDavOAuthClient_defersClientCreationUntilIoRequest() = runTest {
        withHttpsServer { server, httpClient, origin ->
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse = MockResponse.Builder().code(404).build()
            }
            val providerCalls = AtomicInteger(0)
            val providerThreadName = AtomicReference<String?>()
            val ioDispatcher = Executors.newSingleThreadExecutor { runnable ->
                Thread(runnable, "test-oauth-io")
            }.asCoroutineDispatcher()
            try {
                val oauthClient = HttpWebDavOAuthClient(
                    clientProvider = {
                        providerCalls.incrementAndGet()
                        providerThreadName.set(Thread.currentThread().name)
                        httpClient
                    },
                    ioDispatcher = ioDispatcher
                )
                assertEquals(0, providerCalls.get())

                assertEquals(WebDavOAuthDiscoveryResult.NotSupported, oauthClient.discover("$origin/dav/"))
                assertEquals(WebDavOAuthDiscoveryResult.NotSupported, oauthClient.discover("$origin/dav/"))

                assertEquals(1, providerCalls.get())
                assertEquals("test-oauth-io", providerThreadName.get())
            } finally {
                ioDispatcher.close()
            }
        }
    }

    private suspend fun withHttpsServer(block: suspend (MockWebServer, OkHttpClient, String) -> Unit) {
        val localhost = InetAddress.getByName("127.0.0.1").canonicalHostName
        val cert = HeldCertificate.Builder()
            .addSubjectAlternativeName(localhost)
            .addSubjectAlternativeName("127.0.0.1")
            .addSubjectAlternativeName("localhost")
            .build()
        val serverCerts = HandshakeCertificates.Builder().heldCertificate(cert).build()
        val clientCerts = HandshakeCertificates.Builder().addTrustedCertificate(cert.certificate).build()
        val server = MockWebServer()
        server.useHttps(serverCerts.sslSocketFactory())
        server.start()
        val httpClient = WebDavSyncStorage.createDefaultHttpClient()
            .newBuilder()
            .sslSocketFactory(clientCerts.sslSocketFactory(), clientCerts.trustManager)
            .build()
        try {
            val origin = "https://${server.hostName}:${server.port}"
            block(server, httpClient, origin)
        } finally {
            server.close()
        }
    }

    private fun authServerMetadataJson(origin: String): String = """{
        "issuer": "$origin",
        "authorization_endpoint": "$origin/_/oauth/authorize",
        "token_endpoint": "$origin/_/oauth/token",
        "revocation_endpoint": "$origin/_/oauth/revoke",
        "registration_endpoint": "$origin/_/oauth/register",
        "response_types_supported": ["code"],
        "grant_types_supported": ["authorization_code", "refresh_token"],
        "code_challenge_methods_supported": ["S256"],
        "token_endpoint_auth_methods_supported": ["none"],
        "scopes_supported": ["dav:read", "dav:write", "offline_access"],
        "authorization_response_iss_parameter_supported": true
    }"""

    private fun jsonResponse(code: Int, body: String): MockResponse = MockResponse.Builder()
        .code(code)
        .addHeader("Content-Type", "application/json")
        .body(body)
        .build()

    private fun parseForm(raw: String): Map<String, String> = raw.split("&")
        .filter { it.contains("=") }
        .associate { pair ->
            val (k, v) = pair.split("=", limit = 2)
            URLDecoder.decode(k, "UTF-8") to URLDecoder.decode(v, "UTF-8")
        }
}
