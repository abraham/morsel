package fyi.morsel.data.ai

import fyi.morsel.data.parser.TextNormalizer
import fyi.morsel.data.parser.TextSpan
import java.util.Locale
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull

/**
 * Shared lenient JSON extraction utilities for Tier 2 on-device Gemma response parsers.
 */
object AiJsonResponseParser {
    private val json = Json { isLenient = true }

    /** Removes an optional leading/trailing markdown code fence (e.g., ```` ```json ... ``` ````). */
    fun stripCodeFence(rawOutput: String): String {
        val trimmed = rawOutput.trim()
        if (!trimmed.startsWith("```")) return trimmed
        val firstNewline = trimmed.indexOf('\n')
        if (firstNewline < 0) return trimmed
        val body = trimmed.substring(firstNewline + 1)
        val closing = body.lastIndexOf("```")
        return if (closing >= 0) body.substring(0, closing).trim() else body.trim()
    }

    /** Parses a JSON object directly or from the widest `{ ... }` substring inside [rawOutput]. */
    fun extractJsonObject(rawOutput: String): JsonObject? {
        val trimmed = stripCodeFence(rawOutput)
        tryParseObject(trimmed)?.let { return it }
        val start = trimmed.indexOf('{')
        val end = trimmed.lastIndexOf('}')
        if (start < 0 || end <= start) return null
        return tryParseObject(trimmed.substring(start, end + 1))
    }

    /**
     * Parses a JSON array directly, from a wrapped object field in [wrapperKeys], or from the widest
     * `[ ... ]` substring inside [rawOutput].
     */
    fun extractJsonArray(rawOutput: String, wrapperKeys: List<String> = DEFAULT_ARRAY_WRAPPER_KEYS): JsonArray? {
        val trimmed = stripCodeFence(rawOutput)
        tryParseArray(trimmed, wrapperKeys)?.let { return it }
        val start = trimmed.indexOf('[')
        val end = trimmed.lastIndexOf(']')
        if (start >= 0 && end > start) {
            tryParseArray(trimmed.substring(start, end + 1), wrapperKeys)?.let { return it }
        }
        return null
    }

    private fun tryParseObject(text: String): JsonObject? = try {
        json.parseToJsonElement(text) as? JsonObject
    } catch (_: Exception) {
        null
    }

    private fun tryParseArray(text: String, wrapperKeys: List<String>): JsonArray? = try {
        when (val element = json.parseToJsonElement(text)) {
            is JsonArray -> element
            is JsonObject -> wrapperKeys.firstNotNullOfOrNull { key -> element[key] as? JsonArray }
            else -> null
        }
    } catch (_: Exception) {
        null
    }

    /** Removes matching surrounding straight or curly quotes from an AI-returned string field. */
    fun stripMatchingQuotes(raw: String): String {
        var cleaned = raw.trim()
        while (cleaned.length >= 2 && isMatchingQuotePair(cleaned.first(), cleaned.last())) {
            cleaned = cleaned.substring(1, cleaned.length - 1).trim()
        }
        return cleaned
    }

    fun JsonObject.stringOrNull(key: String): String? {
        val element = this[key] ?: return null
        if (element is JsonNull) return null
        return (element as? JsonPrimitive)?.contentOrNull?.takeUnless { it.equals("null", ignoreCase = true) }
    }

    fun JsonObject.intOrNull(key: String): Int? {
        val element = this[key] ?: return null
        if (element is JsonNull) return null
        return (element as? JsonPrimitive)?.intOrNull
    }

    fun JsonObject.booleanOrNull(key: String): Boolean? {
        val element = this[key] ?: return null
        if (element is JsonNull) return null
        return (element as? JsonPrimitive)?.booleanOrNull
    }

    private fun isMatchingQuotePair(first: Char, last: Char): Boolean = (first == '"' && last == '"') ||
        (first == '\'' && last == '\'') ||
        (first == '\u201C' && last == '\u201D')

    private val DEFAULT_ARRAY_WRAPPER_KEYS = listOf("items", "spans")
}

data class AlignedSpan<T>(val span: TextSpan, val text: String, val normalizedPhrase: String, val payload: T)

/**
 * Aligns AI-returned phrases back to exact, non-overlapping UTF-16 [TextSpan] ranges inside the
 * user's original description, with an optional full-description fallback for composite dishes.
 */
object SpanAligner {
    fun <T> alignPhrases(
        description: String,
        candidates: List<Pair<String, T>>,
        combineFallbackPayloads: (List<T>) -> T? = { null }
    ): List<AlignedSpan<T>> {
        if (description.isBlank() || candidates.isEmpty()) return emptyList()

        val aligned = ArrayList<AlignedSpan<T>>(candidates.size)
        val occupied = BooleanArray(description.length)
        val unmatchedPayloads = ArrayList<T>()

        for ((phrase, payload) in candidates) {
            val trimmedPhrase = phrase.trim()
            val matchRange = if (trimmedPhrase.isNotEmpty()) {
                findUnoccupiedMatch(description, trimmedPhrase, occupied)
            } else {
                null
            }
            if (matchRange != null) {
                for (i in matchRange) occupied[i] = true
                val span = TextSpan(matchRange.first, matchRange.last + 1)
                val actualText = span.slice(description)
                val normalized = TextNormalizer.normalize(actualText)
                if (normalized.isNotEmpty()) {
                    aligned += AlignedSpan(
                        span = span,
                        text = actualText,
                        normalizedPhrase = normalized,
                        payload = payload
                    )
                }
            } else {
                unmatchedPayloads += payload
            }
        }

        if (aligned.isEmpty() && unmatchedPayloads.isNotEmpty()) {
            val combined = combineFallbackPayloads(unmatchedPayloads)
            if (combined != null) {
                val trimmedStart = description.indexOfFirst { !it.isWhitespace() }
                val trimmedEndInclusive = description.indexOfLast { !it.isWhitespace() }
                if (trimmedStart in 0..trimmedEndInclusive) {
                    val span = TextSpan(trimmedStart, trimmedEndInclusive + 1)
                    val slice = span.slice(description)
                    val normalized = TextNormalizer.normalize(slice)
                    if (normalized.isNotEmpty()) {
                        aligned += AlignedSpan(
                            span = span,
                            text = slice,
                            normalizedPhrase = normalized,
                            payload = combined
                        )
                    }
                }
            }
        }

        return aligned.sortedBy { it.span.startIndex }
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
}
