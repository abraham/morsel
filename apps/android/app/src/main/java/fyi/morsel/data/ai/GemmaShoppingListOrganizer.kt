package fyi.morsel.data.ai

import fyi.morsel.data.PlannedEntry

/**
 * On-device grocery shopping list organizer backed by the shared [GemmaEngineSession].
 */
class GemmaShoppingListOrganizer(private val session: GemmaEngineSession, private val promptStore: AiPromptStore) :
    ShoppingListAiOrganizer {
    override suspend fun isAvailable(): Boolean = session.isAvailable()

    override suspend fun organize(plannedEntries: List<PlannedEntry>): ShoppingListAiResult {
        if (plannedEntries.isEmpty()) return ShoppingListAiResult.Failed
        val ready = session.resolveReadyArtifact() ?: return ShoppingListAiResult.Unavailable

        val rawOutput = session.generate(
            ready = ready,
            systemInstruction = ShoppingListAiPrompt.systemInstruction(promptStore),
            userPrompt = ShoppingListAiPrompt.userPrompt(promptStore, plannedEntries),
            imageJpegs = emptyList(),
            maxOutputTokens = ShoppingListAiPrompt.MAX_OUTPUT_TOKENS,
            temperature = ShoppingListAiPrompt.TEMPERATURE,
            failureLogMessage = "On-device shopping list organization failed"
        ) ?: return ShoppingListAiResult.Failed

        return ShoppingListAiResponseParser.parse(rawOutput, maxMealCount = plannedEntries.size)
    }
}
