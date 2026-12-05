package fyi.morsel.data.sync

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Process-scoped, in-memory handoff between `MainActivity` (which receives `${applicationId}://oauth/callback`)
 * and whichever sync ViewModel started the browser OAuth flow.
 *
 * Pending PKCE verifiers and single-use authorization codes live strictly in memory and are zeroed/cleared
 * immediately on consumption, cancellation, or replacement.
 */
class WebDavOAuthSessionBus {
    private val lock = Any()
    private var activeOwner: String? = null
    private var pendingRequest: WebDavOAuthAuthorizationRequest? = null

    private val _pendingCallback = MutableStateFlow<Pair<String, WebDavOAuthCallbackPayload>?>(null)
    val pendingCallback: StateFlow<Pair<String, WebDavOAuthCallbackPayload>?> = _pendingCallback.asStateFlow()

    fun registerPendingRequest(ownerId: String, request: WebDavOAuthAuthorizationRequest) {
        synchronized(lock) {
            pendingRequest?.close()
            activeOwner = ownerId
            pendingRequest = request
            _pendingCallback.value = null
        }
    }

    fun deliverCallback(payload: WebDavOAuthCallbackPayload): Boolean {
        val owner = synchronized(lock) {
            val currentOwner = activeOwner ?: return false
            val currentReq = pendingRequest ?: return false
            val state = payload.state
            if (state.isNullOrEmpty() || !WebDavOAuthCrypto.constantTimeEquals(currentReq.state, state)) {
                return false
            }
            currentOwner
        }
        _pendingCallback.value = owner to payload
        return true
    }

    /**
     * Atomically consumes and returns both the pending [WebDavOAuthAuthorizationRequest] and its
     * delivered [WebDavOAuthCallbackPayload] for [ownerId], clearing them from the bus.
     * Caller MUST close the returned [WebDavOAuthAuthorizationRequest].
     */
    fun consumeForOwner(ownerId: String): Pair<WebDavOAuthAuthorizationRequest, WebDavOAuthCallbackPayload>? =
        synchronized(lock) {
            val delivered = _pendingCallback.value ?: return null
            if (delivered.first != ownerId) return null
            val request = pendingRequest ?: return null
            if (activeOwner != ownerId) return null
            activeOwner = null
            pendingRequest = null
            _pendingCallback.value = null
            request to delivered.second
        }

    fun clearOwner(ownerId: String) {
        synchronized(lock) {
            if (activeOwner == ownerId) {
                pendingRequest?.close()
                pendingRequest = null
                activeOwner = null
            }
            if (_pendingCallback.value?.first == ownerId) {
                _pendingCallback.value = null
            }
        }
    }
}

/**
 * Serializes OAuth 2.1 rotating refresh-token exchanges across the process so concurrent WebDAV calls
 * never race two refresh requests with the same single-use refresh token (davd AUTH.md §2.5).
 */
fun interface WebDavOAuthTokenRefresher {
    suspend fun refresh(currentCredentials: SyncWebDavCredentials, failedAccessToken: String): WebDavOAuthTokenResult
}

class KeyManagerOAuthTokenRefresher(
    private val keyManager: SyncKeyManager,
    private val oauthClient: WebDavOAuthClient,
    private val clock: java.time.Clock = java.time.Clock.systemUTC()
) : WebDavOAuthTokenRefresher {
    private val refreshMutex = Mutex()

    override suspend fun refresh(
        currentCredentials: SyncWebDavCredentials,
        failedAccessToken: String
    ): WebDavOAuthTokenResult = refreshMutex.withLock {
        val currentOAuth = currentCredentials.oauth
            ?: return@withLock WebDavOAuthTokenResult.Failure(
                WebDavOAuthErrorKind.INVALID_GRANT,
                "Credentials do not use OAuth"
            )

        // Re-read morsel_sync.key inside the lock: another concurrent call may have already rotated the token.
        val persistedBundle = try {
            keyManager.read()
        } catch (_: Exception) {
            null
        }
        val sourceCredentials = persistedBundle?.use { bundle ->
            val persistedOAuth = bundle.webDav.oauth
            val matches = persistedOAuth != null &&
                persistedOAuth.clientId == currentOAuth.clientId &&
                persistedOAuth.tokenEndpoint == currentOAuth.tokenEndpoint
            if (!matches) {
                null
            } else {
                val persistedAccessChars = bundle.webDav.passwordOrTokenCopy()
                val persistedAccess = try {
                    String(persistedAccessChars)
                } finally {
                    persistedAccessChars.fill('\u0000')
                }
                val expiresAt = persistedOAuth.accessTokenExpiresAtEpochMs
                val isStillFresh = expiresAt == null || clock.millis() < expiresAt - PROACTIVE_REFRESH_MARGIN_MS
                if (persistedAccess.isNotBlank() && persistedAccess != failedAccessToken && isStillFresh) {
                    return@withLock WebDavOAuthTokenResult.Success(
                        credentials = bundle.webDav.copy(),
                        grantedScope = null
                    )
                }
                bundle.webDav.copy()
            }
        } ?: currentCredentials.copy()

        sourceCredentials.use { toRefresh ->
            val result = oauthClient.refreshTokens(toRefresh)
            if (result is WebDavOAuthTokenResult.Success) {
                keyManager.updateOAuthTokensIfMatching(result.credentials)
            }
            result
        }
    }

    companion object {
        internal const val PROACTIVE_REFRESH_MARGIN_MS = 60_000L
    }
}
