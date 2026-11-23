package fyi.morsel.data.ai

import fyi.morsel.data.ItemType
import java.io.File
import java.security.MessageDigest
import java.util.Locale
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class GemmaPhotoAnalyzerTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun analyze_returnsUnavailableWhenNpuUnsupportedOrModelNotInstalled() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val modelsDir = tempFolder.newFolder("ai_models")
        val cacheDir = tempFolder.newFolder("ai_cache")
        val prefs = InMemoryAiPreferencesStore()
        val downloader = createDownloader(modelsDir, cacheDir, prefs, dispatcher)
        val session = GemmaEngineSession(
            npuCapabilityDetector = object : NpuCapabilityDetector {
                override suspend fun detect(): NpuCapability =
                    NpuCapability.Unsupported("Tensor G4", UnsupportedReason.UNSUPPORTED_SOC)
            },
            downloader = downloader,
            cacheDirectory = lazyOf(cacheDir),
            backend = FakeInferenceBackend(),
            engineDispatcher = dispatcher,
            logWarning = { _, _ -> }
        )
        val analyzer = GemmaPhotoAnalyzer(
            session = session,
            imagePreparer = object : PhotoImagePreparer {
                override suspend fun prepareJpegs(photoFileNames: List<String>, maxImages: Int): List<ByteArray> =
                    error("Should not prepare photos when analyzer is unavailable")
            },
            promptStore = TestAiPromptStore.bundled(dispatcher),
            logWarning = { _, _ -> }
        )

        assertFalse(analyzer.isAvailable())
        assertEquals(PhotoAnalysisResult.Unavailable, analyzer.analyze(listOf("meal.enc")))
    }

    @Test
    fun analyze_reusesEngineZeroesImageBuffersAndUnloadsAfterIdleOrExplicitUnload() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val payload = "model-weights".encodeToByteArray()
        val artifact = testArtifact(payload)
        val modelsDir = tempFolder.newFolder("ai_models")
        val cacheDir = tempFolder.newFolder("ai_cache")
        val modelFile = File(modelsDir, artifact.fileName).apply { writeBytes(payload) }
        val prefs = InMemoryAiPreferencesStore(AiPreferences(installedArtifactId = artifact.id))
        val downloader = createDownloader(modelsDir, cacheDir, prefs, dispatcher)

        val preparedBuffers = ArrayList<ByteArray>()
        val backend = FakeInferenceBackend(
            responseProvider = {
                """{"description":"Ramen with soft-boiled egg","itemType":"FOOD","confidence":"HIGH"}"""
            }
        )
        val session = GemmaEngineSession(
            npuCapabilityDetector = supportedDetector(artifact.id),
            downloader = downloader,
            cacheDirectory = lazyOf(cacheDir),
            backend = backend,
            artifactResolver = { artifact },
            idleUnloadTimeoutMs = 5_000L,
            engineDispatcher = dispatcher,
            logWarning = { _, _ -> }
        )
        val analyzer = GemmaPhotoAnalyzer(
            session = session,
            imagePreparer = object : PhotoImagePreparer {
                override suspend fun prepareJpegs(photoFileNames: List<String>, maxImages: Int): List<ByteArray> =
                    photoFileNames.take(maxImages).map { name ->
                        name.encodeToByteArray().also { preparedBuffers += it }
                    }
            },
            promptStore = TestAiPromptStore.bundled(dispatcher),
            logWarning = { _, _ -> }
        )

        assertTrue(analyzer.isAvailable())

        val first = analyzer.analyze(listOf("p1.enc", "p2.enc", "p3.enc", "p4.enc"), Locale.US)
        assertEquals(
            PhotoAnalysisResult.Success(
                PhotoAnalysisSuggestion("Ramen with soft-boiled egg", ItemType.FOOD, ItemTypeConfidence.HIGH)
            ),
            first
        )
        assertEquals(1, backend.openCount)
        assertEquals(modelFile.absolutePath, backend.lastModelPath)
        assertEquals(3, backend.lastImageCount)
        // Every decrypted JPEG buffer handed to inference must be zeroed immediately afterward.
        assertEquals(3, preparedBuffers.size)
        assertTrue(preparedBuffers.all { bytes -> bytes.all { it == 0.toByte() } })

        // Second call reuses the loaded engine without re-initializing.
        analyzer.analyze(listOf("p1.enc"), Locale.US)
        assertEquals(1, backend.openCount)

        // Idle timeout unloads the engine cleanly once.
        advanceTimeBy(5_001L)
        runCurrent()
        assertEquals(1, backend.engines.single().closeCount)

        // Calling unloadAndAwait again is a safe no-op (never double-closes).
        analyzer.unloadAndAwait()
        assertEquals(1, backend.engines.single().closeCount)
    }

    @Test
    fun engineInitFailure_clearsCacheAndRetriesOnceWithoutCpuFallback() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val payload = "model-weights".encodeToByteArray()
        val artifact = testArtifact(payload)
        val modelsDir = tempFolder.newFolder("ai_models")
        val cacheDir = tempFolder.newFolder("ai_cache")
        val staleCacheFile = File(cacheDir, "stale.shader").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        File(modelsDir, artifact.fileName).writeBytes(payload)
        val prefs = InMemoryAiPreferencesStore(AiPreferences(installedArtifactId = artifact.id))
        val downloader = createDownloader(modelsDir, cacheDir, prefs, dispatcher)

        val flakyBackend = FakeInferenceBackend(
            failuresBeforeSuccess = 1,
            responseProvider = { """{"description":"Iced coffee","itemType":"DRINK","confidence":"HIGH"}""" }
        )
        val flakySession = GemmaEngineSession(
            npuCapabilityDetector = supportedDetector(artifact.id),
            downloader = downloader,
            cacheDirectory = lazyOf(cacheDir),
            backend = flakyBackend,
            artifactResolver = { artifact },
            idleUnloadTimeoutMs = 0L,
            engineDispatcher = dispatcher,
            logWarning = { _, _ -> }
        )
        val analyzer = GemmaPhotoAnalyzer(
            session = flakySession,
            imagePreparer = object : PhotoImagePreparer {
                override suspend fun prepareJpegs(photoFileNames: List<String>, maxImages: Int): List<ByteArray> =
                    listOf(byteArrayOf(1, 2, 3))
            },
            promptStore = TestAiPromptStore.bundled(dispatcher),
            logWarning = { _, _ -> }
        )

        val result = analyzer.analyze(listOf("coffee.enc"))
        assertEquals(
            PhotoAnalysisResult.Success(
                PhotoAnalysisSuggestion("Iced coffee", ItemType.DRINK, ItemTypeConfidence.HIGH)
            ),
            result
        )
        assertEquals(2, flakyBackend.openCount)
        assertFalse("Stale compilation cache must be wiped before retry", staleCacheFile.exists())

        // Permanent init failure returns Failed cleanly without crashing or double-closing.
        val brokenBackend = FakeInferenceBackend(failuresBeforeSuccess = 10)
        val brokenSession = GemmaEngineSession(
            npuCapabilityDetector = supportedDetector(artifact.id),
            downloader = downloader,
            cacheDirectory = lazyOf(cacheDir),
            backend = brokenBackend,
            artifactResolver = { artifact },
            idleUnloadTimeoutMs = 0L,
            engineDispatcher = dispatcher,
            logWarning = { _, _ -> }
        )
        val brokenAnalyzer = GemmaPhotoAnalyzer(
            session = brokenSession,
            imagePreparer = object : PhotoImagePreparer {
                override suspend fun prepareJpegs(photoFileNames: List<String>, maxImages: Int): List<ByteArray> =
                    listOf(byteArrayOf(4, 5, 6))
            },
            promptStore = TestAiPromptStore.bundled(dispatcher),
            logWarning = { _, _ -> }
        )
        assertEquals(PhotoAnalysisResult.Failed, brokenAnalyzer.analyze(listOf("coffee.enc")))
        assertEquals(2, brokenBackend.openCount)
    }

    private fun supportedDetector(artifactId: String) = object : NpuCapabilityDetector {
        override suspend fun detect(): NpuCapability = NpuCapability.Supported(
            vendor = NpuVendor.GOOGLE_TENSOR,
            socModel = "Tensor G5",
            displayName = "Google Tensor G5 NPU",
            artifactId = artifactId
        )
    }

    private fun createDownloader(
        modelsDir: File,
        cacheDir: File,
        prefs: AiPreferencesStore,
        dispatcher: kotlinx.coroutines.CoroutineDispatcher
    ) = GemmaModelDownloader(
        modelsDirectory = lazyOf(modelsDir),
        cacheDirectory = lazyOf(cacheDir),
        preferencesStore = prefs,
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
        ioDispatcher = dispatcher,
        pollIntervalMs = 0L
    )

    private fun testArtifact(payload: ByteArray) = GemmaModelArtifact(
        id = "test-tensor-g5",
        displayName = "Gemma 4 E2B",
        version = "test",
        license = "Apache-2.0",
        downloadUrl = "https://huggingface.co/litert-community/gemma-4-E2B-it-litert-lm/resolve/abc/test.litertlm",
        fileName = "test.litertlm",
        expectedSizeBytes = payload.size.toLong(),
        sha256Hex = MessageDigest.getInstance("SHA-256").digest(payload).joinToString("") { "%02x".format(it) },
        backendKind = NpuVendor.GOOGLE_TENSOR,
        maxNumImages = 3
    )

    private class FakeInferenceEngine(
        private val responseProvider: () -> String,
        private val onGenerate: (Int) -> Unit
    ) : PhotoInferenceEngine {
        var closeCount: Int = 0

        override suspend fun generate(
            systemInstruction: String,
            userPrompt: String,
            imageJpegs: List<ByteArray>,
            maxOutputTokens: Int,
            temperature: Double
        ): String {
            onGenerate(imageJpegs.size)
            return responseProvider()
        }

        override fun close() {
            closeCount += 1
        }
    }

    private class FakeInferenceBackend(
        private val failuresBeforeSuccess: Int = 0,
        private val responseProvider: () -> String = { "{}" }
    ) : PhotoInferenceBackend {
        var openCount: Int = 0
        var lastModelPath: String? = null
        var lastImageCount: Int = 0
        val engines = ArrayList<FakeInferenceEngine>()

        override fun openEngine(artifact: GemmaModelArtifact, modelFile: File, cacheDir: File): PhotoInferenceEngine {
            openCount += 1
            lastModelPath = modelFile.absolutePath
            if (openCount <= failuresBeforeSuccess) {
                throw IllegalStateException("Simulated NPU init failure")
            }
            return FakeInferenceEngine(responseProvider) { count -> lastImageCount = count }.also { engines += it }
        }
    }
}
