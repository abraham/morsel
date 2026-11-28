package fyi.morsel.data.ai

import java.time.LocalDate

/**
 * On-device natural-language SMART goal parser backed by the shared [GemmaEngineSession].
 */
class GemmaGoalParser(private val session: GemmaEngineSession, private val promptStore: AiPromptStore) : GoalAiParser {
    override suspend fun isAvailable(): Boolean = session.isAvailable()

    override suspend fun parse(input: String, today: LocalDate): GoalAiParseResult {
        if (input.isBlank()) return GoalAiParseResult.Failed
        val ready = session.resolveReadyArtifact() ?: return GoalAiParseResult.Unavailable

        val rawOutput = session.generate(
            ready = ready,
            systemInstruction = GoalAiPrompt.systemInstruction(promptStore, today),
            userPrompt = GoalAiPrompt.userPrompt(promptStore, input),
            imageJpegs = emptyList(),
            maxOutputTokens = GoalAiPrompt.MAX_OUTPUT_TOKENS,
            temperature = GoalAiPrompt.TEMPERATURE,
            failureLogMessage = "On-device goal parsing failed"
        ) ?: return GoalAiParseResult.Failed

        return GoalAiResponseParser.parse(rawOutput, today = today)
    }
}
