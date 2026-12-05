package fyi.morsel.ui.settings

import fyi.morsel.data.ai.AiPreferences
import fyi.morsel.data.ai.GemmaModelArtifact
import fyi.morsel.data.ai.GemmaModelDownloader
import fyi.morsel.data.ai.InMemoryAiPreferencesStore
import fyi.morsel.data.ai.ModelDownloadClient
import fyi.morsel.data.ai.ModelDownloadState
import fyi.morsel.data.ai.NpuCapability
import fyi.morsel.data.ai.NpuCapabilityDetector
import fyi.morsel.data.ai.NpuVendor
import fyi.morsel.data.ai.SystemDownloadProgress
import fyi.morsel.data.ai.SystemDownloadStatus
import fyi.morsel.data.ai.UnsupportedReason
import fyi.morsel.ui.MainDispatcherRule
import java.io.File
import java.security.MessageDigest
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class AiSettingsViewModelTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun unsupportedDevice_resolvesUnsupportedCapabilityWithNoArtifact() = runTest {
        val capability = NpuCapability.Unsupported(socModel = "Tensor G4", reason = UnsupportedReason.UNSUPPORTED_SOC)
        val viewModel = AiSettingsViewModel(
            npuCapabilityDetector = object : NpuCapabilityDetector {
                override suspend fun detect(): NpuCapability = capability
            },
            preferencesStore = InMemoryAiPreferencesStore(),
            downloader = null,
            computationDispatcher = mainDispatcherRule.dispatcher
        )
        val collector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            viewModel.uiState.collect {}
        }

        val state = viewModel.uiState.value
        assertFalse(state.isLoading)
        assertEquals(capability, state.capability)
        assertNull(state.artifact)

        collector.cancel()
    }

    @Test
    fun supportedDevice_handlesMeteredConfirmationDownloadAutoDescribeToggleAndDelete() = runTest {
        val payload = "tiny-gemma-test-weights".encodeToByteArray()
        val artifact = GemmaModelArtifact(
            id = "test-tensor-g5",
            displayName = "Gemma 4 E2B (Multimodal)",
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
        val prefs = InMemoryAiPreferencesStore(AiPreferences(wifiOnlyDownload = true, autoDescribePhotos = true))
        var metered = true
        val downloader = GemmaModelDownloader(
            modelsDirectory = lazyOf(modelsDir),
            cacheDirectory = lazyOf(tempFolder.newFolder("ai_cache")),
            preferencesStore = prefs,
            downloadClient = object : ModelDownloadClient {
                override fun enqueue(
                    artifact: GemmaModelArtifact,
                    destinationRelativePath: String,
                    allowMetered: Boolean
                ): Long {
                    File(modelsDir, "${artifact.fileName}.part").writeBytes(payload)
                    return 42L
                }

                override fun query(downloadId: Long): SystemDownloadProgress = SystemDownloadProgress(
                    downloadId = downloadId,
                    status = SystemDownloadStatus.SUCCESSFUL,
                    downloadedBytes = payload.size.toLong(),
                    totalBytes = payload.size.toLong()
                )

                override fun remove(downloadId: Long) = Unit
            },
            isMeteredNetwork = { metered },
            availableSpaceBytes = { 10L * 1024L * 1024L * 1024L },
            ioDispatcher = mainDispatcherRule.dispatcher,
            pollIntervalMs = 0L
        )
        val viewModel = AiSettingsViewModel(
            npuCapabilityDetector = object : NpuCapabilityDetector {
                override suspend fun detect(): NpuCapability = capability
            },
            preferencesStore = prefs,
            downloader = downloader,
            downloadScope = this,
            artifactResolver = { artifact },
            computationDispatcher = mainDispatcherRule.dispatcher
        )
        val collector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            viewModel.uiState.collect {}
        }

        // First download attempt on metered Wi-Fi-only shows confirmation dialog instead of downloading.
        viewModel.onDownloadClick()
        advanceUntilIdle()
        assertTrue(viewModel.uiState.value.showMeteredConfirmDialog)

        // Confirming metered download completes verification and transitions to Ready.
        viewModel.onConfirmMeteredDownload()
        advanceUntilIdle()
        assertFalse(viewModel.uiState.value.showMeteredConfirmDialog)
        assertTrue(viewModel.uiState.value.downloadState is ModelDownloadState.Ready)

        // Toggling auto-describe and Wi-Fi-only updates preferences cleanly.
        viewModel.onAutoDescribeChange(false)
        assertFalse(viewModel.uiState.value.preferences.autoDescribePhotos)
        viewModel.onWifiOnlyChange(false)
        assertFalse(viewModel.uiState.value.preferences.wifiOnlyDownload)

        // Requesting delete opens dialog; confirming deletes model and returns to Idle.
        viewModel.onRequestDeleteModel()
        assertTrue(viewModel.uiState.value.showDeleteConfirmDialog)
        viewModel.onConfirmDeleteModel()
        advanceUntilIdle()
        assertFalse(viewModel.uiState.value.showDeleteConfirmDialog)
        assertEquals(ModelDownloadState.Idle, viewModel.uiState.value.downloadState)
        assertFalse(downloader.modelFileFor(artifact).exists())

        collector.cancel()
    }

    @Test
    fun proactiveFreeSpaceCheck_flagsInsufficientStorageAndRefreshesWhenFreed() = runTest {
        val payload = "tiny-gemma".encodeToByteArray()
        val artifact = GemmaModelArtifact(
            id = "test-storage-check",
            displayName = "Gemma 4 E2B (Multimodal)",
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
        var freeBytes = 100L
        val downloader = GemmaModelDownloader(
            modelsDirectory = lazyOf(tempFolder.newFolder("ai_models_low")),
            cacheDirectory = lazyOf(tempFolder.newFolder("ai_cache_low")),
            preferencesStore = InMemoryAiPreferencesStore(),
            downloadClient = object : ModelDownloadClient {
                override fun enqueue(
                    artifact: GemmaModelArtifact,
                    destinationRelativePath: String,
                    allowMetered: Boolean
                ): Long = 1L

                override fun query(downloadId: Long): SystemDownloadProgress =
                    SystemDownloadProgress(downloadId, SystemDownloadStatus.NOT_FOUND, 0L, 0L)

                override fun remove(downloadId: Long) = Unit
            },
            availableSpaceBytes = { freeBytes },
            ioDispatcher = mainDispatcherRule.dispatcher,
            pollIntervalMs = 0L
        )
        val viewModel = AiSettingsViewModel(
            npuCapabilityDetector = object : NpuCapabilityDetector {
                override suspend fun detect(): NpuCapability = capability
            },
            preferencesStore = InMemoryAiPreferencesStore(),
            downloader = downloader,
            artifactResolver = { artifact },
            computationDispatcher = mainDispatcherRule.dispatcher
        )
        val collector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            viewModel.uiState.collect {}
        }

        assertTrue(viewModel.uiState.value.hasInsufficientStorage)

        freeBytes = 10L * 1024L * 1024L * 1024L
        viewModel.onRefreshStorageAvailability()
        assertFalse(viewModel.uiState.value.hasInsufficientStorage)

        collector.cancel()
    }

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}
