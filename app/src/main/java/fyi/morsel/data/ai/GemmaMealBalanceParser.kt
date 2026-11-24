package fyi.morsel.data.ai

import fyi.morsel.data.ItemType

/**
 * On-device Healthy Eating Plate parser backed by a shared [GemmaEngineSession].
 * Sends only the single item description and type — never history, dates, or locations.
 */
class GemmaMealBalanceParser(private val session: GemmaEngineSession, private val promptStore: AiPromptStore) :
    MealBalanceAiParser {
    override suspend fun isAvailable(): Boolean = session.isAvailable()

    override suspend fun parse(description: String, itemType: ItemType): MealBalanceAiResult {
        if (description.isBlank()) return MealBalanceAiResult.Failed
        val ready = session.resolveReadyArtifact() ?: return MealBalanceAiResult.Unavailable

        val rawOutput = session.generate(
            ready = ready,
            systemInstruction = MealBalanceAiPrompt.systemInstruction(promptStore),
            userPrompt = MealBalanceAiPrompt.userPrompt(promptStore, description, itemType),
            imageJpegs = emptyList(),
            maxOutputTokens = MealBalanceAiPrompt.MAX_OUTPUT_TOKENS,
            temperature = MealBalanceAiPrompt.TEMPERATURE,
            failureLogMessage = "On-device meal balance parsing failed"
        ) ?: return MealBalanceAiResult.Failed

        return MealBalanceAiResponseParser.parse(rawOutput = rawOutput, description = description)
    }
}
