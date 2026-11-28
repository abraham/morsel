package fyi.morsel.data.ai

import fyi.morsel.data.ItemType
import fyi.morsel.data.ai.AiJsonResponseParser.stringOrNull
import java.util.Locale

object PhotoAnalysisPrompt {
    suspend fun systemInstruction(promptStore: AiPromptStore, locale: Locale): String {
        val languageName = locale.getDisplayLanguage(Locale.ENGLISH).ifBlank { "English" }
        val template = promptStore.load(AiPromptAsset.PHOTO_ANALYSIS_SYSTEM)
        return AiPromptTemplate.render(template, mapOf("language" to languageName))
    }

    suspend fun userPrompt(promptStore: AiPromptStore, photoCount: Int): String = if (photoCount <= 1) {
        AiPromptTemplate.render(promptStore.load(AiPromptAsset.PHOTO_ANALYSIS_USER_SINGLE))
    } else {
        AiPromptTemplate.render(
            promptStore.load(AiPromptAsset.PHOTO_ANALYSIS_USER_MULTI),
            mapOf("photoCount" to photoCount.toString())
        )
    }
}

object PhotoAnalysisParser {
    const val MAX_DESCRIPTION_LENGTH = 160
    private val WHITESPACE_REGEX = Regex("\\s+")

    fun parse(rawOutput: String): PhotoAnalysisResult {
        val jsonObject = AiJsonResponseParser.extractJsonObject(rawOutput) ?: return PhotoAnalysisResult.Failed
        val rawDescription = jsonObject.stringOrNull("description").orEmpty()
        val description = sanitizeDescription(rawDescription)
        val itemType = parseItemType(jsonObject.stringOrNull("itemType"))
        val confidence = parseConfidence(jsonObject.stringOrNull("confidence"))

        if (description.isEmpty()) {
            return PhotoAnalysisResult.NoFoodDetected
        }

        return PhotoAnalysisResult.Success(
            PhotoAnalysisSuggestion(
                description = description,
                suggestedItemType = itemType,
                typeConfidence = confidence
            )
        )
    }

    private fun sanitizeDescription(raw: String): String {
        var cleaned = AiJsonResponseParser.stripMatchingQuotes(raw)
        cleaned = cleaned.replace(WHITESPACE_REGEX, " ").trim()
        if (cleaned.length > MAX_DESCRIPTION_LENGTH) {
            cleaned = cleaned.take(MAX_DESCRIPTION_LENGTH).trimEnd()
        }
        return cleaned
    }

    private fun parseItemType(raw: String?): ItemType? = when (raw?.trim()?.uppercase(Locale.ROOT)) {
        "FOOD" -> ItemType.FOOD
        "DRINK" -> ItemType.DRINK
        else -> null
    }

    private fun parseConfidence(raw: String?): ItemTypeConfidence = when (raw?.trim()?.uppercase(Locale.ROOT)) {
        "HIGH" -> ItemTypeConfidence.HIGH
        "MEDIUM" -> ItemTypeConfidence.MEDIUM
        else -> ItemTypeConfidence.LOW
    }
}
