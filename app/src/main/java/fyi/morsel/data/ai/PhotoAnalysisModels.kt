package fyi.morsel.data.ai

import fyi.morsel.data.ItemType
import java.util.Locale

enum class ItemTypeConfidence {
    HIGH,
    MEDIUM,
    LOW
}

data class PhotoAnalysisSuggestion(
    val description: String,
    val suggestedItemType: ItemType?,
    val typeConfidence: ItemTypeConfidence
)

sealed interface PhotoAnalysisResult {
    data class Success(val suggestion: PhotoAnalysisSuggestion) : PhotoAnalysisResult
    data object NoFoodDetected : PhotoAnalysisResult
    data object Unavailable : PhotoAnalysisResult
    data object Failed : PhotoAnalysisResult
}

interface PhotoAnalyzer {
    suspend fun isAvailable(): Boolean
    suspend fun analyze(photoFileNames: List<String>, locale: Locale = Locale.getDefault()): PhotoAnalysisResult
    fun unload()
    suspend fun unloadAndAwait()
}
