package fyi.morsel.data.ai

import java.time.LocalDateTime

/**
 * On-device natural-language meal-plan parser backed by a shared [GemmaEngineSession].
 */
class GemmaMealPlanParser(private val session: GemmaEngineSession, private val promptStore: AiPromptStore) :
    MealPlanAiParser {
    override suspend fun isAvailable(): Boolean = session.isAvailable()

    override suspend fun parse(input: String, now: LocalDateTime): MealPlanAiParseResult {
        if (input.isBlank()) return MealPlanAiParseResult.Failed
        val ready = session.resolveReadyArtifact() ?: return MealPlanAiParseResult.Unavailable

        val rawOutput = session.generate(
            ready = ready,
            systemInstruction = MealPlanAiPrompt.systemInstruction(promptStore, now),
            userPrompt = MealPlanAiPrompt.userPrompt(promptStore, input),
            imageJpegs = emptyList(),
            maxOutputTokens = MealPlanAiPrompt.MAX_OUTPUT_TOKENS,
            temperature = MealPlanAiPrompt.TEMPERATURE,
            failureLogMessage = "On-device meal plan parsing failed"
        ) ?: return MealPlanAiParseResult.Failed

        return MealPlanAiResponseParser.parse(rawOutput, today = now.toLocalDate())
    }
}
