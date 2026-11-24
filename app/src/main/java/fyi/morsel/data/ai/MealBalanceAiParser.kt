package fyi.morsel.data.ai

import fyi.morsel.data.ItemType
import fyi.morsel.data.balance.ParseSource
import fyi.morsel.data.balance.ParsedFoodSpan
import fyi.morsel.data.balance.PlateCategory
import java.util.Locale
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

sealed interface MealBalanceAiResult {
    data class Success(val spans: List<ParsedFoodSpan>) : MealBalanceAiResult
    data object Unavailable : MealBalanceAiResult
    data object Failed : MealBalanceAiResult
}

interface MealBalanceAiParser {
    suspend fun isAvailable(): Boolean
    suspend fun parse(description: String, itemType: ItemType): MealBalanceAiResult
}

object MealBalanceAiPrompt {
    const val MAX_OUTPUT_TOKENS = 200
    const val TEMPERATURE = 0.1

    suspend fun systemInstruction(promptStore: AiPromptStore): String = AiPromptTemplate.render(
        promptStore.load(AiPromptAsset.MEAL_BALANCE_SYSTEM),
        mapOf("categories" to PlateCategory.entries.joinToString(", ") { it.name })
    )

    suspend fun userPrompt(promptStore: AiPromptStore, description: String, itemType: ItemType): String =
        AiPromptTemplate.render(
            promptStore.load(AiPromptAsset.MEAL_BALANCE_USER),
            mapOf(
                "itemType" to itemType.name,
                "description" to description.trim()
            )
        )
}

object MealBalanceAiResponseParser {
    /**
     * Parses Gemma's JSON response into validated, non-overlapping [ParsedFoodSpan] ranges aligned
     * back to exact UTF-16 character offsets in [description].
     */
    fun parse(rawOutput: String, description: String): MealBalanceAiResult {
        if (description.isBlank()) return MealBalanceAiResult.Failed
        val array = AiJsonResponseParser.extractJsonArray(rawOutput) ?: return MealBalanceAiResult.Failed
        if (array.isEmpty()) return MealBalanceAiResult.Failed

        val rawCandidates = ArrayList<Pair<String, List<PlateCategory>>>()
        for (element in array) {
            val obj = element as? JsonObject ?: continue
            val phrase = (obj["phrase"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
            val categoriesArray = obj["categories"] as? JsonArray ?: continue
            val validCategories = categoriesArray
                .mapNotNull { catElement ->
                    val name = (catElement as? JsonPrimitive)?.contentOrNull?.trim()?.uppercase(Locale.ROOT)
                    PlateCategory.entries.firstOrNull { it.name == name }
                }
                .distinct()
            if (validCategories.isNotEmpty()) {
                rawCandidates += phrase to validCategories
            }
        }
        if (rawCandidates.isEmpty()) return MealBalanceAiResult.Failed

        val aligned = SpanAligner.alignPhrases(
            description = description,
            candidates = rawCandidates,
            combineFallbackPayloads = { unmatched -> unmatched.flatten().distinct().takeIf { it.isNotEmpty() } }
        ).map { match ->
            ParsedFoodSpan(
                startIndex = match.span.startIndex,
                endIndex = match.span.endIndex,
                text = match.text,
                normalizedPhrase = match.normalizedPhrase,
                categories = match.payload,
                source = ParseSource.ON_DEVICE_AI
            )
        }

        if (aligned.isEmpty()) return MealBalanceAiResult.Failed
        return MealBalanceAiResult.Success(aligned)
    }
}
