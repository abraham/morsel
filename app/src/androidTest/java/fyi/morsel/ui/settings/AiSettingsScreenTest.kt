package fyi.morsel.ui.settings

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import fyi.morsel.AppDependencies
import fyi.morsel.MorselApp
import fyi.morsel.data.EntryRepository
import fyi.morsel.data.RoomTransactionRunner
import fyi.morsel.data.ai.GemmaModelArtifact
import fyi.morsel.data.ai.GemmaModelDownloader
import fyi.morsel.data.ai.InMemoryAiPreferencesStore
import fyi.morsel.data.ai.ModelDownloadClient
import fyi.morsel.data.ai.NpuCapability
import fyi.morsel.data.ai.NpuCapabilityDetector
import fyi.morsel.data.ai.NpuVendor
import fyi.morsel.data.ai.SystemDownloadProgress
import fyi.morsel.data.ai.SystemDownloadStatus
import fyi.morsel.data.ai.UnsupportedReason
import fyi.morsel.data.db.MorselDatabase
import fyi.morsel.ui.theme.MorselTheme
import java.io.File
import java.security.MessageDigest
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AiSettingsScreenTest {
    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var context: Context
    private lateinit var database: MorselDatabase
    private lateinit var repository: EntryRepository
    private lateinit var tempDir: File
    private val fixedClock = Clock.fixed(Instant.parse("2026-11-21T12:00:00Z"), ZoneOffset.UTC)

    @Before
    fun setUp() {
        composeRule.enableAccessibilityChecks()
        context = ApplicationProvider.getApplicationContext()
        database = Room.inMemoryDatabaseBuilder(context, MorselDatabase::class.java).build()
        repository = EntryRepository(database.entryDao(), RoomTransactionRunner(database), fixedClock)
        tempDir = File(context.cacheDir, "ai_settings_ui_test_${UUID.randomUUID()}").apply { mkdirs() }
    }

    @After
    fun tearDown() {
        database.close()
        tempDir.deleteRecursively()
    }

    @Test
    fun settingsToAiPage_onUnsupportedDeviceShowsNpuRequirementWithoutDownload() {
        val unsupportedDetector = object : NpuCapabilityDetector {
            override suspend fun detect(): NpuCapability =
                NpuCapability.Unsupported(socModel = "Tensor G4", reason = UnsupportedReason.UNSUPPORTED_SOC)
        }

        composeRule.setContent {
            MorselTheme(dynamicColor = false) {
                MorselApp(
                    dependencies = AppDependencies(
                        entryRepository = repository,
                        npuCapabilityDetector = unsupportedDetector,
                        clock = fixedClock
                    ),
                    fixedZoneId = ZoneOffset.UTC
                )
            }
        }

        composeRule.onNodeWithContentDescription("Settings").performClick()
        composeRule.onNodeWithText("On-device AI").assertIsDisplayed()
        composeRule.onNodeWithText("Not available on this device").assertIsDisplayed()
        composeRule.onNodeWithText("On-device AI").performClick()

        composeRule.onNodeWithText("On-device AI isn’t available on this device").assertIsDisplayed()
        composeRule.onNodeWithText("Detected hardware: Tensor G4").assertIsDisplayed()
        composeRule.onNodeWithText("Delete model").assertDoesNotExist()
        composeRule.onNodeWithContentDescription("Back").performClick()
        composeRule.onNodeWithText("Settings").assertIsDisplayed()
    }

    @Test
    fun aiSettingsPage_onSupportedNpuDownloadsVerifiesTogglesAndDeletesModel() {
        val payload = ByteArray(2048) { it.toByte() }
        val artifact = GemmaModelArtifact(
            id = "gemma-4-e2b-it-google-tensor-g5",
            displayName = "Gemma 4 E2B (Multimodal)",
            version = "test",
            license = "Apache-2.0",
            downloadUrl = "https://huggingface.co/litert-community/gemma-4-E2B-it-litert-lm/resolve/abc/test.litertlm",
            fileName = "test.litertlm",
            expectedSizeBytes = payload.size.toLong(),
            sha256Hex = sha256Hex(payload),
            backendKind = NpuVendor.GOOGLE_TENSOR
        )
        val supported = NpuCapability.Supported(
            vendor = NpuVendor.GOOGLE_TENSOR,
            socModel = "Tensor G5",
            displayName = "Google Tensor G5 NPU",
            artifactId = artifact.id
        )
        val modelsDir = File(tempDir, "ai_models").apply { mkdirs() }
        val prefs = InMemoryAiPreferencesStore()
        val downloader = GemmaModelDownloader(
            modelsDirectory = lazyOf(modelsDir),
            cacheDirectory = lazyOf(File(tempDir, "ai_cache")),
            preferencesStore = prefs,
            downloadClient = object : ModelDownloadClient {
                override fun enqueue(
                    artifact: GemmaModelArtifact,
                    destinationRelativePath: String,
                    allowMetered: Boolean
                ): Long {
                    File(modelsDir, "${artifact.fileName}.part").writeBytes(payload)
                    return 99L
                }

                override fun query(downloadId: Long): SystemDownloadProgress = SystemDownloadProgress(
                    downloadId = downloadId,
                    status = SystemDownloadStatus.SUCCESSFUL,
                    downloadedBytes = payload.size.toLong(),
                    totalBytes = payload.size.toLong()
                )

                override fun remove(downloadId: Long) = Unit
            },
            isMeteredNetwork = { false },
            availableSpaceBytes = { 10L * 1024L * 1024L * 1024L },
            pollIntervalMs = 0L
        )
        val viewModel = AiSettingsViewModel(
            npuCapabilityDetector = object : NpuCapabilityDetector {
                override suspend fun detect(): NpuCapability = supported
            },
            preferencesStore = prefs,
            downloader = downloader,
            artifactResolver = { artifact }
        )

        composeRule.setContent {
            MorselTheme(dynamicColor = false) {
                val state by viewModel.uiState.collectAsStateWithLifecycle()
                AiSettingsScreen(
                    uiState = state,
                    onDownloadClick = { viewModel.onDownloadClick() },
                    onConfirmMeteredDownload = viewModel::onConfirmMeteredDownload,
                    onDismissMeteredDialog = viewModel::onDismissMeteredDialog,
                    onCancelDownload = viewModel::onCancelDownload,
                    onWifiOnlyChange = viewModel::onWifiOnlyChange,
                    onAutoDescribeChange = viewModel::onAutoDescribeChange,
                    onRequestDeleteModel = viewModel::onRequestDeleteModel,
                    onConfirmDeleteModel = viewModel::onConfirmDeleteModel,
                    onDismissDeleteDialog = viewModel::onDismissDeleteDialog,
                    onNavigateBack = {}
                )
            }
        }

        composeRule.onNodeWithText("Gemma 4 E2B (Multimodal)").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Download on Wi-Fi only").assertIsOn()
        composeRule.onNodeWithText("Download model", substring = true).performClick()

        // Wait for Ready state after SHA-256 verification.
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            runCatching {
                composeRule.onNodeWithText("Ready").assertIsDisplayed()
                true
            }.getOrDefault(false)
        }

        composeRule.onNodeWithContentDescription("Automatically describe photos").performScrollTo().assertIsOn()
        composeRule.onNodeWithText("Delete model").performScrollTo().performClick()
        composeRule.onNodeWithText("Delete downloaded model?").assertIsDisplayed()
        composeRule.onNodeWithText("Delete").performClick()

        composeRule.waitUntil(timeoutMillis = 5_000L) {
            runCatching {
                composeRule.onNodeWithText("Download model", substring = true).assertIsDisplayed()
                true
            }.getOrDefault(false)
        }
    }

    @Test
    fun aiSettingsPage_showsProactiveLowStorageWarningMeteredDialogAndCancelFlow() {
        val payload = ByteArray(1024) { it.toByte() }
        val artifact = GemmaModelArtifact(
            id = "gemma-4-e2b-it-google-tensor-g5",
            displayName = "Gemma 4 E2B (Multimodal)",
            version = "test",
            license = "Apache-2.0",
            downloadUrl = "https://huggingface.co/litert-community/gemma-4-E2B-it-litert-lm/resolve/abc/test.litertlm",
            fileName = "test.litertlm",
            expectedSizeBytes = payload.size.toLong(),
            sha256Hex = sha256Hex(payload),
            backendKind = NpuVendor.GOOGLE_TENSOR
        )
        val supported = NpuCapability.Supported(
            vendor = NpuVendor.GOOGLE_TENSOR,
            socModel = "Tensor G5",
            displayName = "Google Tensor G5 NPU",
            artifactId = artifact.id
        )
        var freeBytes = 128L
        val removedIds = ArrayList<Long>()
        val modelsDir = File(tempDir, "ai_models_cancel").apply { mkdirs() }
        val prefs = InMemoryAiPreferencesStore()
        val downloader = GemmaModelDownloader(
            modelsDirectory = lazyOf(modelsDir),
            cacheDirectory = lazyOf(File(tempDir, "ai_cache_cancel")),
            preferencesStore = prefs,
            downloadClient = object : ModelDownloadClient {
                override fun enqueue(
                    artifact: GemmaModelArtifact,
                    destinationRelativePath: String,
                    allowMetered: Boolean
                ): Long = 77L

                override fun query(downloadId: Long): SystemDownloadProgress = SystemDownloadProgress(
                    downloadId = downloadId,
                    status = SystemDownloadStatus.RUNNING,
                    downloadedBytes = 512L,
                    totalBytes = payload.size.toLong()
                )

                override fun remove(downloadId: Long) {
                    removedIds += downloadId
                }
            },
            isMeteredNetwork = { true },
            availableSpaceBytes = { freeBytes },
            pollIntervalMs = 50L
        )
        val viewModel = AiSettingsViewModel(
            npuCapabilityDetector = object : NpuCapabilityDetector {
                override suspend fun detect(): NpuCapability = supported
            },
            preferencesStore = prefs,
            downloader = downloader,
            artifactResolver = { artifact }
        )

        composeRule.setContent {
            MorselTheme(dynamicColor = false) {
                val state by viewModel.uiState.collectAsStateWithLifecycle()
                AiSettingsScreen(
                    uiState = state,
                    onDownloadClick = { viewModel.onDownloadClick() },
                    onConfirmMeteredDownload = viewModel::onConfirmMeteredDownload,
                    onDismissMeteredDialog = viewModel::onDismissMeteredDialog,
                    onCancelDownload = viewModel::onCancelDownload,
                    onWifiOnlyChange = viewModel::onWifiOnlyChange,
                    onAutoDescribeChange = viewModel::onAutoDescribeChange,
                    onRequestDeleteModel = viewModel::onRequestDeleteModel,
                    onConfirmDeleteModel = viewModel::onConfirmDeleteModel,
                    onDismissDeleteDialog = viewModel::onDismissDeleteDialog,
                    onRefreshStorage = viewModel::onRefreshStorageAvailability,
                    onNavigateBack = {}
                )
            }
        }

        // Proactive free-space warning appears before tapping Download.
        composeRule.onNodeWithText("Not enough free storage space", substring = true).assertIsDisplayed()

        // Free space, refresh, and trigger metered confirmation dialog -> confirm -> Cancel active download.
        freeBytes = 10L * 1024L * 1024L * 1024L
        viewModel.onRefreshStorageAvailability()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            runCatching {
                composeRule.onNodeWithText("Not enough free storage space", substring = true).assertDoesNotExist()
                true
            }.getOrDefault(false)
        }

        composeRule.onNodeWithText("Download model", substring = true).performClick()
        composeRule.onNodeWithText("Download on mobile data?").assertIsDisplayed()
        composeRule.onNodeWithText("Download anyway").performClick()

        composeRule.waitUntil(timeoutMillis = 5_000L) {
            runCatching {
                composeRule.onNodeWithText("Cancel").assertIsDisplayed()
                true
            }.getOrDefault(false)
        }
        composeRule.onNodeWithText("Cancel").performClick()

        composeRule.waitUntil(timeoutMillis = 5_000L) {
            77L in removedIds && runCatching {
                composeRule.onNodeWithText("Download model", substring = true).assertIsDisplayed()
                true
            }.getOrDefault(false)
        }
    }

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}
