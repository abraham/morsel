package fyi.morsel.data.ai

import fyi.morsel.data.PlannedEntry
import fyi.morsel.data.shopping.OrganizedShoppingItem
import fyi.morsel.data.shopping.ShoppingCategory
import fyi.morsel.data.shopping.ShoppingListOrganizer
import java.util.Locale
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull

sealed interface ShoppingListAiResult {
    data class Success(val items: List<OrganizedShoppingItem>) : ShoppingListAiResult
    data object Unavailable : ShoppingListAiResult
    data object Failed : ShoppingListAiResult
}

interface ShoppingListAiOrganizer {
    suspend fun isAvailable(): Boolean
    suspend fun organize(plannedEntries: List<PlannedEntry>): ShoppingListAiResult
}

object ShoppingListAiPrompt {
    const val MAX_OUTPUT_TOKENS = 512
    const val TEMPERATURE = 0.1

    fun systemInstruction(): String {
        val categories = ShoppingCategory.entries.joinToString("|") { it.name }
        return """
            You organize upcoming planned meals into a concise grocery shopping list in strict JSON.
            Respond ONLY with a single JSON object and no other text:
            {"items":[{"name":"<grocery item>","category":"$categories","meal_count":<integer >= 1>}]}
            Rules:
            - Break composite meals into practical grocery ingredients when helpful, and keep simple items as-is.
            - Merge duplicates and synonyms into one item and sum meal_count to the number of meals needing it.
            - Use ONLY one of the listed category values; use OTHER if unsure.
            - Keep names concise, natural, and free of quantities, brands, markdown, or emojis.
            - No explanations or extra keys.
        """.trimIndent()
    }

    /**
     * Compacts repeated multi-day planned meals into counted lines (e.g. `7x Breakfast: ...`)
     * so multi-week plans fit cleanly inside Gemma's prompt context window.
     */
    fun userPrompt(plannedEntries: List<PlannedEntry>): String {
        val summaryCounts = LinkedHashMap<String, Int>()
        val chronological = plannedEntries.sortedWith(
            compareBy<PlannedEntry> { it.plannedDate }
                .thenBy { it.slot.ordinal }
                .thenBy { it.id }
        )
        for (plan in chronological) {
            val itemsSummary = plan.items
                .sortedBy { it.position }
                .map { it.description.trim() }
                .filter { it.isNotEmpty() }
                .joinToString("; ")
            if (itemsSummary.isEmpty()) continue
            val key = "${plan.slot.name}: $itemsSummary"
            summaryCounts[key] = (summaryCounts[key] ?: 0) + 1
        }

        val lines = summaryCounts.entries.joinToString("\n") { (meal, count) -> "${count}x $meal" }
        return "Organize these upcoming planned meals into a grocery shopping list:\n$lines"
    }
}

object ShoppingListAiResponseParser {
    private val json = Json { isLenient = true }

    fun parse(rawOutput: String, maxMealCount: Int): ShoppingListAiResult {
        val clampedMax = maxMealCount.coerceAtLeast(1)
        val obj = extractJsonObject(rawOutput) ?: return ShoppingListAiResult.Failed
        val itemsArray = obj["items"] as? JsonArray ?: return ShoppingListAiResult.Failed

        val merged = LinkedHashMap<String, MutableParsedItem>()
        for (element in itemsArray) {
            val itemObj = element as? JsonObject ?: continue
            val rawName = itemObj.stringOrNull("name")?.let(::stripQuotes) ?: continue
            val normalized = ShoppingListOrganizer.normalizeName(rawName)
            if (normalized.isEmpty()) continue

            val display = ShoppingListOrganizer.displayName(rawName)
            val category = parseCategory(itemObj.stringOrNull("category"))
            val mealCount = (itemObj.intOrNull("meal_count") ?: itemObj.intOrNull("mealCount") ?: 1)
                .coerceIn(1, clampedMax)

            val existing = merged[normalized]
            if (existing == null) {
                merged[normalized] = MutableParsedItem(
                    displayName = display,
                    normalizedName = normalized,
                    category = category,
                    mealCount = mealCount
                )
            } else {
                if (existing.category == ShoppingCategory.OTHER && category != ShoppingCategory.OTHER) {
                    existing.category = category
                }
                existing.mealCount = (existing.mealCount + mealCount).coerceAtMost(clampedMax)
            }
        }

        if (merged.isEmpty()) return ShoppingListAiResult.Failed

        val sorted = merged.values
            .map { item ->
                OrganizedShoppingItem(
                    name = item.displayName,
                    normalizedName = item.normalizedName,
                    category = item.category,
                    mealCount = item.mealCount
                )
            }
            .sortedWith(
                compareBy<OrganizedShoppingItem> { it.category.ordinal }
                    .thenBy { it.normalizedName }
            )
        return ShoppingListAiResult.Success(sorted)
    }

    private fun extractJsonObject(rawOutput: String): JsonObject? {
        val trimmed = stripCodeFence(rawOutput.trim())
        val direct = tryParseObject(trimmed)
        if (direct != null) return direct

        val start = trimmed.indexOf('{')
        val end = trimmed.lastIndexOf('}')
        if (start < 0 || end <= start) return null
        return tryParseObject(trimmed.substring(start, end + 1))
    }

    private fun tryParseObject(text: String): JsonObject? = try {
        json.parseToJsonElement(text) as? JsonObject
    } catch (_: Exception) {
        null
    }

    private fun stripCodeFence(text: String): String {
        if (!text.startsWith("```")) return text
        val firstNewline = text.indexOf('\n')
        if (firstNewline < 0) return text
        val withoutOpening = text.substring(firstNewline + 1)
        val closingIndex = withoutOpening.lastIndexOf("```")
        return if (closingIndex >= 0) {
            withoutOpening.substring(0, closingIndex).trim()
        } else {
            withoutOpening.trim()
        }
    }

    private fun stripQuotes(raw: String): String {
        var cleaned = raw.trim()
        while (cleaned.length >= 2 && isMatchingQuotePair(cleaned.first(), cleaned.last())) {
            cleaned = cleaned.substring(1, cleaned.length - 1).trim()
        }
        return cleaned
    }

    private fun isMatchingQuotePair(first: Char, last: Char): Boolean = (first == '"' && last == '"') ||
        (first == '\'' && last == '\'') ||
        (first == '\u201C' && last == '\u201D')

    private fun parseCategory(raw: String?): ShoppingCategory {
        val token = raw?.trim()?.uppercase(Locale.ROOT)?.replace(' ', '_')?.replace('&', '_')
            ?: return ShoppingCategory.OTHER
        return ShoppingCategory.entries.firstOrNull { it.name == token } ?: ShoppingCategory.OTHER
    }

    private fun JsonObject.stringOrNull(key: String): String? {
        val element = this[key] ?: return null
        if (element is JsonNull) return null
        return (element as? JsonPrimitive)?.contentOrNull?.takeUnless { it.equals("null", ignoreCase = true) }
    }

    private fun JsonObject.intOrNull(key: String): Int? {
        val element = this[key] ?: return null
        if (element is JsonNull) return null
        return (element as? JsonPrimitive)?.intOrNull
    }

    private class MutableParsedItem(
        val displayName: String,
        val normalizedName: String,
        var category: ShoppingCategory,
        var mealCount: Int
    )
}
