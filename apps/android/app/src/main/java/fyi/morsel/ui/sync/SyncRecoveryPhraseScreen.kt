package fyi.morsel.ui.sync

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import fyi.morsel.R
import fyi.morsel.data.sync.Bip39ValidationResult
import fyi.morsel.data.sync.SyncJoinMode
import fyi.morsel.navigation.SyncRecoveryPhraseMode
import fyi.morsel.ui.common.IncognitoTextInput
import fyi.morsel.ui.common.MaxContentWidth
import fyi.morsel.ui.common.MorselDelayedLoadingIndicator
import fyi.morsel.ui.common.MorselLoadErrorState
import fyi.morsel.ui.common.SecureScreenEffect
import fyi.morsel.ui.common.morselScaffoldWindowInsets

@Composable
fun SyncRecoveryPhraseScreen(
    uiState: SyncRecoveryPhraseUiState,
    onStartVerify3Words: () -> Unit,
    onQuizAnswerChanged: (Int, String) -> Unit,
    onSubmitQuiz: () -> Unit,
    onBackToViewWords: () -> Unit,
    onBaseUrlChanged: (String) -> Unit,
    onUsernameChanged: (String) -> Unit,
    onPasswordChanged: (String) -> Unit,
    onTogglePasswordVisibility: () -> Unit,
    onConnectServerForRestore: () -> Unit,
    onPhraseInputChanged: (String) -> Unit,
    onSuggestionSelected: (String) -> Unit,
    onVerifyPhrase: () -> Unit,
    onSelectJoinMode: (SyncJoinMode) -> Unit,
    onConfirmRestoreJoin: () -> Unit,
    onCancelRestore: () -> Unit,
    onDone: () -> Unit,
    onNavigateBack: () -> Unit,
    modifier: Modifier = Modifier,
    onRetryLoadWords: () -> Unit = {},
    onContinueWithUrlForRestore: () -> Unit = onConnectServerForRestore,
    onOpenBrowserAgainForRestore: () -> Unit = {},
    onUsePasswordInstead: () -> Unit = {}
) {
    // Section 8.2: MUST enable FLAG_SECURE while mounted and restore prior window flags on disposal.
    SecureScreenEffect()

    Scaffold(
        modifier = modifier.fillMaxSize(),
        contentWindowInsets = morselScaffoldWindowInsets(),
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = stringResource(
                            if (uiState.mode == SyncRecoveryPhraseMode.VIEW_BACKUP) {
                                R.string.sync_phrase_view_title
                            } else {
                                R.string.sync_phrase_restore_title
                            }
                        ),
                        style = MaterialTheme.typography.titleLarge
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.action_navigate_back)
                        )
                    }
                }
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = MaxContentWidth),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                when (uiState.step) {
                    SyncRecoveryPhraseStep.VIEW_WORDS -> when {
                        uiState.isLoadingWords -> MorselDelayedLoadingIndicator()

                        uiState.wordsLoadError -> MorselLoadErrorState(onRetry = onRetryLoadWords)

                        else -> ViewWordsContent(
                            words = uiState.words,
                            onStartVerify3Words = onStartVerify3Words,
                            onDone = onDone
                        )
                    }

                    SyncRecoveryPhraseStep.VERIFY_3_WORDS -> Verify3WordsContent(
                        uiState = uiState,
                        onQuizAnswerChanged = onQuizAnswerChanged,
                        onSubmitQuiz = onSubmitQuiz,
                        onBackToViewWords = onBackToViewWords
                    )

                    SyncRecoveryPhraseStep.VERIFIED -> VerifiedBackupContent(onDone = onDone)

                    SyncRecoveryPhraseStep.RESTORE_SERVER -> RestoreServerContent(
                        uiState = uiState,
                        onBaseUrlChanged = onBaseUrlChanged,
                        onUsernameChanged = onUsernameChanged,
                        onPasswordChanged = onPasswordChanged,
                        onTogglePasswordVisibility = onTogglePasswordVisibility,
                        onContinueWithUrlForRestore = onContinueWithUrlForRestore,
                        onOpenBrowserAgainForRestore = onOpenBrowserAgainForRestore,
                        onUsePasswordInstead = onUsePasswordInstead,
                        onConnectServerForRestore = onConnectServerForRestore
                    )

                    SyncRecoveryPhraseStep.RESTORE_PHRASE -> RestorePhraseEntryContent(
                        uiState = uiState,
                        onPhraseInputChanged = onPhraseInputChanged,
                        onSuggestionSelected = onSuggestionSelected,
                        onVerifyPhrase = onVerifyPhrase,
                        onBackToServer = onCancelRestore
                    )

                    SyncRecoveryPhraseStep.RESTORE_CONFIRM -> RestoreConfirmContent(
                        uiState = uiState,
                        onSelectJoinMode = onSelectJoinMode,
                        onConfirmRestoreJoin = onConfirmRestoreJoin,
                        onCancelRestore = onCancelRestore
                    )

                    SyncRecoveryPhraseStep.RESTORED -> Unit
                }
            }
        }
    }
}

@Composable
private fun ViewWordsContent(words: List<String>, onStartVerify3Words: () -> Unit, onDone: () -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
    ) {
        Text(
            text = stringResource(R.string.sync_phrase_warning),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(16.dp)
        )
    }

    // 2-column grid of 24 numbered tabular-numeral cards (Section 3.2 & 8.2).
    val half = (words.size + 1) / 2
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        for (row in 0 until half) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                WordCard(
                    number = row + 1,
                    word = words[row],
                    modifier = Modifier.weight(1f)
                )
                val rightIndex = row + half
                if (rightIndex < words.size) {
                    WordCard(
                        number = rightIndex + 1,
                        word = words[rightIndex],
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }
    }

    Button(
        onClick = onStartVerify3Words,
        enabled = words.size == 24,
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 48.dp)
    ) {
        Text(text = stringResource(R.string.sync_phrase_verify_3_words_action))
    }

    TextButton(
        onClick = onDone,
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 48.dp)
    ) {
        Text(text = stringResource(R.string.sync_setup_done_action))
    }
}

@Composable
private fun WordCard(number: Int, word: String, modifier: Modifier = Modifier) {
    Card(
        modifier = modifier,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "$number.",
                style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = word,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface
            )
        }
    }
}

@Composable
private fun Verify3WordsContent(
    uiState: SyncRecoveryPhraseUiState,
    onQuizAnswerChanged: (Int, String) -> Unit,
    onSubmitQuiz: () -> Unit,
    onBackToViewWords: () -> Unit
) {
    Text(
        text = stringResource(R.string.sync_phrase_verify_instructions),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )

    IncognitoTextInput {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            uiState.quizIndices.forEachIndexed { slot, wordIndex ->
                OutlinedTextField(
                    value = uiState.quizAnswers.getOrElse(slot) { "" },
                    onValueChange = { onQuizAnswerChanged(slot, it) },
                    label = { Text(stringResource(R.string.sync_phrase_word_number_label, wordIndex + 1)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Ascii,
                        imeAction = if (slot == uiState.quizIndices.lastIndex) ImeAction.Done else ImeAction.Next
                    ),
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
    }

    uiState.phraseError?.let { PhraseErrorBanner(it) }

    Button(
        onClick = onSubmitQuiz,
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 48.dp)
    ) {
        Text(text = stringResource(R.string.sync_phrase_confirm_backup_action))
    }

    TextButton(
        onClick = onBackToViewWords,
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 48.dp)
    ) {
        Text(text = stringResource(R.string.sync_phrase_back_to_words_action))
    }
}

@Composable
private fun VerifiedBackupContent(onDone: () -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = stringResource(R.string.sync_phrase_verified_title),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = stringResource(R.string.sync_phrase_verified_body),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }

    Button(
        onClick = onDone,
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 48.dp)
    ) {
        Text(text = stringResource(R.string.sync_setup_done_action))
    }
}

@Composable
private fun RestoreServerContent(
    uiState: SyncRecoveryPhraseUiState,
    onBaseUrlChanged: (String) -> Unit,
    onUsernameChanged: (String) -> Unit,
    onPasswordChanged: (String) -> Unit,
    onTogglePasswordVisibility: () -> Unit,
    onContinueWithUrlForRestore: () -> Unit,
    onOpenBrowserAgainForRestore: () -> Unit,
    onUsePasswordInstead: () -> Unit,
    onConnectServerForRestore: () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
    ) {
        Text(
            text = stringResource(R.string.sync_phrase_restore_server_intro),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(16.dp)
        )
    }

    IncognitoTextInput {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedTextField(
                value = uiState.baseUrl,
                onValueChange = onBaseUrlChanged,
                label = { Text(stringResource(R.string.sync_setup_url_label)) },
                placeholder = { Text(stringResource(R.string.sync_setup_url_placeholder)) },
                singleLine = true,
                enabled = !uiState.isBusy,
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Uri,
                    imeAction = if (uiState.authStage == WebDavAuthStage.BASIC_CREDENTIALS) {
                        ImeAction.Next
                    } else {
                        ImeAction.Done
                    }
                ),
                modifier = Modifier.fillMaxWidth()
            )
            if (uiState.authStage == WebDavAuthStage.BASIC_CREDENTIALS) {
                if (uiState.showBasicFallbackHint) {
                    Text(
                        text = stringResource(R.string.sync_setup_basic_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                OutlinedTextField(
                    value = uiState.username,
                    onValueChange = onUsernameChanged,
                    label = { Text(stringResource(R.string.sync_setup_username_label)) },
                    singleLine = true,
                    enabled = !uiState.isBusy,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Text, imeAction = ImeAction.Next),
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = uiState.passwordOrToken,
                    onValueChange = onPasswordChanged,
                    label = { Text(stringResource(R.string.sync_setup_password_label)) },
                    singleLine = true,
                    enabled = !uiState.isBusy,
                    visualTransformation = if (uiState.passwordVisible) {
                        VisualTransformation.None
                    } else {
                        PasswordVisualTransformation()
                    },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
                    trailingIcon = {
                        IconButton(onClick = onTogglePasswordVisibility) {
                            Icon(
                                painter = painterResource(
                                    if (uiState.passwordVisible) {
                                        R.drawable.ic_visibility_off
                                    } else {
                                        R.drawable.ic_visibility
                                    }
                                ),
                                contentDescription = stringResource(
                                    if (uiState.passwordVisible) {
                                        R.string.sync_setup_hide_password_cd
                                    } else {
                                        R.string.sync_setup_show_password_cd
                                    }
                                )
                            )
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
    }

    if (uiState.authStage == WebDavAuthStage.OAUTH_PENDING) {
        OAuthWaitingCard(host = uiState.connectedHost.orEmpty())
    }

    uiState.setupError?.let { SetupErrorBannerInline(it) }
    uiState.phraseError?.let { PhraseErrorBanner(it) }

    when (uiState.authStage) {
        WebDavAuthStage.URL_ONLY -> {
            Button(
                onClick = onContinueWithUrlForRestore,
                enabled = !uiState.isBusy,
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 48.dp)
            ) {
                Text(
                    text = stringResource(
                        if (uiState.isBusy) R.string.sync_setup_checking_server else R.string.sync_pair_continue_action
                    )
                )
            }
        }

        WebDavAuthStage.OAUTH_PENDING -> {
            Button(
                onClick = onOpenBrowserAgainForRestore,
                enabled = !uiState.isBusy,
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 48.dp)
            ) {
                Text(
                    text = stringResource(
                        when {
                            uiState.isBusy -> R.string.sync_setup_oauth_completing
                            uiState.oauthAwaitingCallback -> R.string.sync_setup_oauth_open_browser_again
                            else -> R.string.sync_setup_oauth_sign_in_browser
                        }
                    )
                )
            }
            TextButton(
                onClick = onUsePasswordInstead,
                enabled = !uiState.isBusy,
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 48.dp)
            ) {
                Text(text = stringResource(R.string.sync_setup_use_password_instead))
            }
        }

        WebDavAuthStage.BASIC_CREDENTIALS -> {
            Button(
                onClick = onConnectServerForRestore,
                enabled = !uiState.isBusy,
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 48.dp)
            ) {
                Text(
                    text = stringResource(
                        if (uiState.isBusy) {
                            R.string.sync_setup_testing_connection
                        } else {
                            R.string.sync_pair_continue_action
                        }
                    )
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RestorePhraseEntryContent(
    uiState: SyncRecoveryPhraseUiState,
    onPhraseInputChanged: (String) -> Unit,
    onSuggestionSelected: (String) -> Unit,
    onVerifyPhrase: () -> Unit,
    onBackToServer: () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Text(
                text = stringResource(R.string.sync_pair_confirm_host, uiState.connectedHost.orEmpty()),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface
            )
            uiState.targetVaultIdPrefix?.let { prefix ->
                Text(
                    text = stringResource(R.string.sync_pair_confirm_vault_prefix, prefix),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }

    IncognitoTextInput {
        OutlinedTextField(
            value = uiState.phraseInput,
            onValueChange = onPhraseInputChanged,
            label = { Text(stringResource(R.string.sync_phrase_enter_24_words_label)) },
            placeholder = { Text(stringResource(R.string.sync_phrase_enter_24_words_placeholder)) },
            minLines = 3,
            enabled = !uiState.isBusy,
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Ascii,
                imeAction = ImeAction.Done
            ),
            modifier = Modifier.fillMaxWidth()
        )
    }

    if (uiState.suggestions.isNotEmpty()) {
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            for (word in uiState.suggestions) {
                SuggestionChip(
                    onClick = { onSuggestionSelected(word) },
                    label = { Text(word) }
                )
            }
        }
    }

    val statusText = when (uiState.liveValidation) {
        Bip39ValidationResult.Valid -> stringResource(R.string.sync_phrase_checksum_valid)

        is Bip39ValidationResult.InvalidChecksum -> stringResource(R.string.sync_phrase_error_invalid_checksum)

        is Bip39ValidationResult.UnknownWords -> stringResource(R.string.sync_phrase_error_unknown_word)

        is Bip39ValidationResult.InvalidWordCount,
        null -> stringResource(R.string.sync_phrase_word_count_progress, uiState.wordCount)
    }
    val statusIsError = uiState.liveValidation is Bip39ValidationResult.InvalidChecksum ||
        uiState.liveValidation is Bip39ValidationResult.UnknownWords
    Text(
        text = statusText,
        style = MaterialTheme.typography.bodySmall,
        color = if (statusIsError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
    )

    uiState.phraseError?.let { PhraseErrorBanner(it) }

    Button(
        onClick = onVerifyPhrase,
        enabled = !uiState.isBusy,
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 48.dp)
    ) {
        Text(
            text = stringResource(
                if (uiState.isBusy) R.string.sync_pair_verifying else R.string.sync_phrase_verify_phrase_action
            )
        )
    }

    TextButton(
        onClick = onBackToServer,
        enabled = !uiState.isBusy,
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 48.dp)
    ) {
        Text(text = stringResource(R.string.sync_setup_change_server))
    }
}

@Composable
private fun RestoreConfirmContent(
    uiState: SyncRecoveryPhraseUiState,
    onSelectJoinMode: (SyncJoinMode) -> Unit,
    onConfirmRestoreJoin: () -> Unit,
    onCancelRestore: () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(
                text = stringResource(R.string.sync_pair_confirm_title),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = stringResource(R.string.sync_pair_confirm_host, uiState.connectedHost.orEmpty()),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            uiState.targetVaultIdPrefix?.let { prefix ->
                Text(
                    text = stringResource(R.string.sync_pair_confirm_vault_prefix, prefix),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }

    if (uiState.hasExistingLocalData) {
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = stringResource(R.string.sync_pair_join_existing_data_heading),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface
                )
                PhraseJoinOptionRow(
                    title = stringResource(R.string.sync_pair_join_merge_title),
                    summary = stringResource(R.string.sync_pair_join_merge_summary),
                    selected = uiState.selectedJoinMode == SyncJoinMode.MERGE,
                    onClick = { onSelectJoinMode(SyncJoinMode.MERGE) }
                )
                PhraseJoinOptionRow(
                    title = stringResource(R.string.sync_pair_join_replace_title),
                    summary = stringResource(R.string.sync_pair_join_replace_summary),
                    selected = uiState.selectedJoinMode == SyncJoinMode.REPLACE,
                    onClick = { onSelectJoinMode(SyncJoinMode.REPLACE) }
                )
            }
        }
    }

    uiState.phraseError?.let { PhraseErrorBanner(it) }

    Button(
        onClick = onConfirmRestoreJoin,
        enabled = !uiState.isBusy,
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 48.dp)
    ) {
        Text(
            text = stringResource(
                if (uiState.isBusy) R.string.sync_pair_joining else R.string.sync_pair_join_action
            )
        )
    }

    OutlinedButton(
        onClick = onCancelRestore,
        enabled = !uiState.isBusy,
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 48.dp)
    ) {
        Text(text = stringResource(R.string.action_cancel))
    }
}

@Composable
private fun PhraseJoinOptionRow(title: String, summary: String, selected: Boolean, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 48.dp)
            .clickable(role = Role.RadioButton, onClick = onClick)
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        RadioButton(selected = selected, onClick = null)
        Column(modifier = Modifier.weight(1f)) {
            Text(text = title, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface)
            Text(
                text = summary,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun PhraseErrorBanner(error: SyncPhraseError) {
    val message = stringResource(
        when (error) {
            SyncPhraseError.QUIZ_MISMATCH -> R.string.sync_phrase_error_quiz_mismatch
            SyncPhraseError.INVALID_WORD_COUNT -> R.string.sync_phrase_error_invalid_word_count
            SyncPhraseError.UNKNOWN_WORD -> R.string.sync_phrase_error_unknown_word
            SyncPhraseError.INVALID_CHECKSUM -> R.string.sync_phrase_error_invalid_checksum
            SyncPhraseError.WRONG_PHRASE -> R.string.sync_phrase_error_wrong_phrase
            SyncPhraseError.VAULT_NOT_FOUND -> R.string.sync_pair_error_vault_not_found
            SyncPhraseError.JOIN_FAILED -> R.string.sync_pair_error_join_failed
        }
    )
    Text(
        text = message,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.error,
        modifier = Modifier
            .fillMaxWidth()
            .semantics { liveRegion = LiveRegionMode.Polite }
    )
}

@Composable
private fun SetupErrorBannerInline(error: SyncSetupError) {
    Text(
        text = stringResource(error.toStringRes()),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.error,
        modifier = Modifier
            .fillMaxWidth()
            .semantics { liveRegion = LiveRegionMode.Polite }
    )
}
