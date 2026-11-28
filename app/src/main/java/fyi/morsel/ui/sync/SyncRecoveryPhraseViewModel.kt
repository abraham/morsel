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
import fyi.morsel.navigation.SyncRecoveryPhraseMode
import fyi.morsel.ui.sync.SyncSetupViewModel.Companion.toSetupError
import java.io.IOException
import java.net.URI
import kotlin.random.Random
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class SyncRecoveryPhraseStep {
    VIEW_WORDS,
    VERIFY_3_WORDS,
    VERIFIED,
    RESTORE_SERVER,
    RESTORE_PHRASE,
    RESTORE_CONFIRM,
    RESTORED
}

enum class SyncPhraseError {
    QUIZ_MISMATCH,
    INVALID_WORD_COUNT,
    UNKNOWN_WORD,
    INVALID_CHECKSUM,
    WRONG_PHRASE,
    VAULT_NOT_FOUND,
    JOIN_FAILED
}

data class SyncRecoveryPhraseUiState(
    val mode: SyncRecoveryPhraseMode = SyncRecoveryPhraseMode.VIEW_BACKUP,
    val step: SyncRecoveryPhraseStep = SyncRecoveryPhraseStep.VIEW_WORDS,
    val words: List<String> = emptyList(),
    val quizIndices: List<Int> = emptyList(), // 0-based indices of the 3 words to verify
    val quizAnswers: List<String> = listOf("", "", ""),
    val baseUrl: String = "",
    val username: String = "",
    val passwordOrToken: String = "",
    val passwordVisible: Boolean = false,
    val connectedHost: String? = null,
    val targetVaultIdPrefix: String? = null,
    val phraseInput: String = "",
    val wordCount: Int = 0,
    val liveValidation: Bip39ValidationResult? = null,
    val suggestions: List<String> = emptyList(),
    val hasExistingLocalData: Boolean = false,
    val selectedJoinMode: SyncJoinMode = SyncJoinMode.MERGE,
    val isBusy: Boolean = false,
    val setupError: SyncSetupError? = null,
    val phraseError: SyncPhraseError? = null
)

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
    private val quizIndexSelector: () -> List<Int> = { defaultQuizIndices() }
) : ViewModel() {

    private val _uiState = MutableStateFlow(
        SyncRecoveryPhraseUiState(
            mode = initialMode,
            step = if (initialMode == SyncRecoveryPhraseMode.VIEW_BACKUP) {
                SyncRecoveryPhraseStep.VIEW_WORDS
            } else {
                SyncRecoveryPhraseStep.RESTORE_SERVER
            }
        )
    )
    val uiState: StateFlow<SyncRecoveryPhraseUiState> = _uiState.asStateFlow()

    private var remotePointer: SyncVaultPointer? = null
    private var verifiedVaultKey: ByteArray? = null

    init {
        if (initialMode == SyncRecoveryPhraseMode.VIEW_BACKUP) {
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
        val state = _uiState.value
        if (state.quizIndices.size != state.quizAnswers.size || state.words.size != Bip39Codec.WORD_COUNT) return
        val allMatch = state.quizIndices.indices.all { slot ->
            val expected = state.words[state.quizIndices[slot]]
            state.quizAnswers[slot].trim().lowercase() == expected
        }
        if (!allMatch) {
            _uiState.update { it.copy(phraseError = SyncPhraseError.QUIZ_MISMATCH) }
            return
        }
        viewModelScope.launch {
            preferencesStore.setRecoveryPhraseBackedUp(true)
            _uiState.update {
                it.copy(
                    step = SyncRecoveryPhraseStep.VERIFIED,
                    words = emptyList(),
                    quizAnswers = listOf("", "", ""),
                    phraseError = null
                )
            }
        }
    }

    fun onBackToViewWords() {
        _uiState.update { it.copy(step = SyncRecoveryPhraseStep.VIEW_WORDS, phraseError = null) }
    }

    // ---- Phrase-based Join / Restore ----

    fun onBaseUrlChanged(value: String) {
        _uiState.update { it.copy(baseUrl = value, setupError = null, phraseError = null) }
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

    fun onConnectServerForRestore() {
        val snapshot = _uiState.value
        if (snapshot.isBusy) return
        val urlErr = SyncSetupViewModel.validateUrlInput(snapshot.baseUrl)
        if (urlErr != null) {
            _uiState.update { it.copy(setupError = urlErr) }
            return
        }
        val trimmedUrl = snapshot.baseUrl.trim()
        val host = runCatching { URI(trimmedUrl).host }.getOrNull().orEmpty()
        _uiState.update { it.copy(isBusy = true, setupError = null, phraseError = null) }

        viewModelScope.launch {
            val creds = try {
                SyncWebDavCredentials.fromStrings(trimmedUrl, snapshot.username, snapshot.passwordOrToken)
            } catch (_: IllegalArgumentException) {
                _uiState.update { it.copy(isBusy = false, setupError = SyncSetupError.INVALID_URL) }
                return@launch
            }
            creds.use { active ->
                val storage = storageFactory(active)
                when (val probe = storage.probe()) {
                    is SyncProbeResult.Failure -> {
                        _uiState.update { it.copy(isBusy = false, setupError = probe.reason.toSetupError()) }
                        return@launch
                    }

                    is SyncProbeResult.Success -> Unit
                }
                val pointerBytes = try {
                    storage.get(SyncStoragePaths.VAULT_POINTER_PATH)
                } catch (_: IOException) {
                    _uiState.update { it.copy(isBusy = false, setupError = SyncSetupError.NETWORK_ERROR) }
                    return@launch
                }
                if (pointerBytes == null) {
                    _uiState.update { it.copy(isBusy = false, phraseError = SyncPhraseError.VAULT_NOT_FOUND) }
                    return@launch
                }
                val pointer = try {
                    SyncVaultPointer.fromCanonicalBytes(pointerBytes)
                } catch (_: IllegalArgumentException) {
                    _uiState.update { it.copy(isBusy = false, phraseError = SyncPhraseError.VAULT_NOT_FOUND) }
                    return@launch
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

        _uiState.update { it.copy(isBusy = true, phraseError = null) }
        viewModelScope.launch {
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
        }
    }

    fun onSelectJoinMode(mode: SyncJoinMode) {
        _uiState.update { it.copy(selectedJoinMode = mode) }
    }

    fun onConfirmRestoreJoin() {
        val key = verifiedVaultKey ?: return
        val snapshot = _uiState.value
        if (snapshot.isBusy) return
        val engine = syncEngine
        if (engine == null) {
            _uiState.update { it.copy(phraseError = SyncPhraseError.JOIN_FAILED) }
            return
        }
        val joinMode = if (snapshot.hasExistingLocalData) snapshot.selectedJoinMode else SyncJoinMode.REPLACE
        if (joinMode == SyncJoinMode.CANCEL) {
            onCancelRestore()
            return
        }

        _uiState.update { it.copy(isBusy = true, phraseError = null) }
        viewModelScope.launch {
            val keyCopy = key.copyOf()
            try {
                SyncWebDavCredentials.fromStrings(
                    baseUrl = snapshot.baseUrl.trim(),
                    username = snapshot.username,
                    passwordOrToken = snapshot.passwordOrToken
                ).use { creds ->
                    when (engine.joinVault(creds, keyCopy, joinMode)) {
                        is JoinVaultResult.Joined -> {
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
                }
            } finally {
                keyCopy.fill(0)
            }
        }
    }

    fun onCancelRestore() {
        clearVerifiedVaultKey()
        remotePointer = null
        _uiState.update {
            it.copy(
                isBusy = false,
                step = SyncRecoveryPhraseStep.RESTORE_SERVER,
                phraseInput = "",
                suggestions = emptyList(),
                wordCount = 0,
                liveValidation = null,
                phraseError = null,
                setupError = null
            )
        }
    }

    private fun loadWordsOnDemand() {
        val derivedWords = runCatching {
            keyManager?.withBundle { bundle ->
                val keyCopy = bundle.vaultKeyCopy()
                try {
                    Bip39Codec.encode(keyCopy)
                } finally {
                    keyCopy.fill(0)
                }
            }
        }.getOrNull().orEmpty()
        _uiState.update { it.copy(words = derivedWords) }
    }

    private fun clearVerifiedVaultKey() {
        verifiedVaultKey?.fill(0)
        verifiedVaultKey = null
    }

    public override fun onCleared() {
        clearVerifiedVaultKey()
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
            hasExistingUserData: suspend () -> Boolean
        ): ViewModelProvider.Factory = viewModelFactory {
            initializer {
                SyncRecoveryPhraseViewModel(
                    initialMode = initialMode,
                    keyManager = keyManager,
                    preferencesStore = preferencesStore,
                    storageFactory = storageFactory,
                    syncEngine = syncEngine,
                    syncScheduler = syncScheduler,
                    hasExistingUserData = hasExistingUserData
                )
            }
        }
    }
}
