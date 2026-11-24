package fyi.morsel.data.ai

import fyi.morsel.data.ItemType
import fyi.morsel.data.autocomplete.FoodTextNormalizer
import fyi.morsel.data.balance.ParseSource
import fyi.morsel.data.balance.ParsedFoodSpan
import fyi.morsel.data.balance.PlateCategory
import java.util.Locale
import kotlinx.serialization.json.Json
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
    private val json = Json { isLenient = true }

    /**
     * Parses Gemma's JSON response into validated, non-overlapping [ParsedFoodSpan] ranges aligned
     * back to exact UTF-16 character offsets in [description].
     */
    fun parse(rawOutput: String, description: String): MealBalanceAiResult {
        if (description.isBlank()) return MealBalanceAiResult.Failed
        val array = extractJsonArray(rawOutput) ?: return MealBalanceAiResult.Failed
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

        val aligned = ArrayList<ParsedFoodSpan>()
        val occupied = BooleanArray(description.length)
        val fallbackFullCategories = LinkedHashSet<PlateCategory>()

        for ((phrase, categories) in rawCandidates) {
            val matchRange = if (phrase.isNotEmpty()) findUnoccupiedMatch(description, phrase, occupied) else null
            if (matchRange != null) {
                for (i in matchRange) occupied[i] = true
                val actualText = description.substring(matchRange.first, matchRange.last + 1)
                val normalized = FoodTextNormalizer.normalize(actualText)
                if (normalized.isNotEmpty()) {
                    aligned += ParsedFoodSpan(
                        startIndex = matchRange.first,
                        endIndex = matchRange.last + 1,
                        text = actualText,
                        normalizedPhrase = normalized,
                        categories = categories,
                        source = ParseSource.ON_DEVICE_AI
                    )
                }
            } else {
                fallbackFullCategories.addAll(categories)
            }
        }

        // For composite dish names (e.g. "Bibimbap" where AI returns decomposed ingredients not
        // verbatim in the string), attach valid categories to the trimmed whole description span.
        if (aligned.isEmpty() && fallbackFullCategories.isNotEmpty()) {
            val trimmedStart = description.indexOfFirst { !it.isWhitespace() }
            val trimmedEndInclusive = description.indexOfLast { !it.isWhitespace() }
            if (trimmedStart in 0..trimmedEndInclusive) {
                val slice = description.substring(trimmedStart, trimmedEndInclusive + 1)
                val normalized = FoodTextNormalizer.normalize(slice)
                if (normalized.isNotEmpty()) {
                    aligned += ParsedFoodSpan(
                        startIndex = trimmedStart,
                        endIndex = trimmedEndInclusive + 1,
                        text = slice,
                        normalizedPhrase = normalized,
                        categories = fallbackFullCategories.toList(),
                        source = ParseSource.ON_DEVICE_AI
                    )
                }
            }
        }

        if (aligned.isEmpty()) return MealBalanceAiResult.Failed
        val sorted = aligned.sortedBy { it.startIndex }
        return MealBalanceAiResult.Success(sorted)
    }

    private fun findUnoccupiedMatch(description: String, phrase: String, occupied: BooleanArray): IntRange? {
        val lowerDesc = description.lowercase(Locale.ROOT)
        val lowerPhrase = phrase.lowercase(Locale.ROOT)
        var cursor = lowerDesc.indexOf(lowerPhrase)
        while (cursor >= 0) {
            val end = cursor + lowerPhrase.length
            val beforeOk = cursor == 0 || !lowerDesc[cursor - 1].isLetterOrDigit()
            val afterOk = end == lowerDesc.length || !lowerDesc[end].isLetterOrDigit()
            if (beforeOk && afterOk && (cursor until end).none { occupied[it] }) {
                return cursor until end
            }
            cursor = lowerDesc.indexOf(lowerPhrase, cursor + 1)
        }
        return null
    }

    private fun extractJsonArray(rawOutput: String): JsonArray? {
        val trimmed = stripCodeFence(rawOutput.trim())
        tryParseArray(trimmed)?.let { return it }

        val arrayStart = trimmed.indexOf('[')
        val arrayEnd = trimmed.lastIndexOf(']')
        if (arrayStart >= 0 && arrayEnd > arrayStart) {
            tryParseArray(trimmed.substring(arrayStart, arrayEnd + 1))?.let { return it }
        }
        return null
    }

    private fun tryParseArray(text: String): JsonArray? = try {
        val element = json.parseToJsonElement(text)
        when (element) {
            is JsonArray -> element
            is JsonObject -> element["items"] as? JsonArray ?: element["spans"] as? JsonArray
            else -> null
        }
    } catch (_: Exception) {
        null
    }

    private fun stripCodeFence(text: String): String {
        if (!text.startsWith("```")) return text
        val firstNewline = text.indexOf('\n')
        if (firstNewline < 0) return text
        val body = text.substring(firstNewline + 1)
        val closing = body.lastIndexOf("```")
        return if (closing >= 0) body.substring(0, closing).trim() else body.trim()
    }
}
