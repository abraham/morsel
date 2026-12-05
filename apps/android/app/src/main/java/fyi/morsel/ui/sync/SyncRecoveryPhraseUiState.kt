package fyi.morsel.ui.sync

import fyi.morsel.data.sync.Bip39ValidationResult
import fyi.morsel.data.sync.SyncJoinMode
import fyi.morsel.navigation.SyncRecoveryPhraseMode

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
    val isLoadingWords: Boolean = false,
    val wordsLoadError: Boolean = false,
    val words: List<String> = emptyList(),
    val quizIndices: List<Int> = emptyList(), // 0-based indices of the 3 words to verify
    val quizAnswers: List<String> = listOf("", "", ""),
    val authStage: WebDavAuthStage = WebDavAuthStage.URL_ONLY,
    val baseUrl: String = "",
    val username: String = "",
    val passwordOrToken: String = "",
    val passwordVisible: Boolean = false,
    val showBasicFallbackHint: Boolean = false,
    val oauthAwaitingCallback: Boolean = false,
    val pendingBrowserAuthUrl: String? = null,
    val browserLaunchNonce: Int = 0,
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
