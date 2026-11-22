package fyi.morsel.data.ai

import java.io.File
import java.security.MessageDigest
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class GemmaModelDownloaderTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun catalog_coversEverySupportedNpuProfileWithPinnedHttpsArtifacts() {
        DefaultNpuCapabilityDetector.SUPPORTED_PROFILES.forEach { profile ->
            val artifact = AiModelCatalog.findById(profile.artifactId)
            assertNotNull("Missing catalog artifact for ${profile.artifactId}", artifact)
            assertEquals(profile.vendor, artifact!!.backendKind)
            assertTrue(artifact.downloadUrl.contains(AiModelCatalog.PINNED_COMMIT_SHA))
        }
    }

    @Test
    fun download_enqueuesWithDownloadManagerPollsProgressVerifiesSha256AndCommits() = runTest {
        val payload = ByteArray(1024) { index -> (index * 31).toByte() }
        val artifact = testArtifact(payload)
        val prefs = InMemoryAiPreferencesStore()
        val modelsDir = tempFolder.newFolder("ai_models")
        val cacheDir = tempFolder.newFolder("ai_cache")
        val client = FakeDownloadClient(
            modelsDir = modelsDir,
            payloadToWrite = payload,
            statusSequence = ArrayDeque(
                listOf(
                    SystemDownloadStatus.PENDING,
                    SystemDownloadStatus.RUNNING,
                    SystemDownloadStatus.PAUSED_WAITING_FOR_WIFI,
                    SystemDownloadStatus.SUCCESSFUL
                )
            )
        )
        val downloader = createDownloader(modelsDir, cacheDir, prefs, client)

        val result = downloader.download(artifact)
        assertTrue(result is ModelDownloadState.Ready)
        val finalFile = (result as ModelDownloadState.Ready).modelFile
        assertArrayEquals(payload, finalFile.readBytes())
        assertFalse(downloader.partFileFor(artifact).exists())
        assertEquals(artifact.id, prefs.getPreferences().installedArtifactId)
        assertNull(prefs.getPreferences().pendingDownloadId)
        assertEquals("ai_models/${artifact.fileName}.part", client.enqueuedRequests.single().destinationRelativePath)
        assertFalse(client.enqueuedRequests.single().allowMetered)

        // Fresh downloader recognizes the committed artifact without re-enqueuing.
        val reloaded = createDownloader(modelsDir, cacheDir, prefs, client)
        assertEquals(ModelDownloadState.Ready(artifact.id, finalFile), reloaded.refreshInstalledState(artifact))
        assertEquals(1, client.enqueuedRequests.size)
    }

    @Test
    fun refreshInstalledState_completesVerificationWhenDownloadFinishedDuringProcessDeath() = runTest {
        val payload = "downloaded-in-background".encodeToByteArray()
        val artifact = testArtifact(payload)
        val modelsDir = tempFolder.newFolder("ai_models")
        val cacheDir = tempFolder.newFolder("ai_cache")
        File(modelsDir, "${artifact.fileName}.part").writeBytes(payload)

        // Simulate a restarted process with a persisted DownloadManager ID that already succeeded.
        val prefs = InMemoryAiPreferencesStore(
            AiPreferences(pendingDownloadId = 77L, pendingArtifactId = artifact.id)
        )
        val client = FakeDownloadClient(
            modelsDir = modelsDir,
            payloadToWrite = payload,
            statusSequence = ArrayDeque(listOf(SystemDownloadStatus.SUCCESSFUL))
        )
        val downloader = createDownloader(modelsDir, cacheDir, prefs, client)

        val refreshed = downloader.refreshInstalledState(artifact)
        assertTrue(refreshed is ModelDownloadState.Ready)
        assertArrayEquals(payload, downloader.modelFileFor(artifact).readBytes())
        assertEquals(artifact.id, prefs.getPreferences().installedArtifactId)
        assertNull(prefs.getPreferences().pendingDownloadId)
        assertTrue(client.enqueuedRequests.isEmpty())
    }

    @Test
    fun download_blocksMeteredNetworkUnlessAllowedAndChecksFreeSpace() = runTest {
        val payload = "gemma-model-bytes".encodeToByteArray()
        val artifact = testArtifact(payload)
        val modelsDir = tempFolder.newFolder("ai_models")
        val prefs = InMemoryAiPreferencesStore(AiPreferences(wifiOnlyDownload = true))
        val client = FakeDownloadClient(modelsDir, payload)
        var metered = true
        var freeBytes = 10L * 1024L * 1024L * 1024L

        val downloader = GemmaModelDownloader(
            modelsDirectory = lazyOf(modelsDir),
            cacheDirectory = lazyOf(tempFolder.newFolder("ai_cache")),
            preferencesStore = prefs,
            downloadClient = client,
            isMeteredNetwork = { metered },
            availableSpaceBytes = { freeBytes },
            pollIntervalMs = 0L
        )

        assertEquals(
            ModelDownloadState.Failed(artifact.id, ModelDownloadError.METERED_NETWORK_BLOCKED),
            downloader.download(artifact, allowMetered = false)
        )
        assertTrue(client.enqueuedRequests.isEmpty())

        // Insufficient free space fails before enqueuing.
        metered = false
        freeBytes = GemmaModelDownloader.FREE_SPACE_HEADROOM_BYTES
        assertEquals(
            ModelDownloadState.Failed(artifact.id, ModelDownloadError.INSUFFICIENT_STORAGE),
            downloader.download(artifact)
        )
        assertTrue(client.enqueuedRequests.isEmpty())

        // Explicit allowMetered override passes allowMetered = true to DownloadManager.
        metered = true
        freeBytes = payload.size + GemmaModelDownloader.FREE_SPACE_HEADROOM_BYTES
        assertTrue(downloader.download(artifact, allowMetered = true) is ModelDownloadState.Ready)
        assertTrue(client.enqueuedRequests.single().allowMetered)
    }

    @Test
    fun download_deletesCorruptPartFileOnSha256MismatchAndMapsSystemFailures() = runTest {
        val expectedPayload = "expected-valid-gemma".encodeToByteArray()
        val corruptPayload = "corrupted-bad-gemma!".encodeToByteArray()
        val artifact = testArtifact(expectedPayload)
        val modelsDir = tempFolder.newFolder("ai_models")
        val cacheDir = tempFolder.newFolder("ai_cache")
        val prefs = InMemoryAiPreferencesStore()

        val corruptClient = FakeDownloadClient(modelsDir, corruptPayload)
        val corruptDownloader = createDownloader(modelsDir, cacheDir, prefs, corruptClient)
        assertEquals(
            ModelDownloadState.Failed(artifact.id, ModelDownloadError.VERIFICATION_FAILED),
            corruptDownloader.download(artifact)
        )
        assertFalse(corruptDownloader.partFileFor(artifact).exists())
        assertFalse(corruptDownloader.modelFileFor(artifact).exists())
        assertNull(prefs.getPreferences().installedArtifactId)

        val failedSpaceClient = FakeDownloadClient(
            modelsDir = modelsDir,
            payloadToWrite = expectedPayload,
            statusSequence = ArrayDeque(listOf(SystemDownloadStatus.FAILED_INSUFFICIENT_SPACE))
        )
        val failedDownloader = createDownloader(modelsDir, cacheDir, prefs, failedSpaceClient)
        assertEquals(
            ModelDownloadState.Failed(artifact.id, ModelDownloadError.INSUFFICIENT_STORAGE),
            failedDownloader.download(artifact)
        )
        assertEquals(listOf(1L), failedSpaceClient.removedIds)
    }

    @Test
    fun cancelDownloadAndClearAll_removeDownloadManagerEntriesAndCleanStorage() = runTest {
        val payload = "gemma-cancel-test".encodeToByteArray()
        val artifact = testArtifact(payload)
        val modelsDir = tempFolder.newFolder("ai_models")
        val cacheDir = tempFolder.newFolder("ai_cache")
        File(cacheDir, "compiled.cache").writeBytes(byteArrayOf(1, 2, 3))
        val partFile = File(modelsDir, "${artifact.fileName}.part").apply { writeBytes(byteArrayOf(9, 8)) }
        val prefs = InMemoryAiPreferencesStore(
            AiPreferences(pendingDownloadId = 55L, pendingArtifactId = artifact.id)
        )
        val client = FakeDownloadClient(modelsDir, payload)
        val downloader = createDownloader(modelsDir, cacheDir, prefs, client)

        downloader.cancelDownload(artifact)
        assertEquals(listOf(55L), client.removedIds)
        assertNull(prefs.getPreferences().pendingDownloadId)
        assertFalse(partFile.exists())
        assertEquals(ModelDownloadState.Idle, downloader.state.value)

        prefs.setPendingDownload(88L, artifact.id)
        downloader.clearAll()
        assertEquals(listOf(55L, 88L), client.removedIds)
        assertFalse(modelsDir.exists())
        assertFalse(cacheDir.exists())
        assertEquals(AiPreferences(), prefs.getPreferences())
    }

    private fun createDownloader(
        modelsDir: File,
        cacheDir: File,
        prefs: AiPreferencesStore,
        client: ModelDownloadClient
    ): GemmaModelDownloader = GemmaModelDownloader(
        modelsDirectory = lazyOf(modelsDir),
        cacheDirectory = lazyOf(cacheDir),
        preferencesStore = prefs,
        downloadClient = client,
        isMeteredNetwork = { false },
        availableSpaceBytes = { 10L * 1024L * 1024L * 1024L },
        pollIntervalMs = 0L
    )

    private fun testArtifact(payload: ByteArray): GemmaModelArtifact = GemmaModelArtifact(
        id = "test-gemma-artifact",
        displayName = "Test Gemma",
        version = "test",
        license = "Apache-2.0",
        downloadUrl = "https://huggingface.co/litert-community/gemma-4-E2B-it-litert-lm/resolve/abc/test.litertlm",
        fileName = "test.litertlm",
        expectedSizeBytes = payload.size.toLong(),
        sha256Hex = sha256Hex(payload),
        backendKind = NpuVendor.GOOGLE_TENSOR
    )

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private data class EnqueuedRequest(
        val artifact: GemmaModelArtifact,
        val destinationRelativePath: String,
        val allowMetered: Boolean
    )

    private class FakeDownloadClient(
        private val modelsDir: File,
        private val payloadToWrite: ByteArray,
        private val statusSequence: ArrayDeque<SystemDownloadStatus> =
            ArrayDeque(listOf(SystemDownloadStatus.SUCCESSFUL))
    ) : ModelDownloadClient {
        private var nextId = 1L
        val enqueuedRequests = ArrayList<EnqueuedRequest>()
        val removedIds = ArrayList<Long>()

        override fun enqueue(
            artifact: GemmaModelArtifact,
            destinationRelativePath: String,
            allowMetered: Boolean
        ): Long {
            enqueuedRequests += EnqueuedRequest(artifact, destinationRelativePath, allowMetered)
            File(modelsDir, "${artifact.fileName}.part").writeBytes(payloadToWrite)
            return nextId++
        }

        override fun query(downloadId: Long): SystemDownloadProgress {
            val status = if (statusSequence.size > 1) {
                statusSequence.removeFirst()
            } else {
                statusSequence.firstOrNull() ?: SystemDownloadStatus.NOT_FOUND
            }
            val downloaded = when (status) {
                SystemDownloadStatus.PENDING -> 0L
                SystemDownloadStatus.RUNNING, SystemDownloadStatus.PAUSED_WAITING_FOR_WIFI -> payloadToWrite.size / 2L
                SystemDownloadStatus.SUCCESSFUL -> payloadToWrite.size.toLong()
                else -> 0L
            }
            return SystemDownloadProgress(
                downloadId = downloadId,
                status = status,
                downloadedBytes = downloaded,
                totalBytes = payloadToWrite.size.toLong()
            )
        }

        override fun remove(downloadId: Long) {
            removedIds += downloadId
        }
    }
}
