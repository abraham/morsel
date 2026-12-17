package fyi.morsel.ui.sync

import fyi.morsel.data.FakeEntryDao
import fyi.morsel.data.FakePlannedEntryDao
import fyi.morsel.data.FakeSavedPlaceDao
import fyi.morsel.data.RecordingTransactionRunner
import fyi.morsel.data.balance.FakeMealBalanceDao
import fyi.morsel.data.crypto.InMemoryKeyEncryptionKeys
import fyi.morsel.data.crypto.WrappedKeyFile
import fyi.morsel.data.goals.FakeGoalDao
import fyi.morsel.data.sync.Bip39Codec
import fyi.morsel.data.sync.FakeSyncBlobQueueDao
import fyi.morsel.data.sync.FakeSyncBucketStateDao
import fyi.morsel.data.sync.FakeSyncLocalStateDao
import fyi.morsel.data.sync.FakeSyncOwnSegmentDao
import fyi.morsel.data.sync.FakeSyncPeerDao
import fyi.morsel.data.sync.FakeSyncRecordDao
import fyi.morsel.data.sync.InMemorySyncPreferencesStore
import fyi.morsel.data.sync.InMemorySyncStorage
import fyi.morsel.data.sync.PersistentHlcClock
import fyi.morsel.data.sync.SyncEngine
import fyi.morsel.data.sync.SyncKeyManager
import fyi.morsel.data.sync.SyncPairingPayload
import fyi.morsel.data.sync.SyncProjector
import fyi.morsel.data.sync.SyncPublisher
import fyi.morsel.data.sync.SyncPuller
import fyi.morsel.data.sync.SyncSecretBundle
import fyi.morsel.data.sync.SyncSeeder
import fyi.morsel.data.sync.SyncStoragePaths
import fyi.morsel.data.sync.SyncVaultKeys
import fyi.morsel.data.sync.SyncVaultPointer
import fyi.morsel.data.sync.SyncWebDavCredentials
import fyi.morsel.data.sync.SyncWebDavOAuthConfig
import fyi.morsel.data.sync.WebDavOAuthAuthorizationRequest
import fyi.morsel.data.sync.WebDavOAuthCallbackPayload
import fyi.morsel.data.sync.WebDavOAuthClient
import fyi.morsel.data.sync.WebDavOAuthDiscoveryResult
import fyi.morsel.data.sync.WebDavOAuthErrorKind
import fyi.morsel.data.sync.WebDavOAuthServerMetadata
import fyi.morsel.data.sync.WebDavOAuthSessionBus
import fyi.morsel.data.sync.WebDavOAuthTokenResult
import fyi.morsel.navigation.SyncPairMode
import fyi.morsel.navigation.SyncRecoveryPhraseMode
import java.io.File
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Verifies OAuth discovery, browser redirect callback handoff, `dav_url` adoption, Basic auth fallback,
 * and grant revocation across all four sync UI ViewModels: Setup, Recovery Phrase Restore, Settings, and QR Pair.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SyncOAuthUiFlowsTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val testDispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private class FakeOAuthClient(
        var discoveryResult: WebDavOAuthDiscoveryResult = WebDavOAuthDiscoveryResult.NotSupported,
        var resolvedDavUrl: String = "https://dav.example.com/dav/home/Morsel/",
        var nextClientId: String = "davd_client_new",
        var nextAccessToken: String = "davd_oa_new_token",
        var nextRefreshToken: String = "davd_or_new_refresh",
        var exchangeError: WebDavOAuthErrorKind? = null
    ) : WebDavOAuthClient {
        val revokedClientIds = mutableListOf<String>()

        override suspend fun discover(webDavUrl: String): WebDavOAuthDiscoveryResult = discoveryResult

        override suspend fun startAuthorization(
            metadata: WebDavOAuthServerMetadata,
            requestedBaseUrl: String,
            redirectUri: String,
            clientName: String
        ): WebDavOAuthAuthorizationRequest = WebDavOAuthAuthorizationRequest(
            authorizationUrl = "${metadata.authorizationEndpoint}?state=state_123&client_id=$nextClientId",
            state = "state_123",
            redirectUri = redirectUri,
            clientId = nextClientId,
            metadata = metadata,
            requestedBaseUrl = requestedBaseUrl,
            codeVerifier = "verifier_43_chars_0000000000000000000000000".toCharArray()
        )

        override suspend fun exchangeCode(
            request: WebDavOAuthAuthorizationRequest,
            callback: WebDavOAuthCallbackPayload
        ): WebDavOAuthTokenResult {
            exchangeError?.let { return WebDavOAuthTokenResult.Failure(it) }
            if (callback.error == "access_denied") {
                return WebDavOAuthTokenResult.Failure(WebDavOAuthErrorKind.ACCESS_DENIED)
            }
            val cfg = SyncWebDavOAuthConfig.fromStrings(
                clientId = request.clientId,
                issuer = request.metadata.issuer,
                tokenEndpoint = request.metadata.tokenEndpoint,
                revocationEndpoint = request.metadata.revocationEndpoint,
                refreshToken = nextRefreshToken,
                accessTokenExpiresAtEpochMs = 1_750_003_600_000L
            )
            val creds = cfg.use {
                SyncWebDavCredentials(
                    baseUrl = resolvedDavUrl,
                    username = CharArray(0),
                    passwordOrToken = nextAccessToken.toCharArray(),
                    oauth = it
                )
            }
            return WebDavOAuthTokenResult.Success(creds, "dav:write offline_access")
        }

        override suspend fun refreshTokens(credentials: SyncWebDavCredentials): WebDavOAuthTokenResult =
            WebDavOAuthTokenResult.Failure(WebDavOAuthErrorKind.INVALID_GRANT)

        override suspend fun revokeGrant(credentials: SyncWebDavCredentials) {
            credentials.oauth?.clientId?.let { revokedClientIds += it }
        }
    }

    private fun sampleMetadata(resource: String = "https://dav.example.com") = WebDavOAuthServerMetadata(
        resource = resource,
        issuer = "https://dav.example.com",
        authorizationEndpoint = "https://dav.example.com/_/oauth/authorize",
        tokenEndpoint = "https://dav.example.com/_/oauth/token",
        registrationEndpoint = "https://dav.example.com/_/oauth/register",
        revocationEndpoint = "https://dav.example.com/_/oauth/revoke",
        scopesSupported = listOf("dav:read", "dav:write", "offline_access"),
        authorizationResponseIssSupported = true
    )

    private fun createEngine(
        storage: InMemorySyncStorage,
        oauthClient: FakeOAuthClient
    ): Triple<SyncEngine, SyncKeyManager, InMemorySyncPreferencesStore> {
        val clock = Clock.fixed(Instant.ofEpochMilli(1_750_000_000_000L), ZoneOffset.UTC)
        val entryDao = FakeEntryDao()
        val savedPlaceDao = FakeSavedPlaceDao()
        val plannedEntryDao = FakePlannedEntryDao()
        val goalDao = FakeGoalDao()
        val mealBalanceDao = FakeMealBalanceDao()
        val recordDao = FakeSyncRecordDao()
        val bucketDao = FakeSyncBucketStateDao()
        val ownSegDao = FakeSyncOwnSegmentDao()
        val localDao = FakeSyncLocalStateDao()
        val peerDao = FakeSyncPeerDao()
        val blobDao = FakeSyncBlobQueueDao()
        val tx = RecordingTransactionRunner()
        val prefs = InMemorySyncPreferencesStore()
        val keyManager = SyncKeyManager(
            WrappedKeyFile(
                file = lazyOf(File(tempFolder.root, "morsel_sync.key")),
                domain = "sync-state",
                keks = InMemoryKeyEncryptionKeys()
            )
        )
        val hlc = PersistentHlcClock(localDao, clock)
        val projector = SyncProjector(recordDao, entryDao, plannedEntryDao, savedPlaceDao, goalDao, mealBalanceDao)
        val seeder = SyncSeeder(
            recordDao, bucketDao, blobDao, hlc, projector,
            entryDao, savedPlaceDao, plannedEntryDao, goalDao, mealBalanceDao
        )
        val puller = SyncPuller(recordDao, bucketDao, peerDao, blobDao, hlc, projector, tx, clock)
        val publisher = SyncPublisher(recordDao, bucketDao, ownSegDao, localDao, peerDao, tx, clock)
        val engine = SyncEngine(
            keyManager = keyManager,
            preferencesStore = prefs,
            seeder = seeder,
            puller = puller,
            publisher = publisher,
            projector = projector,
            syncRecordDao = recordDao,
            syncBucketStateDao = bucketDao,
            syncOwnSegmentDao = ownSegDao,
            syncLocalStateDao = localDao,
            syncPeerDao = peerDao,
            syncBlobQueueDao = blobDao,
            entryDao = entryDao,
            savedPlaceDao = savedPlaceDao,
            plannedEntryDao = plannedEntryDao,
            goalDao = goalDao,
            mealBalanceDao = mealBalanceDao,
            transactionRunner = tx,
            storageFactory = { storage },
            deviceDisplayNameProvider = { "Pixel" },
            clock = clock,
            revokeOAuthGrant = { creds -> oauthClient.revokeGrant(creds) },
            ioDispatcher = testDispatcher
        )
        return Triple(engine, keyManager, prefs)
    }

    @Test
    fun syncSetup_discoversOAuthLaunchesBrowserAdoptsDavUrlAndCreatesOAuthVault() = runTest {
        val storage = InMemorySyncStorage()
        val oauthClient = FakeOAuthClient(
            discoveryResult = WebDavOAuthDiscoveryResult.Supported(sampleMetadata()),
            resolvedDavUrl = "https://dav.example.com/dav/home/Morsel/"
        )
        val bus = WebDavOAuthSessionBus()
        val (engine, keyManager, _) = createEngine(storage, oauthClient)
        val vm = SyncSetupViewModel(
            storageFactory = { storage },
            syncEngine = engine,
            syncScheduler = null,
            oauthClient = oauthClient,
            oauthSessionBus = bus
        )

        assertEquals(WebDavAuthStage.URL_ONLY, vm.uiState.value.authStage)
        vm.onBaseUrlChanged("https://dav.example.com")
        vm.onContinueWithUrl()
        advanceUntilIdle()

        assertEquals(WebDavAuthStage.OAUTH_PENDING, vm.uiState.value.authStage)
        assertNotNull(vm.uiState.value.pendingBrowserAuthUrl)
        assertTrue(vm.uiState.value.oauthAwaitingCallback)
        vm.onBrowserLaunchConsumed()
        assertNull(vm.uiState.value.pendingBrowserAuthUrl)

        // Browser returns with code + state + iss.
        assertTrue(
            bus.deliverCallback(
                WebDavOAuthCallbackPayload(
                    code = "code_ok",
                    state = "state_123",
                    iss = "https://dav.example.com",
                    error = null,
                    errorDescription = null
                )
            )
        )
        advanceUntilIdle()

        assertEquals(SyncSetupStep.CREATE_READY, vm.uiState.value.step)
        assertEquals("https://dav.example.com/dav/home/Morsel/", vm.uiState.value.baseUrl)
        assertEquals("dav.example.com", vm.uiState.value.connectedHost)

        vm.onCreateVault()
        advanceUntilIdle()

        assertEquals(SyncSetupStep.CREATED, vm.uiState.value.step)
        keyManager.read()!!.use { bundle ->
            assertEquals("https://dav.example.com/dav/home/Morsel/", bundle.webDav.baseUrl)
            assertTrue(bundle.webDav.isOAuth)
            val bundleOAuth = bundle.webDav.oauth!!
            assertEquals("davd_client_new", bundleOAuth.clientId)
            assertEquals("davd_or_new_refresh", String(bundleOAuth.refreshTokenCopy()))
        }
    }

    @Test
    fun syncSetup_fallsBackToUsernamePasswordWhenOAuthNotSupportedOrCancelledOrReadOnly() = runTest {
        val storage = InMemorySyncStorage()
        val oauthClient = FakeOAuthClient(discoveryResult = WebDavOAuthDiscoveryResult.NotSupported)
        val bus = WebDavOAuthSessionBus()
        val vm = SyncSetupViewModel(
            storageFactory = { storage },
            syncEngine = null,
            syncScheduler = null,
            oauthClient = oauthClient,
            oauthSessionBus = bus
        )

        // 1. Server does not support OAuth -> shows Basic username/password fields with hint.
        vm.onBaseUrlChanged("https://files.example.com/dav/morsel/")
        vm.onContinueWithUrl()
        advanceUntilIdle()
        assertEquals(WebDavAuthStage.BASIC_CREDENTIALS, vm.uiState.value.authStage)
        assertTrue(vm.uiState.value.showBasicFallbackHint)

        // 2. Editing URL resets back to URL_ONLY for fresh discovery.
        oauthClient.discoveryResult = WebDavOAuthDiscoveryResult.Supported(sampleMetadata())
        vm.onBaseUrlChanged("https://dav.example.com/dav/home/Morsel/")
        assertEquals(WebDavAuthStage.URL_ONLY, vm.uiState.value.authStage)
        assertFalse(vm.uiState.value.showBasicFallbackHint)

        // 3. Read-only OAuth grant triggers READ_ONLY error and revokes the grant.
        storage.readOnly = true
        vm.onContinueWithUrl()
        advanceUntilIdle()
        bus.deliverCallback(
            WebDavOAuthCallbackPayload("code_ro", "state_123", "https://dav.example.com", null, null)
        )
        advanceUntilIdle()
        assertEquals(SyncSetupError.READ_ONLY, vm.uiState.value.error)
        assertEquals(listOf("davd_client_new"), oauthClient.revokedClientIds)

        // 4. User chooses "Use username and password instead".
        vm.onUsePasswordInstead()
        assertEquals(WebDavAuthStage.BASIC_CREDENTIALS, vm.uiState.value.authStage)
        assertNull(vm.uiState.value.error)
    }

    @Test
    fun recoveryPhraseRestore_supportsOAuthDiscoveryAndJoin() = runTest {
        val storage = InMemorySyncStorage()
        val vaultId = "550e8400-e29b-41d4-a716-446655440000"
        val vaultKey = ByteArray(32) { (it + 3).toByte() }
        val phrase = Bip39Codec.encode(vaultKey).joinToString(" ")
        SyncVaultKeys.derive(vaultId, vaultKey).use { keys ->
            val pointer = SyncVaultPointer(vaultId = vaultId, mac = keys.computeVaultPointerMac())
            storage.put(SyncStoragePaths.VAULT_POINTER_PATH, pointer.toCanonicalBytes())
        }

        val oauthClient = FakeOAuthClient(
            discoveryResult = WebDavOAuthDiscoveryResult.Supported(sampleMetadata()),
            resolvedDavUrl = "https://dav.example.com/dav/home/Morsel/"
        )
        val bus = WebDavOAuthSessionBus()
        val (engine, keyManager, prefs) = createEngine(storage, oauthClient)
        val vm = SyncRecoveryPhraseViewModel(
            initialMode = SyncRecoveryPhraseMode.JOIN_OR_RESTORE,
            keyManager = keyManager,
            preferencesStore = prefs,
            storageFactory = { storage },
            syncEngine = engine,
            syncScheduler = null,
            oauthClient = oauthClient,
            oauthSessionBus = bus
        )

        vm.onBaseUrlChanged("https://dav.example.com")
        vm.onContinueWithUrlForRestore()
        advanceUntilIdle()
        assertEquals(WebDavAuthStage.OAUTH_PENDING, vm.uiState.value.authStage)

        bus.deliverCallback(
            WebDavOAuthCallbackPayload("code_restore", "state_123", "https://dav.example.com", null, null)
        )
        advanceUntilIdle()
        assertEquals(SyncRecoveryPhraseStep.RESTORE_PHRASE, vm.uiState.value.step)
        assertEquals("https://dav.example.com/dav/home/Morsel/", vm.uiState.value.baseUrl)

        vm.onPhraseInputChanged(phrase)
        vm.onVerifyPhrase()
        advanceUntilIdle()
        assertEquals(SyncRecoveryPhraseStep.RESTORE_CONFIRM, vm.uiState.value.step)

        vm.onConfirmRestoreJoin()
        advanceUntilIdle()
        assertEquals(SyncRecoveryPhraseStep.RESTORED, vm.uiState.value.step)
        keyManager.read()!!.use { bundle ->
            assertTrue(bundle.webDav.isOAuth)
            assertEquals("davd_client_new", bundle.webDav.oauth!!.clientId)
        }
    }

    @Test
    fun syncSettings_updateServerViaOAuthReplacesBundleAndRevokesOldGrant() = runTest {
        val storage = InMemorySyncStorage()
        val oauthClient = FakeOAuthClient(
            discoveryResult = WebDavOAuthDiscoveryResult.Supported(sampleMetadata()),
            resolvedDavUrl = "https://dav.example.com/dav/home/Morsel/",
            nextClientId = "davd_client_v2"
        )
        val bus = WebDavOAuthSessionBus()
        val (engine, keyManager, prefs) = createEngine(storage, oauthClient)

        val vaultId = "550e8400-e29b-41d4-a716-446655440000"
        val deviceId = "660e8400-e29b-41d4-a716-446655440000"
        val vaultKey = ByteArray(32) { (it + 5).toByte() }
        SyncVaultKeys.derive(vaultId, vaultKey).use { keys ->
            storage.put(
                SyncStoragePaths.VAULT_POINTER_PATH,
                SyncVaultPointer(vaultId = vaultId, mac = keys.computeVaultPointerMac()).toCanonicalBytes()
            )
        }
        SyncWebDavOAuthConfig.fromStrings(
            clientId = "davd_client_v1",
            issuer = "https://dav.example.com",
            tokenEndpoint = "https://dav.example.com/_/oauth/token",
            revocationEndpoint = "https://dav.example.com/_/oauth/revoke",
            refreshToken = "davd_or_v1",
            accessTokenExpiresAtEpochMs = null
        ).use { cfg ->
            SyncWebDavCredentials(
                baseUrl = "https://dav.example.com/dav/home/Morsel/",
                username = CharArray(0),
                passwordOrToken = "davd_oa_v1".toCharArray(),
                oauth = cfg
            ).use { creds ->
                SyncSecretBundle(vaultId, vaultKey, deviceId, creds).use { bundle ->
                    keyManager.write(bundle)
                }
            }
        }
        prefs.setEnabled(true)

        val vm = SyncSettingsViewModel(
            preferencesStore = prefs,
            syncEngine = engine,
            syncScheduler = null,
            syncKeyManager = keyManager,
            syncPeerDao = null,
            syncLocalStateDao = null,
            syncBlobQueueDao = null,
            deviceDisplayName = "Pixel",
            ioDispatcher = testDispatcher,
            oauthClient = oauthClient,
            oauthSessionBus = bus
        )
        advanceUntilIdle()

        vm.onOpenWebDavDialog()
        advanceUntilIdle()
        vm.onContinueWebDavUrl()
        advanceUntilIdle()

        bus.deliverCallback(
            WebDavOAuthCallbackPayload("code_reauth", "state_123", "https://dav.example.com", null, null)
        )
        advanceUntilIdle()

        assertEquals(listOf("davd_client_v1"), oauthClient.revokedClientIds)
        keyManager.read()!!.use { updated ->
            assertEquals("davd_client_v2", updated.webDav.oauth!!.clientId)
        }
    }

    @Test
    fun qrPairing_autoDiscoversOAuthOnScannedVaultAndJoinsWithFreshGrant() = runTest {
        val storage = InMemorySyncStorage()
        val vaultId = "550e8400-e29b-41d4-a716-446655440000"
        val vaultKey = ByteArray(32) { (it + 9).toByte() }
        SyncVaultKeys.derive(vaultId, vaultKey).use { keys ->
            storage.put(
                SyncStoragePaths.VAULT_POINTER_PATH,
                SyncVaultPointer(vaultId = vaultId, mac = keys.computeVaultPointerMac()).toCanonicalBytes()
            )
        }
        val qrUri = SyncPairingPayload(
            vaultId = vaultId,
            vaultKey = vaultKey,
            baseUrl = "https://dav.example.com/dav/home/Morsel/",
            username = "",
            passwordOrToken = null
        ).use { it.encodeUri() }

        val oauthClient = FakeOAuthClient(
            discoveryResult = WebDavOAuthDiscoveryResult.Supported(
                sampleMetadata("https://dav.example.com/dav/home/Morsel")
            ),
            resolvedDavUrl = "https://dav.example.com/dav/home/Morsel/",
            nextClientId = "davd_device_b_client"
        )
        val bus = WebDavOAuthSessionBus()
        val (engine, keyManager, _) = createEngine(storage, oauthClient)
        val vm = SyncPairDeviceViewModel(
            initialMode = SyncPairMode.SCAN_QR,
            keyManager = keyManager,
            storageFactory = { storage },
            syncEngine = engine,
            syncScheduler = null,
            ioDispatcher = testDispatcher,
            oauthClient = oauthClient,
            oauthSessionBus = bus
        )

        vm.onQrCodeScanned(qrUri)
        advanceUntilIdle()
        assertEquals(SyncPairStep.ENTER_PASSWORD, vm.uiState.value.step)
        assertEquals(WebDavAuthStage.OAUTH_PENDING, vm.uiState.value.authStage)

        vm.onStartOrRetryOAuthSignIn()
        advanceUntilIdle()
        assertNotNull(vm.uiState.value.pendingBrowserAuthUrl)

        bus.deliverCallback(
            WebDavOAuthCallbackPayload("code_pair", "state_123", "https://dav.example.com", null, null)
        )
        advanceUntilIdle()
        assertEquals(SyncPairStep.CONFIRM_JOIN, vm.uiState.value.step)

        vm.onConfirmJoin()
        advanceUntilIdle()
        assertEquals(SyncPairStep.JOINED, vm.uiState.value.step)
        keyManager.read()!!.use { joined ->
            assertTrue(joined.webDav.isOAuth)
            assertEquals("davd_device_b_client", joined.webDav.oauth!!.clientId)
        }
    }
}
