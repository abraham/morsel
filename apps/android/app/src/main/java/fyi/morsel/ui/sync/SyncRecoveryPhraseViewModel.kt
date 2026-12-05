package fyi.morsel.ui.sync

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import fyi.morsel.data.sync.Bip39Codec
import fyi.morsel.data.sync.Bip39Error
import fyi.morsel.data.sync.Bip39Exception
import fyi.morsel.data.sync.Bip39ValidationResult
import fyi.morsel.data.sync.JoinVaultResult
import fyi.morsel.data.sync.SyncEngine
import fyi.morsel.data.sync.SyncJoinMode
import fyi.morsel.data.sync.SyncKeyHierarchy
import fyi.morsel.data.sync.SyncKeyManager
import fyi.morsel.data.sync.SyncPreferencesStore
import fyi.morsel.data.sync.SyncProbeResult
import fyi.morsel.data.sync.SyncScheduler
import fyi.morsel.data.sync.SyncStorage
import fyi.morsel.data.sync.SyncStoragePaths
import fyi.morsel.data.sync.SyncVaultPointer
import fyi.morsel.data.sync.SyncWebDavCredentials
import fyi.morsel.data.sync.WebDavOAuthClient
import fyi.morsel.data.sync.WebDavOAuthDiscoveryResult
import fyi.morsel.data.sync.WebDavOAuthException
import fyi.morsel.data.sync.WebDavOAuthServerMetadata
import fyi.morsel.data.sync.WebDavOAuthSessionBus
import fyi.morsel.data.sync.WebDavOAuthTokenResult
import fyi.morsel.navigation.SyncRecoveryPhraseMode
import fyi.morsel.ui.sync.SyncSetupViewModel.Companion.toSetupError
import java.io.IOException
import java.net.URI
import java.util.UUID
import kotlin.random.Random
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Derives 24 BIP-39 words on demand from `morsel_sync.key` (never persisted) for viewing & 3-word
 * verification, and handles phrase-based join/restore with live prefix suggestions, checksum validation,
 * pointer MAC verification, and Merge/Replace/Cancel prompting (specs/device-sync.md Sections 3.2 & 8.2).
 */
class SyncRecoveryPhraseViewModel(
    initialMode: SyncRecoveryPhraseMode,
    private val keyManager: SyncKeyManager?,
    private val preferencesStore: SyncPreferencesStore,
    private val storageFactory: (SyncWebDavCredentials) -> SyncStorage,
    private val syncEngine: SyncEngine?,
    private val syncScheduler: SyncScheduler?,
    private val hasExistingUserData: suspend () -> Boolean = { false },
    private val quizIndexSelector: () -> List<Int> = { defaultQuizIndices() },
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val oauthClient: WebDavOAuthClient? = null,
    private val oauthSessionBus: WebDavOAuthSessionBus? = null,
    private val oauthRedirectUri: String = SyncSetupViewModel.DEFAULT_OAUTH_REDIRECT_URI,
    private val deviceDisplayName: String = "Android"
) : ViewModel() {

    private val oauthOwnerId = "sync-phrase-${UUID.randomUUID()}"
    private var discoveredOAuth: WebDavOAuthServerMetadata? = null
    private var lastBrowserAuthUrl: String? = null
    private var activeOAuthCredentials: SyncWebDavCredentials? = null

    private val _uiState = MutableStateFlow(
        SyncRecoveryPhraseUiState(
            mode = initialMode,
            step = if (initialMode == SyncRecoveryPhraseMode.VIEW_BACKUP) {
                SyncRecoveryPhraseStep.VIEW_WORDS
            } else {
                SyncRecoveryPhraseStep.RESTORE_SERVER
            },
            authStage = if (oauthClient != null) WebDavAuthStage.URL_ONLY else WebDavAuthStage.BASIC_CREDENTIALS,
            isLoadingWords = initialMode == SyncRecoveryPhraseMode.VIEW_BACKUP
        )
    )
    val uiState: StateFlow<SyncRecoveryPhraseUiState> = _uiState.asStateFlow()

    private var wordsJob: Job? = null
    private var remotePointer: SyncVaultPointer? = null
    private var verifiedVaultKey: ByteArray? = null

    init {
        if (initialMode == SyncRecoveryPhraseMode.VIEW_BACKUP) {
            loadWordsOnDemand()
        }
        if (oauthSessionBus != null && oauthClient != null) {
            viewModelScope.launch {
                oauthSessionBus.pendingCallback.collect { entry ->
                    if (entry != null && entry.first == oauthOwnerId) {
                        handleOAuthCallback()
                    }
                }
            }
        }
    }

    fun onRetryLoadWords() {
        if (_uiState.value.mode == SyncRecoveryPhraseMode.VIEW_BACKUP) {
            loadWordsOnDemand()
        }
    }

    // ---- Viewer & 3-word check ----

    fun onStartVerify3Words() {
        val words = _uiState.value.words
        if (words.size != Bip39Codec.WORD_COUNT) return
        val indices = quizIndexSelector().sorted()
        _uiState.update {
            it.copy(
                step = SyncRecoveryPhraseStep.VERIFY_3_WORDS,
                quizIndices = indices,
                quizAnswers = List(indices.size) { "" },
                phraseError = null
            )
        }
    }

    fun onQuizAnswerChanged(slotIndex: Int, value: String) {
        _uiState.update { state ->
            if (slotIndex !in state.quizAnswers.indices) return@update state
            val updated = state.quizAnswers.toMutableList().apply { this[slotIndex] = value }
            state.copy(quizAnswers = updated, phraseError = null)
        }
    }

    fun onSubmitQuiz() {
        var started = false
        _uiState.update { state ->
            if (state.isBusy || state.quizIndices.size != state.quizAnswers.size ||
                state.words.size != Bip39Codec.WORD_COUNT
            ) {
                return@update state
            }
            val allMatch = state.quizIndices.indices.all { slot ->
                val expected = state.words[state.quizIndices[slot]]
                state.quizAnswers[slot].trim().lowercase() == expected
            }
            if (!allMatch) {
                return@update state.copy(phraseError = SyncPhraseError.QUIZ_MISMATCH)
            }
            started = true
            state.copy(isBusy = true, phraseError = null)
        }
        if (!started) return

        viewModelScope.launch {
            var completed = false
            try {
                preferencesStore.setRecoveryPhraseBackedUp(true)
                _uiState.update {
                    it.copy(
                        isBusy = false,
                        step = SyncRecoveryPhraseStep.VERIFIED,
                        words = emptyList(),
                        quizAnswers = listOf("", "", ""),
                        phraseError = null
                    )
                }
                completed = true
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                _uiState.update { it.copy(isBusy = false, phraseError = SyncPhraseError.JOIN_FAILED) }
                completed = true
            } finally {
                if (!completed) {
                    _uiState.update { it.copy(isBusy = false) }
                }
            }
        }
    }

    fun onBackToViewWords() {
        _uiState.update { it.copy(step = SyncRecoveryPhraseStep.VIEW_WORDS, phraseError = null) }
    }

    // ---- Phrase-based Join / Restore ----

    fun onBaseUrlChanged(value: String) {
        val resetStage = oauthClient != null && _uiState.value.authStage != WebDavAuthStage.URL_ONLY
        if (resetStage) clearPendingOAuthState()
        _uiState.update {
            it.copy(
                baseUrl = value,
                authStage = if (resetStage) WebDavAuthStage.URL_ONLY else it.authStage,
                showBasicFallbackHint = if (resetStage) false else it.showBasicFallbackHint,
                oauthAwaitingCallback = if (resetStage) false else it.oauthAwaitingCallback,
                pendingBrowserAuthUrl = if (resetStage) null else it.pendingBrowserAuthUrl,
                setupError = null,
                phraseError = null
            )
        }
    }

    fun onUsernameChanged(value: String) {
        _uiState.update { it.copy(username = value, setupError = null, phraseError = null) }
    }

    fun onPasswordChanged(value: String) {
        _uiState.update { it.copy(passwordOrToken = value, setupError = null, phraseError = null) }
    }

    fun onTogglePasswordVisibility() {
        _uiState.update { it.copy(passwordVisible = !it.passwordVisible) }
    }

    fun onBrowserLaunchConsumed() {
        _uiState.update { it.copy(pendingBrowserAuthUrl = null) }
    }

    fun onNoBrowserAvailable() {
        clearPendingOAuthState()
        _uiState.update {
            it.copy(
                authStage = WebDavAuthStage.BASIC_CREDENTIALS,
                showBasicFallbackHint = false,
                oauthAwaitingCallback = false,
                pendingBrowserAuthUrl = null,
                setupError = SyncSetupError.OAUTH_NO_BROWSER
            )
        }
    }

    fun onUsePasswordInstead() {
        clearPendingOAuthState()
        _uiState.update {
            it.copy(
                authStage = WebDavAuthStage.BASIC_CREDENTIALS,
                showBasicFallbackHint = false,
                oauthAwaitingCallback = false,
                pendingBrowserAuthUrl = null,
                setupError = null,
                phraseError = null
            )
        }
    }

    fun onContinueWithUrlForRestore() {
        val client = oauthClient
        if (client == null) {
            onConnectServerForRestore()
            return
        }
        var snapshot: SyncRecoveryPhraseUiState? = null
        _uiState.update { current ->
            if (current.isBusy) return@update current
            val urlErr = SyncSetupViewModel.validateUrlInput(current.baseUrl)
            if (urlErr != null) return@update current.copy(setupError = urlErr)
            snapshot = current
            current.copy(isBusy = true, setupError = null, phraseError = null)
        }
        val activeSnapshot = snapshot ?: return
        val trimmedUrl = activeSnapshot.baseUrl.trim()
        val host = runCatching { URI(trimmedUrl).host }.getOrNull().orEmpty()

        viewModelScope.launch {
            var completed = false
            try {
                when (val discovery = client.discover(trimmedUrl)) {
                    is WebDavOAuthDiscoveryResult.Supported -> {
                        discoveredOAuth = discovery.metadata
                        startBrowserAuthForRestore(client, discovery.metadata, trimmedUrl, host)
                    }

                    WebDavOAuthDiscoveryResult.NotSupported -> {
                        clearPendingOAuthState()
                        _uiState.update {
                            it.copy(
                                isBusy = false,
                                authStage = WebDavAuthStage.BASIC_CREDENTIALS,
                                showBasicFallbackHint = true,
                                connectedHost = host,
                                setupError = null
                            )
                        }
                    }

                    is WebDavOAuthDiscoveryResult.Failure -> {
                        _uiState.update { it.copy(isBusy = false, setupError = discovery.reason.toSetupError()) }
                    }
                }
                completed = true
            } catch (e: CancellationException) {
                throw e
            } catch (e: WebDavOAuthException) {
                _uiState.update { it.copy(isBusy = false, setupError = e.kind.toSetupError()) }
                completed = true
            } catch (_: Exception) {
                _uiState.update { it.copy(isBusy = false, setupError = SyncSetupError.NETWORK_ERROR) }
                completed = true
            } finally {
                if (!completed) _uiState.update { it.copy(isBusy = false) }
            }
        }
    }

    fun onOpenBrowserAgainForRestore() {
        val existingUrl = lastBrowserAuthUrl
        if (existingUrl != null && _uiState.value.oauthAwaitingCallback) {
            _uiState.update {
                it.copy(
                    pendingBrowserAuthUrl = existingUrl,
                    browserLaunchNonce = it.browserLaunchNonce + 1,
                    setupError = null
                )
            }
            return
        }
        val client = oauthClient ?: return
        val metadata = discoveredOAuth
        if (metadata == null) {
            onContinueWithUrlForRestore()
            return
        }
        val current = _uiState.value
        if (current.isBusy) return
        val trimmedUrl = current.baseUrl.trim()
        val host = runCatching { URI(trimmedUrl).host }.getOrNull().orEmpty()
        _uiState.update { it.copy(isBusy = true, setupError = null, phraseError = null) }
        viewModelScope.launch {
            var completed = false
            try {
                startBrowserAuthForRestore(client, metadata, trimmedUrl, host)
                completed = true
            } catch (e: CancellationException) {
                throw e
            } catch (e: WebDavOAuthException) {
                _uiState.update { it.copy(isBusy = false, setupError = e.kind.toSetupError()) }
                completed = true
            } catch (_: Exception) {
                _uiState.update { it.copy(isBusy = false, setupError = SyncSetupError.OAUTH_FAILED) }
                completed = true
            } finally {
                if (!completed) _uiState.update { it.copy(isBusy = false) }
            }
        }
    }

    fun onConnectServerForRestore() {
        var snapshot: SyncRecoveryPhraseUiState? = null
        _uiState.update { current ->
            if (current.isBusy) return@update current
            val urlErr = SyncSetupViewModel.validateUrlInput(current.baseUrl)
            if (urlErr != null) {
                return@update current.copy(setupError = urlErr)
            }
            snapshot = current
            current.copy(isBusy = true, setupError = null, phraseError = null)
        }
        val activeSnapshot = snapshot ?: return

        val trimmedUrl = activeSnapshot.baseUrl.trim()
        val host = runCatching { URI(trimmedUrl).host }.getOrNull().orEmpty()

        viewModelScope.launch {
            var completed = false
            try {
                val creds = try {
                    SyncWebDavCredentials.fromStrings(
                        trimmedUrl,
                        activeSnapshot.username,
                        activeSnapshot.passwordOrToken
                    )
                } catch (_: IllegalArgumentException) {
                    _uiState.update { it.copy(isBusy = false, setupError = SyncSetupError.INVALID_URL) }
                    completed = true
                    return@launch
                }
                creds.use { active ->
                    clearActiveOAuthCredentials()
                    probeRestorePointer(active, host)
                    completed = true
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                _uiState.update { it.copy(isBusy = false, setupError = SyncSetupError.NETWORK_ERROR) }
                completed = true
            } finally {
                if (!completed) {
                    _uiState.update { it.copy(isBusy = false) }
                }
            }
        }
    }

    fun onPhraseInputChanged(value: String) {
        val tokens = Bip39Codec.splitPhrase(value)
        val validation = if (tokens.isEmpty()) null else Bip39Codec.validate(tokens)
        val trailingPrefix = if (value.isNotEmpty() && !value.last().isWhitespace()) {
            tokens.lastOrNull().orEmpty()
        } else {
            ""
        }
        val suggestions = if (trailingPrefix.isNotEmpty()) {
            Bip39Codec.suggestWords(trailingPrefix, limit = 6)
        } else {
            emptyList()
        }
        _uiState.update {
            it.copy(
                phraseInput = value,
                wordCount = tokens.size,
                liveValidation = validation,
                suggestions = suggestions,
                phraseError = null
            )
        }
    }

    fun onSuggestionSelected(word: String) {
        val current = _uiState.value.phraseInput
        val trimmedEnd = current.trimEnd()
        val lastSpace = trimmedEnd.lastIndexOfAny(charArrayOf(' ', '\n', '\t'))
        val updated = if (lastSpace == -1) {
            "$word "
        } else {
            "${trimmedEnd.substring(0, lastSpace + 1)}$word "
        }
        onPhraseInputChanged(updated)
    }

    fun onVerifyPhrase() {
        val snapshot = _uiState.value
        val pointer = remotePointer ?: return
        if (snapshot.isBusy) return

        val decodedKey = try {
            Bip39Codec.decodePhrase(snapshot.phraseInput)
        } catch (e: Bip39Exception) {
            val err = when (e.error) {
                Bip39Error.INVALID_WORD_COUNT -> SyncPhraseError.INVALID_WORD_COUNT
                Bip39Error.UNKNOWN_WORD -> SyncPhraseError.UNKNOWN_WORD
                Bip39Error.INVALID_CHECKSUM -> SyncPhraseError.INVALID_CHECKSUM
            }
            _uiState.update { it.copy(phraseError = err) }
            return
        }

        // Verify pointer MAC before modifying any keys or local storage (Section 3.2 step 4).
        val macValid = SyncKeyHierarchy.verifyVaultPointerMac(pointer.vaultId, decodedKey, pointer.mac)
        if (!macValid) {
            decodedKey.fill(0)
            _uiState.update { it.copy(phraseError = SyncPhraseError.WRONG_PHRASE) }
            return
        }

        clearVerifiedVaultKey()
        verifiedVaultKey = decodedKey

        var started = false
        _uiState.update {
            if (it.isBusy) {
                it
            } else {
                started = true
                it.copy(isBusy = true, phraseError = null)
            }
        }
        if (!started) return

        viewModelScope.launch {
            var completed = false
            try {
                val hasData = hasExistingUserData()
                _uiState.update {
                    it.copy(
                        isBusy = false,
                        step = SyncRecoveryPhraseStep.RESTORE_CONFIRM,
                        hasExistingLocalData = hasData,
                        selectedJoinMode = SyncJoinMode.MERGE,
                        phraseInput = "",
                        suggestions = emptyList(),
                        phraseError = null
                    )
                }
                completed = true
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                _uiState.update { it.copy(isBusy = false, phraseError = SyncPhraseError.JOIN_FAILED) }
                completed = true
            } finally {
                if (!completed) {
                    _uiState.update { it.copy(isBusy = false) }
                }
            }
        }
    }

    fun onSelectJoinMode(mode: SyncJoinMode) {
        _uiState.update { it.copy(selectedJoinMode = mode) }
    }

    fun onConfirmRestoreJoin() {
        val key = verifiedVaultKey ?: return
        val engine = syncEngine
        if (engine == null) {
            _uiState.update { it.copy(phraseError = SyncPhraseError.JOIN_FAILED) }
            return
        }
        var snapshot: SyncRecoveryPhraseUiState? = null
        _uiState.update { current ->
            if (current.isBusy) return@update current
            val resolvedMode = if (current.hasExistingLocalData) current.selectedJoinMode else SyncJoinMode.REPLACE
            if (resolvedMode == SyncJoinMode.CANCEL) {
                snapshot = current
                return@update current
            }
            snapshot = current
            current.copy(isBusy = true, phraseError = null)
        }
        val activeSnapshot = snapshot ?: return

        val joinMode = if (activeSnapshot.hasExistingLocalData) {
            activeSnapshot.selectedJoinMode
        } else {
            SyncJoinMode.REPLACE
        }
        if (joinMode == SyncJoinMode.CANCEL) {
            onCancelRestore()
            return
        }

        viewModelScope.launch {
            var completed = false
            val keyCopy = key.copyOf()
            try {
                val credentials = activeOAuthCredentials?.copy() ?: SyncWebDavCredentials.fromStrings(
                    baseUrl = activeSnapshot.baseUrl.trim(),
                    username = activeSnapshot.username,
                    passwordOrToken = activeSnapshot.passwordOrToken
                )
                credentials.use { creds ->
                    when (engine.joinVault(creds, keyCopy, joinMode)) {
                        is JoinVaultResult.Joined -> {
                            clearPendingOAuthState()
                            syncScheduler?.refreshPeriodicSchedule()
                            clearVerifiedVaultKey()
                            _uiState.update {
                                it.copy(
                                    isBusy = false,
                                    step = SyncRecoveryPhraseStep.RESTORED,
                                    passwordOrToken = "",
                                    passwordVisible = false,
                                    phraseInput = "",
                                    phraseError = null
                                )
                            }
                        }

                        JoinVaultResult.InvalidVaultKey -> {
                            _uiState.update { it.copy(isBusy = false, phraseError = SyncPhraseError.WRONG_PHRASE) }
                        }

                        JoinVaultResult.VaultNotFound -> {
                            _uiState.update { it.copy(isBusy = false, phraseError = SyncPhraseError.VAULT_NOT_FOUND) }
                        }

                        JoinVaultResult.Cancelled -> onCancelRestore()

                        is JoinVaultResult.ProbeFailed,
                        is JoinVaultResult.Failed -> {
                            _uiState.update { it.copy(isBusy = false, phraseError = SyncPhraseError.JOIN_FAILED) }
                        }
                    }
                    completed = true
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                _uiState.update { it.copy(isBusy = false, phraseError = SyncPhraseError.JOIN_FAILED) }
                completed = true
            } finally {
                keyCopy.fill(0)
                if (!completed) {
                    _uiState.update { it.copy(isBusy = false) }
                }
            }
        }
    }

    fun onCancelRestore() {
        clearVerifiedVaultKey()
        clearPendingOAuthState()
        remotePointer = null
        _uiState.update {
            it.copy(
                isBusy = false,
                step = SyncRecoveryPhraseStep.RESTORE_SERVER,
                authStage = if (oauthClient != null) WebDavAuthStage.URL_ONLY else WebDavAuthStage.BASIC_CREDENTIALS,
                showBasicFallbackHint = false,
                oauthAwaitingCallback = false,
                pendingBrowserAuthUrl = null,
                phraseInput = "",
                suggestions = emptyList(),
                wordCount = 0,
                liveValidation = null,
                phraseError = null,
                setupError = null
            )
        }
    }

    private suspend fun startBrowserAuthForRestore(
        client: WebDavOAuthClient,
        metadata: WebDavOAuthServerMetadata,
        trimmedUrl: String,
        host: String
    ) {
        val request = client.startAuthorization(
            metadata = metadata,
            requestedBaseUrl = trimmedUrl,
            redirectUri = oauthRedirectUri,
            clientName = deviceDisplayName
        )
        oauthSessionBus?.registerPendingRequest(oauthOwnerId, request)
        lastBrowserAuthUrl = request.authorizationUrl
        _uiState.update {
            it.copy(
                isBusy = false,
                authStage = WebDavAuthStage.OAUTH_PENDING,
                connectedHost = host,
                oauthAwaitingCallback = true,
                pendingBrowserAuthUrl = request.authorizationUrl,
                browserLaunchNonce = it.browserLaunchNonce + 1,
                setupError = null,
                phraseError = null
            )
        }
    }

    private suspend fun handleOAuthCallback() {
        val client = oauthClient ?: return
        val consumed = oauthSessionBus?.consumeForOwner(oauthOwnerId) ?: return
        val (request, callback) = consumed
        lastBrowserAuthUrl = null
        _uiState.update { it.copy(isBusy = true, oauthAwaitingCallback = false, setupError = null, phraseError = null) }

        var completed = false
        try {
            val tokenResult = request.use { activeReq -> client.exchangeCode(activeReq, callback) }
            when (tokenResult) {
                is WebDavOAuthTokenResult.Success -> {
                    val creds = tokenResult.credentials
                    val host = runCatching { URI(creds.baseUrl).host }.getOrNull().orEmpty()
                    clearActiveOAuthCredentials()
                    activeOAuthCredentials = creds
                    _uiState.update { it.copy(baseUrl = creds.baseUrl, connectedHost = host) }
                    if (!probeRestorePointer(creds, host)) {
                        client.revokeGrant(creds)
                        clearActiveOAuthCredentials()
                    }
                }

                is WebDavOAuthTokenResult.Failure -> {
                    _uiState.update {
                        it.copy(
                            isBusy = false,
                            authStage = WebDavAuthStage.OAUTH_PENDING,
                            setupError = tokenResult.kind.toSetupError()
                        )
                    }
                }
            }
            completed = true
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            _uiState.update { it.copy(isBusy = false, setupError = SyncSetupError.OAUTH_FAILED) }
            completed = true
        } finally {
            if (!completed) _uiState.update { it.copy(isBusy = false) }
        }
    }

    private suspend fun probeRestorePointer(creds: SyncWebDavCredentials, host: String): Boolean {
        val storage = storageFactory(creds)
        when (val probe = storage.probe()) {
            is SyncProbeResult.Failure -> {
                _uiState.update { it.copy(isBusy = false, setupError = probe.reason.toSetupError()) }
                return false
            }

            is SyncProbeResult.Success -> Unit
        }
        val pointerBytes = try {
            storage.get(SyncStoragePaths.VAULT_POINTER_PATH)
        } catch (_: IOException) {
            _uiState.update { it.copy(isBusy = false, setupError = SyncSetupError.NETWORK_ERROR) }
            return false
        }
        if (pointerBytes == null) {
            _uiState.update { it.copy(isBusy = false, phraseError = SyncPhraseError.VAULT_NOT_FOUND) }
            return false
        }
        val pointer = try {
            SyncVaultPointer.fromCanonicalBytes(pointerBytes)
        } catch (_: IllegalArgumentException) {
            _uiState.update { it.copy(isBusy = false, phraseError = SyncPhraseError.VAULT_NOT_FOUND) }
            return false
        }
        remotePointer = pointer
        _uiState.update {
            it.copy(
                isBusy = false,
                step = SyncRecoveryPhraseStep.RESTORE_PHRASE,
                connectedHost = host,
                targetVaultIdPrefix = pointer.vaultId.take(8),
                setupError = null,
                phraseError = null
            )
        }
        return true
    }

    private fun clearActiveOAuthCredentials() {
        activeOAuthCredentials?.close()
        activeOAuthCredentials = null
    }

    private fun clearPendingOAuthState() {
        clearActiveOAuthCredentials()
        discoveredOAuth = null
        lastBrowserAuthUrl = null
        oauthSessionBus?.clearOwner(oauthOwnerId)
    }

    private fun loadWordsOnDemand() {
        wordsJob?.cancel()
        _uiState.update { it.copy(isLoadingWords = true, wordsLoadError = false, words = emptyList()) }
        wordsJob = viewModelScope.launch {
            val derivedWords = withContext(ioDispatcher) {
                try {
                    keyManager?.withBundle { bundle ->
                        val keyCopy = bundle.vaultKeyCopy()
                        try {
                            Bip39Codec.encode(keyCopy)
                        } finally {
                            keyCopy.fill(0)
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                }
            }
            if (derivedWords.isNullOrEmpty()) {
                _uiState.update { it.copy(isLoadingWords = false, wordsLoadError = true, words = emptyList()) }
            } else {
                _uiState.update { it.copy(isLoadingWords = false, wordsLoadError = false, words = derivedWords) }
            }
        }
    }

    private fun clearVerifiedVaultKey() {
        verifiedVaultKey?.fill(0)
        verifiedVaultKey = null
    }

    public override fun onCleared() {
        wordsJob?.cancel()
        wordsJob = null
        clearVerifiedVaultKey()
        clearPendingOAuthState()
        remotePointer = null
        _uiState.value = SyncRecoveryPhraseUiState()
    }

    companion object {
        private fun defaultQuizIndices(): List<Int> = (0 until Bip39Codec.WORD_COUNT)
            .shuffled(Random.Default)
            .take(3)
            .sorted()

        fun factory(
            initialMode: SyncRecoveryPhraseMode,
            keyManager: SyncKeyManager?,
            preferencesStore: SyncPreferencesStore,
            storageFactory: (SyncWebDavCredentials) -> SyncStorage,
            syncEngine: SyncEngine?,
            syncScheduler: SyncScheduler?,
            hasExistingUserData: suspend () -> Boolean,
            oauthClient: WebDavOAuthClient? = null,
            oauthSessionBus: WebDavOAuthSessionBus? = null,
            oauthRedirectUri: String = SyncSetupViewModel.DEFAULT_OAUTH_REDIRECT_URI,
            deviceDisplayName: String = "Android"
        ): ViewModelProvider.Factory = viewModelFactory {
            initializer {
                SyncRecoveryPhraseViewModel(
                    initialMode = initialMode,
                    keyManager = keyManager,
                    preferencesStore = preferencesStore,
                    storageFactory = storageFactory,
                    syncEngine = syncEngine,
                    syncScheduler = syncScheduler,
                    hasExistingUserData = hasExistingUserData,
                    oauthClient = oauthClient,
                    oauthSessionBus = oauthSessionBus,
                    oauthRedirectUri = oauthRedirectUri,
                    deviceDisplayName = deviceDisplayName
                )
            }
        }
    }
}
