package fyi.morsel.data.ai

import android.util.Log
import java.util.Locale
import kotlinx.coroutines.CancellationException

/**
 * On-device multimodal meal photo analyzer backed by a shared [GemmaEngineSession].
 * Prepares decrypted JPEG bytes in memory and zeroes every buffer immediately after inference.
 */
class GemmaPhotoAnalyzer(
    private val session: GemmaEngineSession,
    private val imagePreparer: PhotoImagePreparer,
    private val promptStore: AiPromptStore,
    private val logWarning: (String, Throwable) -> Unit = { message, e -> Log.w(TAG, message, e) }
) : PhotoAnalyzer {
    override suspend fun isAvailable(): Boolean = session.isAvailable()

    override suspend fun analyze(photoFileNames: List<String>, locale: Locale): PhotoAnalysisResult {
        if (photoFileNames.isEmpty()) return PhotoAnalysisResult.NoFoodDetected

        val ready = session.resolveReadyArtifact() ?: return PhotoAnalysisResult.Unavailable
        val preparedImages = try {
            imagePreparer.prepareJpegs(photoFileNames, maxImages = ready.artifact.maxNumImages)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logWarning("Failed to prepare photos for on-device analysis", e)
            return PhotoAnalysisResult.Failed
        }

        if (preparedImages.isEmpty()) {
            return PhotoAnalysisResult.NoFoodDetected
        }

        return try {
            val rawOutput = session.generate(
                ready = ready,
                systemInstruction = PhotoAnalysisPrompt.systemInstruction(promptStore, locale),
                userPrompt = PhotoAnalysisPrompt.userPrompt(promptStore, preparedImages.size),
                imageJpegs = preparedImages,
                failureLogMessage = "On-device photo inference failed"
            ) ?: return PhotoAnalysisResult.Failed
            PhotoAnalysisParser.parse(rawOutput)
        } finally {
            preparedImages.forEach { it.fill(0) }
        }
    }

    override fun unload() {
        session.unload()
    }

    override suspend fun unloadAndAwait() {
        session.unloadAndAwait()
    }

    private companion object {
        const val TAG = "GemmaPhotoAnalyzer"
    }
}
