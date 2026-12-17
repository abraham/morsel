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
import fyi.morsel.data.sync.Bip39ValidationResult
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
import fyi.morsel.data.sync.SyncProjector
import fyi.morsel.data.sync.SyncPublisher
import fyi.morsel.data.sync.SyncPuller
import fyi.morsel.data.sync.SyncSecretBundle
import fyi.morsel.data.sync.SyncSeeder
import fyi.morsel.data.sync.SyncStoragePaths
import fyi.morsel.data.sync.SyncVaultKeys
import fyi.morsel.data.sync.SyncVaultPointer
import fyi.morsel.data.sync.SyncWebDavCredentials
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
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class SyncRecoveryPhraseViewModelTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val testDispatcher = StandardTestDispatcher()
    private val vaultId = "550e8400-e29b-41d4-a716-446655440000"
    private val deviceId = "11111111-1111-4111-8111-111111111111"
    private val rightKey = ByteArray(32) { (it * 3 + 7).toByte() }
    private val wrongKey = ByteArray(32) { (it * 11 + 2).toByte() }

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun viewBackup_derives24WordsVerifies3WordsMarksBackedUpAndClearsOnCleared() = runTest(testDispatcher) {
        val prefs = InMemorySyncPreferencesStore()
        val keyManager = SyncKeyManager(
            WrappedKeyFile(
                file = lazyOf(File(tempFolder.root, "view.key")),
                domain = "sync-state",
                keks = InMemoryKeyEncryptionKeys()
            )
        )
        SyncWebDavCredentials.fromStrings("https://files.example.com/dav/morsel/", "abraham", "pw").use { creds ->
            SyncSecretBundle(vaultId, rightKey, deviceId, creds).use { bundle ->
                keyManager.write(bundle)
            }
        }
        val expectedWords = Bip39Codec.encode(rightKey)

        val vm = SyncRecoveryPhraseViewModel(
            initialMode = SyncRecoveryPhraseMode.VIEW_BACKUP,
            keyManager = keyManager,
            preferencesStore = prefs,
            storageFactory = { InMemorySyncStorage() },
            syncEngine = null,
            syncScheduler = null,
            quizIndexSelector = { listOf(2, 10, 21) },
            ioDispatcher = testDispatcher
        )
        advanceUntilIdle()

        assertEquals(SyncRecoveryPhraseStep.VIEW_WORDS, vm.uiState.value.step)
        assertFalse(vm.uiState.value.isLoadingWords)
        assertFalse(vm.uiState.value.wordsLoadError)
        assertEquals(expectedWords, vm.uiState.value.words)

        vm.onStartVerify3Words()
        assertEquals(SyncRecoveryPhraseStep.VERIFY_3_WORDS, vm.uiState.value.step)
        assertEquals(listOf(2, 10, 21), vm.uiState.value.quizIndices)

        // Wrong answer rejected without marking backed up.
        vm.onQuizAnswerChanged(0, "wrongword")
        vm.onQuizAnswerChanged(1, expectedWords[10])
        vm.onQuizAnswerChanged(2, expectedWords[21])
        vm.onSubmitQuiz()
        assertEquals(SyncPhraseError.QUIZ_MISMATCH, vm.uiState.value.phraseError)
        assertFalse(prefs.preferences.value.recoveryPhraseBackedUp)

        // Correct 3 words (case-insensitive / trimmed) -> verified and marked backed up!
        vm.onQuizAnswerChanged(0, "  ${expectedWords[2].uppercase()} ")
        vm.onSubmitQuiz()
        advanceUntilIdle()
        assertEquals(SyncRecoveryPhraseStep.VERIFIED, vm.uiState.value.step)
        assertTrue(prefs.preferences.value.recoveryPhraseBackedUp)
        assertTrue(vm.uiState.value.words.isEmpty())

        vm.onCleared()
        assertEquals(SyncRecoveryPhraseUiState(), vm.uiState.value)
    }

    @Test
    fun restoreFlow_suggestsWordsRejectsBadChecksumAndWrongPhraseFailsClosedThenRestores() = runTest(testDispatcher) {
        val storage = InMemorySyncStorage()
        SyncVaultKeys.derive(vaultId, rightKey).use { keys ->
            val pointer = SyncVaultPointer(vaultId = vaultId, mac = keys.computeVaultPointerMac())
            storage.put(SyncStoragePaths.VAULT_POINTER_PATH, pointer.toCanonicalBytes())
        }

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
                file = lazyOf(File(tempFolder.root, "restore.key")),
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
            deviceDisplayNameProvider = { "Restored Phone" },
            clock = clock,
            ioDispatcher = testDispatcher
        )

        val vm = SyncRecoveryPhraseViewModel(
            initialMode = SyncRecoveryPhraseMode.JOIN_OR_RESTORE,
            keyManager = keyManager,
            preferencesStore = prefs,
            storageFactory = { storage },
            syncEngine = engine,
            syncScheduler = null,
            hasExistingUserData = { false }
        )

        // Step 1: Connect to server.
        vm.onBaseUrlChanged("https://files.example.com/dav/morsel/")
        vm.onUsernameChanged("abraham")
        vm.onPasswordChanged("app-token")
        vm.onConnectServerForRestore()
        advanceUntilIdle()
        assertEquals(SyncRecoveryPhraseStep.RESTORE_PHRASE, vm.uiState.value.step)

        // Live BIP-39 prefix suggestions work.
        vm.onPhraseInputChanged("aba")
        assertTrue(vm.uiState.value.suggestions.contains("abandon"))
        vm.onSuggestionSelected("abandon")
        assertEquals("abandon ", vm.uiState.value.phraseInput)

        // Wrong checksum rejected cleanly without creating keys.
        val rightWords = Bip39Codec.encode(rightKey).toMutableList()
        val badChecksumWords = rightWords.toMutableList().apply {
            this[23] = if (this[23] == "abandon") "ability" else "abandon"
        }
        vm.onPhraseInputChanged(badChecksumWords.joinToString(" "))
        assertEquals(Bip39ValidationResult.InvalidChecksum, vm.uiState.value.liveValidation)
        vm.onVerifyPhrase()
        assertEquals(SyncPhraseError.INVALID_CHECKSUM, vm.uiState.value.phraseError)
        assertFalse(keyManager.hasBundle())

        // Valid checksum but WRONG vault key -> fails closed via pointer MAC check without creating keys!
        vm.onPhraseInputChanged(Bip39Codec.encodeToPhrase(wrongKey))
        assertEquals(Bip39ValidationResult.Valid, vm.uiState.value.liveValidation)
        vm.onVerifyPhrase()
        assertEquals(SyncPhraseError.WRONG_PHRASE, vm.uiState.value.phraseError)
        assertFalse(keyManager.hasBundle())

        // Correct 24-word phrase -> advances to confirm -> joins & enables sync!
        vm.onPhraseInputChanged(Bip39Codec.encodeToPhrase(rightKey))
        vm.onVerifyPhrase()
        advanceUntilIdle()
        assertEquals(SyncRecoveryPhraseStep.RESTORE_CONFIRM, vm.uiState.value.step)
        assertEquals("", vm.uiState.value.phraseInput)

        vm.onConfirmRestoreJoin()
        advanceUntilIdle()
        assertEquals(SyncRecoveryPhraseStep.RESTORED, vm.uiState.value.step)
        assertTrue(keyManager.hasBundle())
        assertTrue(prefs.preferences.value.enabled)
    }

    @Test
    fun viewBackup_surfacesLoadErrorAndRecoversOnRetry() = runTest(testDispatcher) {
        val keyManager = SyncKeyManager(
            WrappedKeyFile(
                file = lazyOf(File(tempFolder.root, "retry.key")),
                domain = "sync-state",
                keks = InMemoryKeyEncryptionKeys()
            )
        )
        val vm = SyncRecoveryPhraseViewModel(
            initialMode = SyncRecoveryPhraseMode.VIEW_BACKUP,
            keyManager = keyManager,
            preferencesStore = InMemorySyncPreferencesStore(),
            storageFactory = { InMemorySyncStorage() },
            syncEngine = null,
            syncScheduler = null,
            ioDispatcher = testDispatcher
        )
        advanceUntilIdle()

        assertFalse(vm.uiState.value.isLoadingWords)
        assertTrue(vm.uiState.value.wordsLoadError)
        assertTrue(vm.uiState.value.words.isEmpty())

        SyncWebDavCredentials.fromStrings("https://files.example.com/dav/morsel/", "abraham", "pw").use { creds ->
            SyncSecretBundle(vaultId, rightKey, deviceId, creds).use { bundle ->
                keyManager.write(bundle)
            }
        }
        vm.onRetryLoadWords()
        advanceUntilIdle()

        assertFalse(vm.uiState.value.isLoadingWords)
        assertFalse(vm.uiState.value.wordsLoadError)
        assertEquals(Bip39Codec.encode(rightKey), vm.uiState.value.words)
    }
}
