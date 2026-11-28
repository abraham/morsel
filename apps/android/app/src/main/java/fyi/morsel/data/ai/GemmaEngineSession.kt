package fyi.morsel.data.ai

import android.util.Log
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Content
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.SamplerConfig
import com.google.ai.edge.litertlm.ThinkingConfig
import java.io.File
import java.util.concurrent.Executors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Abstraction over a loaded LiteRT-LM [Engine] instance so lifecycle, cache retry, idle eviction,
 * and cancellation can be tested on JVM without physical NPU hardware.
 */
interface PhotoInferenceEngine {
    suspend fun generate(
        systemInstruction: String,
        userPrompt: String,
        imageJpegs: List<ByteArray>,
        maxOutputTokens: Int = DEFAULT_MAX_OUTPUT_TOKENS,
        temperature: Double = DEFAULT_TEMPERATURE
    ): String

    fun close()

    companion object {
        const val DEFAULT_MAX_OUTPUT_TOKENS = 128
        const val DEFAULT_TEMPERATURE = 0.2
    }
}

interface PhotoInferenceBackend {
    fun openEngine(artifact: GemmaModelArtifact, modelFile: File, cacheDir: File): PhotoInferenceEngine
}

class LiteRtLmPhotoInferenceBackend(
    private val nativeLibraryDir: String,
    private val npuLibsRootDirectory: Lazy<File>
) : PhotoInferenceBackend {
    override fun openEngine(artifact: GemmaModelArtifact, modelFile: File, cacheDir: File): PhotoInferenceEngine {
        cacheDir.mkdirs()
        val isolatedNpuDir = NpuRuntimeLibraryDirectory.prepare(
            vendor = artifact.backendKind,
            nativeLibraryDir = nativeLibraryDir,
            rootDir = npuLibsRootDirectory.value
        )
        val visionBackend = when (artifact.visionBackendKind) {
            VisionBackendKind.NPU -> Backend.NPU(nativeLibraryDir = isolatedNpuDir.absolutePath)
            VisionBackendKind.GPU -> Backend.GPU()
        }
        val config = EngineConfig(
            modelPath = modelFile.absolutePath,
            backend = Backend.NPU(nativeLibraryDir = isolatedNpuDir.absolutePath),
            visionBackend = visionBackend,
            maxNumTokens = artifact.maxNumTokens,
            maxNumImages = artifact.maxNumImages,
            cacheDir = cacheDir.absolutePath
        )
        // Store and return the engine only after initialize() succeeds; closing an uninitialized engine throws.
        val engine = Engine(config)
        engine.initialize()
        return LiteRtLmEngineAdapter(engine)
    }

    private class LiteRtLmEngineAdapter(private val engine: Engine) : PhotoInferenceEngine {
        private var closed = false

        override suspend fun generate(
            systemInstruction: String,
            userPrompt: String,
            imageJpegs: List<ByteArray>,
            maxOutputTokens: Int,
            temperature: Double
        ): String {
            val conversationConfig = ConversationConfig(
                systemInstruction = Contents.of(systemInstruction),
                samplerConfig = SamplerConfig(
                    topK = SAMPLER_TOP_K,
                    topP = SAMPLER_TOP_P,
                    temperature = temperature
                ),
                maxOutputToken = maxOutputTokens,
                thinkingConfig = ThinkingConfig(enableThinking = false)
            )

            // Every analysis uses a fresh ephemeral Conversation with in-memory Content.ImageBytes only.
            val conversation = engine.createConversation(conversationConfig)
            val cancelHandle = currentCoroutineContext().job.invokeOnCompletion { cause ->
                if (cause is CancellationException) {
                    try {
                        conversation.cancelProcess()
                    } catch (_: Exception) {
                        // Best-effort native cancellation.
                    }
                }
            }
            return try {
                val parts = ArrayList<Content>(imageJpegs.size + 1)
                imageJpegs.forEach { bytes -> parts += Content.ImageBytes(bytes) }
                parts += Content.Text(userPrompt)

                val builder = StringBuilder()
                conversation.sendMessageAsync(Contents.of(parts)).collect { chunk ->
                    builder.append(chunk.toString())
                }
                builder.toString()
            } finally {
                cancelHandle.dispose()
                conversation.close()
            }
        }

        override fun close() {
            if (closed) return
            closed = true
            engine.close()
        }
    }

    private companion object {
        const val SAMPLER_TOP_K = 20
        const val SAMPLER_TOP_P = 0.9
    }
}

data class ReadyGemmaArtifact(val artifact: GemmaModelArtifact, val modelFile: File)

/**
 * Single-owner lifecycle manager for the on-device LiteRT-LM [PhotoInferenceEngine] shared across
 * multimodal photo analysis and text-only meal-plan parsing.
 *
 * All [Engine] initialization, generation, and teardown calls run serialized on one dedicated
 * background thread. Never writes decrypted photos or conversation transcripts to disk, never
 * falls back to CPU, retries once after clearing `ai_cache/` on initialization failure, and
 * automatically unloads the engine after [idleUnloadTimeoutMs] or on memory pressure.
 */
class GemmaEngineSession(
    private val npuCapabilityDetector: NpuCapabilityDetector,
    private val downloader: GemmaModelDownloader,
    private val cacheDirectory: Lazy<File>,
    private val backend: PhotoInferenceBackend,
    private val artifactResolver: (NpuCapability.Supported) -> GemmaModelArtifact? = AiModelCatalog::findForCapability,
    private val idleUnloadTimeoutMs: Long = DEFAULT_IDLE_UNLOAD_TIMEOUT_MS,
    engineDispatcher: CoroutineDispatcher? = null,
    private val logWarning: (String, Throwable) -> Unit = { message, e -> Log.w(TAG, message, e) }
) {
    private val ownedExecutor = if (engineDispatcher == null) Executors.newSingleThreadExecutor() else null
    private val dispatcher: CoroutineDispatcher = engineDispatcher ?: ownedExecutor!!.asCoroutineDispatcher()
    private val lifecycleScope = CoroutineScope(SupervisorJob() + dispatcher)
    private val mutex = Mutex()

    private var loadedArtifactId: String? = null
    private var loadedModelPath: String? = null
    private var loadedEngine: PhotoInferenceEngine? = null
    private var idleUnloadJob: Job? = null

    suspend fun isAvailable(): Boolean = resolveReadyArtifact() != null

    suspend fun resolveReadyArtifact(): ReadyGemmaArtifact? {
        val capability = npuCapabilityDetector.detect() as? NpuCapability.Supported ?: return null
        val artifact = artifactResolver(capability) ?: return null
        val state = when (val current = downloader.state.value) {
            is ModelDownloadState.Ready -> current

            is ModelDownloadState.Downloading,
            is ModelDownloadState.Verifying -> return null

            else -> downloader.refreshInstalledState(artifact)
        }
        val ready = state as? ModelDownloadState.Ready ?: return null
        if (ready.artifactId != artifact.id || !ready.modelFile.isFile) return null
        return ReadyGemmaArtifact(artifact = artifact, modelFile = ready.modelFile)
    }

    suspend fun generate(
        ready: ReadyGemmaArtifact,
        systemInstruction: String,
        userPrompt: String,
        imageJpegs: List<ByteArray> = emptyList(),
        maxOutputTokens: Int = PhotoInferenceEngine.DEFAULT_MAX_OUTPUT_TOKENS,
        temperature: Double = PhotoInferenceEngine.DEFAULT_TEMPERATURE,
        failureLogMessage: String
    ): String? = withContext(dispatcher) {
        mutex.withLock {
            idleUnloadJob?.cancel()
            idleUnloadJob = null

            val engine = ensureEngineLocked(ready.artifact, ready.modelFile) ?: return@withLock null
            try {
                engine.generate(
                    systemInstruction = systemInstruction,
                    userPrompt = userPrompt,
                    imageJpegs = imageJpegs,
                    maxOutputTokens = maxOutputTokens,
                    temperature = temperature
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logWarning(failureLogMessage, e)
                null
            } finally {
                scheduleIdleUnloadLocked()
            }
        }
    }

    fun unload() {
        lifecycleScope.launch {
            unloadAndAwait()
        }
    }

    suspend fun unloadAndAwait() {
        withContext(dispatcher) {
            mutex.withLock {
                closeLoadedEngineLocked()
            }
        }
    }

    private fun ensureEngineLocked(artifact: GemmaModelArtifact, modelFile: File): PhotoInferenceEngine? {
        val existing = loadedEngine
        if (existing != null && loadedArtifactId == artifact.id && loadedModelPath == modelFile.absolutePath) {
            return existing
        }

        closeLoadedEngineLocked()
        val cacheDir = cacheDirectory.value
        val engine = tryOpenEngine(artifact, modelFile, cacheDir)
            ?: run {
                // Retry once after clearing static compilation cache in case of driver/cache mismatch.
                cacheDir.deleteRecursively()
                tryOpenEngine(artifact, modelFile, cacheDir)
            }
            ?: return null

        loadedEngine = engine
        loadedArtifactId = artifact.id
        loadedModelPath = modelFile.absolutePath
        return engine
    }

    private fun tryOpenEngine(artifact: GemmaModelArtifact, modelFile: File, cacheDir: File): PhotoInferenceEngine? =
        try {
            backend.openEngine(artifact, modelFile, cacheDir)
        } catch (e: Exception) {
            logWarning("LiteRT-LM engine initialization failed on ${artifact.backendKind}", e)
            null
        }

    private fun scheduleIdleUnloadLocked() {
        idleUnloadJob?.cancel()
        if (idleUnloadTimeoutMs <= 0L || loadedEngine == null) return
        idleUnloadJob = lifecycleScope.launch {
            delay(idleUnloadTimeoutMs)
            mutex.withLock {
                closeLoadedEngineLocked()
            }
        }
    }

    private fun closeLoadedEngineLocked() {
        idleUnloadJob?.cancel()
        idleUnloadJob = null
        val engine = loadedEngine
        loadedEngine = null
        loadedArtifactId = null
        loadedModelPath = null
        if (engine != null) {
            try {
                engine.close()
            } catch (e: Exception) {
                logWarning("Error closing LiteRT-LM engine", e)
            }
        }
    }

    companion object {
        const val DEFAULT_IDLE_UNLOAD_TIMEOUT_MS = 2L * 60L * 1000L
        private const val TAG = "GemmaEngineSession"
    }
}
