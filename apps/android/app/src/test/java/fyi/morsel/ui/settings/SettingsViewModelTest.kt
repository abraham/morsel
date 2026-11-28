package fyi.morsel.ui.settings

import fyi.morsel.data.MutableClock
import fyi.morsel.data.RecordingTransactionRunner
import fyi.morsel.data.ai.AiPreferences
import fyi.morsel.data.ai.GemmaModelArtifact
import fyi.morsel.data.ai.GemmaModelDownloader
import fyi.morsel.data.ai.InMemoryAiPreferencesStore
import fyi.morsel.data.ai.ModelDownloadClient
import fyi.morsel.data.ai.ModelDownloadError
import fyi.morsel.data.ai.ModelDownloadState
import fyi.morsel.data.ai.NpuCapability
import fyi.morsel.data.ai.NpuCapabilityDetector
import fyi.morsel.data.ai.NpuVendor
import fyi.morsel.data.ai.SystemDownloadProgress
import fyi.morsel.data.ai.SystemDownloadStatus
import fyi.morsel.data.ai.UnsupportedReason
import fyi.morsel.data.autocomplete.InMemoryAutocompletePreferencesStore
import fyi.morsel.data.balance.FakeMealBalanceDao
import fyi.morsel.data.balance.InMemoryMealBalancePreferencesStore
import fyi.morsel.data.balance.MealBalanceOverrideRepository
import fyi.morsel.data.balance.PlateCategory
import fyi.morsel.data.notifications.InMemoryMealReminderStore
import fyi.morsel.data.notifications.MealReminderSlot
import fyi.morsel.data.signals.InMemorySignalsPreferencesStore
import fyi.morsel.ui.MainDispatcherRule
import java.io.File
import java.security.MessageDigest
import java.time.Instant
import java.time.ZoneOffset
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class SettingsViewModelTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun reminderCountNotificationPermissionAndUnsupportedNpu_updateUiState() = runTest {
        val reminderStore = InMemoryMealReminderStore()
        reminderStore.setEnabled(MealReminderSlot.BREAKFAST, true)
        reminderStore.setEnabled(MealReminderSlot.DINNER, true)
        val signalsStore = InMemorySignalsPreferencesStore()
        val autocompleteStore = InMemoryAutocompletePreferencesStore()
        val balancePrefsStore = InMemoryMealBalancePreferencesStore()
        val clock = MutableClock(Instant.parse("2026-11-23T12:00:00Z"), ZoneOffset.UTC)
        val overrideRepo = MealBalanceOverrideRepository(FakeMealBalanceDao(), RecordingTransactionRunner(), clock)

        val viewModel = SettingsViewModel(
            mealReminderStore = reminderStore,
            aiPreferencesStore = InMemoryAiPreferencesStore(),
            npuCapabilityDetector = object : NpuCapabilityDetector {
                override suspend fun detect(): NpuCapability =
                    NpuCapability.Unsupported(socModel = "Tensor G4", reason = UnsupportedReason.UNSUPPORTED_SOC)
            },
            downloader = null,
            initialNotificationsAllowed = false,
            signalsPreferencesStore = signalsStore,
            autocompletePreferencesStore = autocompleteStore,
            mealBalancePreferencesStore = balancePrefsStore,
            mealBalanceOverrideRepository = overrideRepo
        )
        val collector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            viewModel.uiState.collect {}
        }
        advanceUntilIdle()

        assertEquals(2, viewModel.uiState.value.enabledReminderCount)
        assertTrue(viewModel.uiState.value.notificationsBlocked)
        assertEquals(SettingsAiStatus.Unavailable, viewModel.uiState.value.aiStatus)
        assertTrue(viewModel.uiState.value.signalsActionCollectionEnabled)
        assertTrue(viewModel.uiState.value.bundledFoodSuggestionsEnabled)
        assertTrue(viewModel.uiState.value.mealBalanceHighlightsEnabled)
        assertEquals(0, viewModel.uiState.value.personalPlateRuleCount)

        autocompleteStore.setBundledCatalogEnabled(false)
        balancePrefsStore.setHighlightsEnabled(false)
        overrideRepo.savePhraseOverride("Sourdough toast", listOf(PlateCategory.WHOLE_GRAINS))
        advanceUntilIdle()
        assertFalse(viewModel.uiState.value.bundledFoodSuggestionsEnabled)
        assertFalse(viewModel.uiState.value.mealBalanceHighlightsEnabled)
        assertEquals(1, viewModel.uiState.value.personalPlateRuleCount)

        signalsStore.setActionCollectionEnabled(false)
        advanceUntilIdle()
        assertFalse(viewModel.uiState.value.signalsActionCollectionEnabled)

        viewModel.onNotificationsAllowedChanged(true)
        assertFalse(viewModel.uiState.value.notificationsBlocked)

        collector.cancel()
    }

    @Test
    fun supportedNpuWithInstalledModel_refreshesStateAndReflectsAutoDescribeToggle() = runTest {
        val payload = "installed-gemma-weights".encodeToByteArray()
        val artifact = GemmaModelArtifact(
            id = "test-tensor-g5",
            displayName = "Gemma 4 E2B",
            version = "test",
            license = "Apache-2.0",
            downloadUrl = "https://huggingface.co/litert-community/gemma-4-E2B-it-litert-lm/resolve/abc/test.litertlm",
            fileName = "test.litertlm",
            expectedSizeBytes = payload.size.toLong(),
            sha256Hex = sha256Hex(payload),
            backendKind = NpuVendor.GOOGLE_TENSOR
        )
        val capability = NpuCapability.Supported(
            vendor = NpuVendor.GOOGLE_TENSOR,
            socModel = "Tensor G5",
            displayName = "Google Tensor G5 NPU",
            artifactId = artifact.id
        )
        val modelsDir = tempFolder.newFolder("ai_models")
        File(modelsDir, artifact.fileName).writeBytes(payload)
        val aiPrefs = InMemoryAiPreferencesStore(
            AiPreferences(autoDescribePhotos = true, installedArtifactId = artifact.id)
        )
        val downloader = GemmaModelDownloader(
            modelsDirectory = lazyOf(modelsDir),
            cacheDirectory = lazyOf(tempFolder.newFolder("ai_cache")),
            preferencesStore = aiPrefs,
            downloadClient = NoOpDownloadClient,
            isMeteredNetwork = { false },
            ioDispatcher = mainDispatcherRule.dispatcher
        )

        val viewModel = SettingsViewModel(
            mealReminderStore = InMemoryMealReminderStore(),
            aiPreferencesStore = aiPrefs,
            npuCapabilityDetector = object : NpuCapabilityDetector {
                override suspend fun detect(): NpuCapability = capability
            },
            downloader = downloader,
            initialNotificationsAllowed = true,
            artifactResolver = { artifact }
        )
        val collector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            viewModel.uiState.collect {}
        }
        advanceUntilIdle()

        assertEquals(SettingsAiStatus.ReadyAuto, viewModel.uiState.value.aiStatus)

        aiPrefs.setAutoDescribePhotos(false)
        advanceUntilIdle()
        assertEquals(SettingsAiStatus.ReadyManual, viewModel.uiState.value.aiStatus)

        collector.cancel()
    }

    @Test
    fun resolveAiStatus_mapsEveryCapabilityAndDownloadState() {
        val supported = NpuCapability.Supported(
            vendor = NpuVendor.GOOGLE_TENSOR,
            socModel = "Tensor G5",
            displayName = "Tensor G5",
            artifactId = "test"
        )
        val unsupported = NpuCapability.Unsupported(socModel = null, reason = UnsupportedReason.UNSUPPORTED_SOC)
        val autoPrefs = AiPreferences(autoDescribePhotos = true)
        val manualPrefs = AiPreferences(autoDescribePhotos = false)
        val dummyFile = File("/tmp/model.litertlm")

        assertEquals(
            SettingsAiStatus.Checking,
            SettingsViewModel.resolveAiStatus(null, ModelDownloadState.Idle, autoPrefs)
        )
        assertEquals(
            SettingsAiStatus.Unavailable,
            SettingsViewModel.resolveAiStatus(unsupported, ModelDownloadState.Ready("test", dummyFile), autoPrefs)
        )
        assertEquals(
            SettingsAiStatus.NotDownloaded,
            SettingsViewModel.resolveAiStatus(supported, ModelDownloadState.Idle, autoPrefs)
        )
        assertEquals(
            SettingsAiStatus.NotDownloaded,
            SettingsViewModel.resolveAiStatus(
                supported,
                ModelDownloadState.Failed(artifactId = "test", error = ModelDownloadError.NETWORK_ERROR),
                autoPrefs
            )
        )
        assertEquals(
            SettingsAiStatus.Downloading(64),
            SettingsViewModel.resolveAiStatus(
                supported,
                ModelDownloadState.Downloading(artifactId = "test", downloadedBytes = 64, totalBytes = 100),
                autoPrefs
            )
        )
        assertEquals(
            SettingsAiStatus.Verifying,
            SettingsViewModel.resolveAiStatus(supported, ModelDownloadState.Verifying("test"), autoPrefs)
        )
        assertEquals(
            SettingsAiStatus.ReadyAuto,
            SettingsViewModel.resolveAiStatus(supported, ModelDownloadState.Ready("test", dummyFile), autoPrefs)
        )
        assertEquals(
            SettingsAiStatus.ReadyManual,
            SettingsViewModel.resolveAiStatus(supported, ModelDownloadState.Ready("test", dummyFile), manualPrefs)
        )
    }

    private object NoOpDownloadClient : ModelDownloadClient {
        override fun enqueue(
            artifact: GemmaModelArtifact,
            destinationRelativePath: String,
            allowMetered: Boolean
        ): Long = 0L

        override fun query(downloadId: Long): SystemDownloadProgress = SystemDownloadProgress(
            downloadId = downloadId,
            status = SystemDownloadStatus.NOT_FOUND,
            downloadedBytes = 0L,
            totalBytes = 0L
        )

        override fun remove(downloadId: Long) = Unit
    }

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}
