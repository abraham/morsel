package fyi.morsel.data.autocomplete

import java.util.Locale

/**
 * Result of splitting a raw text input into the preserved prefix (prior clauses + optional casual
 * quantity/unit prefix) and the active search fragment to match against food names.
 */
data class ParsedAutocompleteInput(
    val preservedPrefix: String,
    val query: String,
    val isContinuationClause: Boolean,
    val hasQuantityPrefix: Boolean
) {
    /**
     * Reconstructs the full field value when [suggestionText] is chosen, preserving prior clauses,
     * leading quantities, and natural sentence casing.
     */
    fun buildInsertText(suggestionText: String): String {
        if (preservedPrefix.isEmpty()) return suggestionText
        val adjusted = if (shouldLowercaseInitial(suggestionText)) {
            suggestionText.replaceFirstChar { it.lowercase(Locale.ROOT) }
        } else {
            suggestionText
        }
        return preservedPrefix + adjusted
    }

    private fun shouldLowercaseInitial(text: String): Boolean {
        if (text.isEmpty() || !text[0].isUpperCase()) return false
        // Keep acronyms (e.g. "IPA", "BLT") and multi-uppercase words untouched.
        if (text.length >= 2 && text[1].isUpperCase()) return false
        val firstWord = text.substringBefore(' ').substringBefore('-')
        if (firstWord in PROPER_NOUN_FIRST_WORDS) return false
        return isContinuationClause || hasQuantityPrefix
    }

    companion object {
        private val PROPER_NOUN_FIRST_WORDS = setOf(
            "American",
            "Asian",
            "Belgian",
            "Boston",
            "Caesar",
            "California",
            "Canadian",
            "Chinese",
            "Cuban",
            "Dutch",
            "English",
            "French",
            "German",
            "Greek",
            "Hawaiian",
            "Indian",
            "Irish",
            "Italian",
            "Jamaican",
            "Japanese",
            "Korean",
            "Mediterranean",
            "Mexican",
            "Moroccan",
            "New",
            "Peruvian",
            "Philly",
            "Scottish",
            "Singapore",
            "Spanish",
            "Swedish",
            "Swiss",
            "Szechuan",
            "Taiwanese",
            "Thai",
            "Turkish",
            "Vietnamese"
        )
    }
}

/**
 * Extracts the active trailing clause (for compound descriptions like `"Granola, frozen bl"`) and
 * optional casual quantity/unit prefixes (`"2 medium ban"`, `"a cup of cof"`) so autocomplete
 * matches cleanly without wiping the user's prefix.
 */
object ActiveClauseParser {
    private val CLAUSE_SEPARATOR_REGEX = Regex("(?:[,;+]\\s*|\\s+(?:and|with|&)\\s+)", RegexOption.IGNORE_CASE)
    private val QUANTITY_WORD_REGEX = Regex(
        """^(?:(?:\d+(?:[.,]\d+)?|\d+/\d+|½|¼|¾)|a|an|one|two|three|four|five|six|half)\b""",
        RegexOption.IGNORE_CASE
    )
    private val UNIT_WORDS = setOf(
        "small",
        "medium",
        "large",
        "cup",
        "cups",
        "slice",
        "slices",
        "tbsp",
        "tsp",
        "piece",
        "pieces",
        "bowl",
        "bowls",
        "glass",
        "glasses",
        "bottle",
        "bottles",
        "can",
        "cans",
        "serving",
        "servings",
        "oz",
        "g",
        "gram",
        "grams",
        "handful",
        "scoop",
        "scoops",
        "mug",
        "plate"
    )

    fun parse(rawInput: String): ParsedAutocompleteInput {
        if (rawInput.isBlank()) {
            return ParsedAutocompleteInput(
                preservedPrefix = "",
                query = "",
                isContinuationClause = false,
                hasQuantityPrefix = false
            )
        }

        // 1. Find the last clause separator (if any).
        val lastSep = CLAUSE_SEPARATOR_REGEX.findAll(rawInput).lastOrNull()
        val clauseStart = if (lastSep != null) lastSep.range.last + 1 else 0
        val outerPrefix = rawInput.substring(0, clauseStart)
        val rawClause = rawInput.substring(clauseStart)
        val isContinuation = outerPrefix.isNotEmpty()

        // 2. Check for an optional casual leading quantity + unit (+ "of") inside the active clause.
        val trimmedLeading = rawClause.trimStart()
        val leadingSpaces = rawClause.substring(0, rawClause.length - trimmedLeading.length)
        val quantitySplit = extractLeadingQuantityPrefix(trimmedLeading)
        return if (quantitySplit != null) {
            ParsedAutocompleteInput(
                preservedPrefix = outerPrefix + leadingSpaces + quantitySplit.first,
                query = quantitySplit.second,
                isContinuationClause = isContinuation,
                hasQuantityPrefix = true
            )
        } else {
            ParsedAutocompleteInput(
                preservedPrefix = outerPrefix + leadingSpaces,
                query = trimmedLeading,
                isContinuationClause = isContinuation,
                hasQuantityPrefix = false
            )
        }
    }

    private fun extractLeadingQuantityPrefix(clause: String): Pair<String, String>? {
        val qtyMatch = QUANTITY_WORD_REGEX.find(clause) ?: return null
        val afterQtyIdx = qtyMatch.range.last + 1
        if (afterQtyIdx >= clause.length || !clause[afterQtyIdx].isWhitespace()) return null

        var cursor = skipSpaces(clause, afterQtyIdx)
        if (cursor >= clause.length) return null

        // Optional unit/size word (e.g., "medium", "cup", "slices").
        val unitEnd = nextWordEnd(clause, cursor)
        val candidateUnit = clause.substring(cursor, unitEnd).lowercase(Locale.ROOT)
        if (candidateUnit in UNIT_WORDS && unitEnd < clause.length && clause[unitEnd].isWhitespace()) {
            val afterUnit = skipSpaces(clause, unitEnd)
            if (afterUnit < clause.length) {
                cursor = afterUnit
            }
        }

        // Optional connecting "of" (e.g., "a cup of cof", "half of a").
        val ofEnd = nextWordEnd(clause, cursor)
        if (clause.substring(cursor, ofEnd).equals("of", ignoreCase = true) &&
            ofEnd < clause.length &&
            clause[ofEnd].isWhitespace()
        ) {
            val afterOf = skipSpaces(clause, ofEnd)
            if (afterOf < clause.length) {
                cursor = afterOf
            }
        }

        val remainder = clause.substring(cursor)
        if (remainder.isBlank()) return null
        return clause.substring(0, cursor) to remainder
    }

    private fun skipSpaces(text: String, start: Int): Int {
        var i = start
        while (i < text.length && text[i].isWhitespace()) i++
        return i
    }

    private fun nextWordEnd(text: String, start: Int): Int {
        var i = start
        while (i < text.length && !text[i].isWhitespace()) i++
        return i
    }
}
