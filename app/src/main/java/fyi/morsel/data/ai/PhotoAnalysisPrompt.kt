package fyi.morsel.data.ai

import fyi.morsel.data.ItemType
import java.util.Locale
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

object PhotoAnalysisPrompt {
    fun systemInstruction(locale: Locale): String {
        val languageName = locale.getDisplayLanguage(Locale.ENGLISH).ifBlank { "English" }
        return """
            You write short meal-log entries naming only the food or drink visible in a photo.
            Respond ONLY with a single JSON object and no other text:
            {"description":"<food or drink name only>","itemType":"FOOD"|"DRINK"|"UNKNOWN","confidence":"HIGH"|"MEDIUM"|"LOW"}
            Rules:
            - Write "description" in $languageName as a concise food or drink entry (under 120 characters), e.g. "Red apple", "Sourdough toast with avocado and poached eggs", or "Iced matcha latte".
            - Name ONLY the food or drink itself. Do NOT mention hands, people, plates, bowls, cups, utensils, tables, packaging, or backgrounds (e.g. write "Red apple", NOT "A hand holding a red apple"; write "Ramen", NOT "A bowl of ramen on a wooden table").
            - No calorie counts, no nutrition advice, no emojis, no markdown, and no prefixes like "This photo shows" or "A photo of".
            - Set "itemType" to "DRINK" when the main subject is a beverage, "FOOD" for meals/snacks, or "UNKNOWN" if no food or drink is clearly visible.
            - If no food or drink is clearly visible, return {"description":"","itemType":"UNKNOWN","confidence":"LOW"}.
        """.trimIndent()
    }

    fun userPrompt(photoCount: Int): String = if (photoCount <= 1) {
        "Name only the food or drink in this photo for a meal log entry."
    } else {
        "Name only the food or drinks across these $photoCount photos as one concise meal log entry."
    }
}

object PhotoAnalysisParser {
    const val MAX_DESCRIPTION_LENGTH = 160
    private val WHITESPACE_REGEX = Regex("\\s+")
    private val json = Json { isLenient = true }

    fun parse(rawOutput: String): PhotoAnalysisResult {
        val jsonObject = extractJsonObject(rawOutput) ?: return PhotoAnalysisResult.Failed
        val rawDescription = (jsonObject["description"] as? JsonPrimitive)?.contentOrNull.orEmpty()
        val description = sanitizeDescription(rawDescription)
        val itemType = parseItemType((jsonObject["itemType"] as? JsonPrimitive)?.contentOrNull)
        val confidence = parseConfidence((jsonObject["confidence"] as? JsonPrimitive)?.contentOrNull)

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

    private fun sanitizeDescription(raw: String): String {
        var cleaned = raw.trim()
        while (cleaned.length >= 2 && isMatchingQuotePair(cleaned.first(), cleaned.last())) {
            cleaned = cleaned.substring(1, cleaned.length - 1).trim()
        }
        cleaned = cleaned.replace(WHITESPACE_REGEX, " ").trim()
        if (cleaned.length > MAX_DESCRIPTION_LENGTH) {
            cleaned = cleaned.take(MAX_DESCRIPTION_LENGTH).trimEnd()
        }
        return cleaned
    }

    private fun isMatchingQuotePair(first: Char, last: Char): Boolean = (first == '"' && last == '"') ||
        (first == '\'' && last == '\'') ||
        (first == '\u201C' && last == '\u201D')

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
