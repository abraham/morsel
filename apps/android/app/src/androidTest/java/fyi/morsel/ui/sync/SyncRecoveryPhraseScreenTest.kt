package fyi.morsel.ui.sync

import android.content.ClipDescription
import android.content.ClipboardManager
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.platform.InterceptPlatformTextInput
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import fyi.morsel.data.sync.Bip39Codec
import fyi.morsel.navigation.SyncRecoveryPhraseMode
import fyi.morsel.ui.recovery.StorageRecoveryScreen
import fyi.morsel.ui.theme.MorselTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SyncRecoveryPhraseScreenTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Before
    fun setUp() {
        composeRule.enableAccessibilityChecks()
    }

    @OptIn(ExperimentalComposeUiApi::class)
    @Test
    fun recoveryPhraseScreen_enforcesFlagSecureIncognitoInputAndWrongPhraseRejection() {
        val sampleWords = Bip39Codec.encode(ByteArray(32) { (it + 1).toByte() })
        var mounted by mutableStateOf(true)
        var capturedImeOptions: Int? = null
        var state by mutableStateOf(
            SyncRecoveryPhraseUiState(
                mode = SyncRecoveryPhraseMode.VIEW_BACKUP,
                step = SyncRecoveryPhraseStep.VIEW_WORDS,
                words = sampleWords
            )
        )

        composeRule.setContent {
            MorselTheme(dynamicColor = false) {
                InterceptPlatformTextInput(
                    interceptor = { request, nextHandler ->
                        capturedImeOptions = EditorInfo().also { request.createInputConnection(it) }.imeOptions
                        nextHandler.startInputMethod(request)
                    }
                ) {
                    if (mounted) {
                        SyncRecoveryPhraseScreen(
                            uiState = state,
                            onStartVerify3Words = {
                                state = state.copy(
                                    step = SyncRecoveryPhraseStep.VERIFY_3_WORDS,
                                    quizIndices = listOf(0, 11, 23),
                                    quizAnswers = listOf("", "", "")
                                )
                            },
                            onQuizAnswerChanged = { slot, v ->
                                val list = state.quizAnswers.toMutableList().apply { this[slot] = v }
                                state = state.copy(quizAnswers = list)
                            },
                            onSubmitQuiz = {},
                            onBackToViewWords = {},
                            onBaseUrlChanged = {},
                            onUsernameChanged = {},
                            onPasswordChanged = {},
                            onTogglePasswordVisibility = {},
                            onConnectServerForRestore = {},
                            onPhraseInputChanged = { state = state.copy(phraseInput = it) },
                            onSuggestionSelected = {},
                            onVerifyPhrase = { state = state.copy(phraseError = SyncPhraseError.WRONG_PHRASE) },
                            onSelectJoinMode = {},
                            onConfirmRestoreJoin = {},
                            onCancelRestore = {},
                            onDone = {},
                            onNavigateBack = {}
                        )
                    }
                }
            }
        }

        // 1. FLAG_SECURE active while SyncRecoveryPhraseScreen is mounted!
        composeRule.waitForIdle()
        var hasFlagSecure = false
        composeRule.runOnUiThread {
            hasFlagSecure = (
                composeRule.activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE
                ) != 0
        }
        assertTrue("Expected FLAG_SECURE on SyncRecoveryPhraseScreen", hasFlagSecure)

        // 2. Viewer shows warning and 24-word numbered grid.
        composeRule.onNodeWithText(
            "Anyone with these 24 words and access to your WebDAV folder can read your synced food log."
        ).assertIsDisplayed()
        composeRule.onNodeWithText("1.").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("24.").performScrollTo().assertIsDisplayed()

        val copyButton = composeRule.onNodeWithText("Copy recovery phrase")
        composeRule.runOnIdle { state = state.copy(words = sampleWords.dropLast(1)) }
        copyButton.performScrollTo().assertIsNotEnabled()
        composeRule.runOnIdle { state = state.copy(words = sampleWords) }
        copyButton.performClick()
        composeRule.runOnIdle {
            val clipboard = composeRule.activity.getSystemService(ClipboardManager::class.java)
            try {
                val clip = checkNotNull(clipboard.primaryClip)
                assertEquals(sampleWords.joinToString(" "), clip.getItemAt(0).text.toString())
                assertTrue(clip.description.extras?.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE) == true)
                assertEquals(SyncRecoveryPhraseStep.VIEW_WORDS, state.step)
            } finally {
                clipboard.clearPrimaryClip()
            }
        }

        // 3. Switch to Restore Phrase entry -> verify IncognitoTextInput IME flag AND wrong-phrase rejection!
        state = SyncRecoveryPhraseUiState(
            mode = SyncRecoveryPhraseMode.JOIN_OR_RESTORE,
            step = SyncRecoveryPhraseStep.RESTORE_PHRASE,
            connectedHost = "files.example.com",
            targetVaultIdPrefix = "550e8400",
            suggestions = listOf("abandon", "ability")
        )
        composeRule.onNodeWithText("24-word recovery phrase").performClick()
        composeRule.waitUntil { capturedImeOptions != null }
        assertNotEquals(
            "Expected IME_FLAG_NO_PERSONALIZED_LEARNING from IncognitoTextInput",
            0,
            capturedImeOptions!! and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        )
        composeRule.onNodeWithText("abandon").assertIsDisplayed()

        composeRule.onNodeWithText("Verify phrase").performScrollTo().performClick()
        composeRule.onNodeWithText("Recovery phrase doesn’t match this vault").assertIsDisplayed()

        // 4. Disposing SyncRecoveryPhraseScreen clears FLAG_SECURE!
        mounted = false
        composeRule.waitForIdle()
        composeRule.runOnUiThread {
            hasFlagSecure = (
                composeRule.activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE
                ) != 0
        }
        assertFalse("Expected FLAG_SECURE to be restored on disposal", hasFlagSecure)
    }

    @Test
    fun storageRecoveryScreen_offersResetAndRestoreFromSyncWhenUnrecoverable() {
        var restoreClicked = false

        composeRule.setContent {
            MorselTheme(dynamicColor = false) {
                StorageRecoveryScreen(
                    unrecoverable = true,
                    onRetry = {},
                    onReset = {},
                    onResetAndRestoreFromSync = { restoreClicked = true }
                )
            }
        }

        composeRule.onNodeWithText("Reset & restore from sync").performClick()
        composeRule.onNodeWithText("Reset local storage and restore from sync?").assertIsDisplayed()
        // Confirm button inside dialog.
        composeRule.onAllNodesWithText("Reset & restore from sync").onLast().performClick()
        assertTrue(restoreClicked)
    }
}
